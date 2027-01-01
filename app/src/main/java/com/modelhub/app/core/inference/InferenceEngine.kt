package com.modelhub.app.core.inference

import com.modelhub.app.core.gguf.GgmlType
import com.modelhub.app.core.gguf.GgufFile
import com.modelhub.app.core.gguf.GgufTensorInfo
import com.modelhub.app.core.gguf.QuantKernels
import com.modelhub.app.core.gguf.TensorDataSource
import java.io.Closeable
import java.nio.ByteBuffer
import kotlin.math.exp
import kotlin.math.sqrt

/**
 * Pure-Kotlin GGUF inference engine for the llama/qwen2/qwen3 family.
 *
 * Weights stay memory-mapped (see TensorDataSource) and are dequantized on
 * the fly during each matrix-vector product, so peak RAM is dominated by
 * the KV cache rather than a second copy of the weights. The engine is
 * stateful only through the KV caches indexed by absolute position:
 * [forward] is deterministic for a given (tokenId, position) pair after
 * [reset] and the preceding tokens have been forwarded in order.
 *
 * Instances are NOT thread-safe; serialize calls (the app generates on a
 * single background thread).
 */
class InferenceEngine(
    private val source: TensorDataSource,
    private val file: GgufFile,
    val config: ModelConfig,
    /** Effective context window (<= config.contextLength); KV caches are sized for it. */
    val maxContext: Int,
) : Closeable {

    private class TensorHandle(
        val buffer: ByteBuffer,
        val type: GgmlType,
        val inFeatures: Int,
        val outFeatures: Int,
    ) {
        val rowBytes: Int = QuantKernels.rowByteSize(type, inFeatures)
    }

    private class LayerWeights(
        val attnNorm: FloatArray,
        val attnQ: TensorHandle,
        val attnK: TensorHandle,
        val attnV: TensorHandle,
        val attnQBias: FloatArray?,
        val attnKBias: FloatArray?,
        val attnVBias: FloatArray?,
        val attnQNorm: FloatArray?,
        val attnKNorm: FloatArray?,
        val attnOutput: TensorHandle,
        val ffnNorm: FloatArray,
        val ffnGate: TensorHandle,
        val ffnUp: TensorHandle,
        val ffnDown: TensorHandle,
    )

    private val tokenEmbd: TensorHandle
    private val outputNorm: FloatArray
    private val output: TensorHandle
    private val layers: List<LayerWeights>

    private val kCache: Array<FloatArray>
    private val vCache: Array<FloatArray>

    private val ropeHalf: Int = config.ropeDimCount / 2
    private val cosTable: FloatArray
    private val sinTable: FloatArray

    // Scratch buffers (single-threaded use).
    private val x = FloatArray(config.embeddingLength)
    private val h = FloatArray(config.embeddingLength)
    private val residual = FloatArray(config.embeddingLength)
    private val q = FloatArray(config.headCount * config.keyLength)
    private val k = FloatArray(config.headCountKv * config.keyLength)
    private val v = FloatArray(config.headCountKv * config.valueLength)
    private val attnHeads = FloatArray(config.headCount * config.valueLength)
    private val gate = FloatArray(config.feedForwardLength)
    private val up = FloatArray(config.feedForwardLength)
    private val scores = FloatArray(maxContext)

    init {
        require(maxContext in 1..config.contextLength) {
            "maxContext $maxContext out of range 1..${config.contextLength}"
        }
        tokenEmbd = requiredHandle("token_embd")
        outputNorm = requiredNormWeights("output_norm", config.embeddingLength)
        // Tied embeddings: many GGUFs omit the separate output tensor.
        output = if (file.hasTensor("output")) requiredHandle("output") else tokenEmbd
        layers = (0 until config.blockCount).map { loadLayer(it) }

        kCache = Array(config.blockCount) { FloatArray(maxContext * config.headCountKv * config.keyLength) }
        vCache = Array(config.blockCount) { FloatArray(maxContext * config.headCountKv * config.valueLength) }

        val freqs = config.ropeFrequencies()
        cosTable = FloatArray(maxContext * ropeHalf)
        sinTable = FloatArray(maxContext * ropeHalf)
        for (pos in 0 until maxContext) {
            for (i in 0 until ropeHalf) {
                val angle = pos * freqs[i].toDouble()
                cosTable[pos * ropeHalf + i] = kotlin.math.cos(angle).toFloat()
                sinTable[pos * ropeHalf + i] = kotlin.math.sin(angle).toFloat()
            }
        }
    }

    private fun requiredInfo(name: String): GgufTensorInfo =
        file.tensor(name) ?: throw UnsupportedModelException("GGUF file is missing required tensor '$name'")

    private fun requiredHandle(name: String): TensorHandle {
        val info = requiredInfo(name)
        return handleOf(info)
    }

    private fun handleOf(info: GgufTensorInfo): TensorHandle {
        val type = QuantKernels.requireSupported(info)
        if (info.dims.size != 2) {
            throw UnsupportedModelException("Tensor '${info.name}' must be a matrix but has ${info.dims.size} dims")
        }
        val inFeatures = info.dims[0].toInt()
        val outFeatures = info.dims[1].toInt()
        if (type.blockElements > 1 && inFeatures % type.blockElements != 0) {
            throw UnsupportedModelException(
                "Tensor '${info.name}' (${type.displayName}) has row length $inFeatures " +
                    "which is not a multiple of ${type.blockElements}"
            )
        }
        return TensorHandle(source.openTensor(info, file.dataOffset), type, inFeatures, outFeatures)
    }

    /** Norm/bias tensors are small: dequantize once at load into FloatArrays. */
    private fun normWeightsOf(info: GgufTensorInfo, expectedLength: Int): FloatArray {
        val type = QuantKernels.requireSupported(info)
        val n = info.numElements.toInt()
        require(n == expectedLength) {
            "Tensor '${info.name}' has $n elements, expected $expectedLength"
        }
        val out = FloatArray(n)
        QuantKernels.dequantizeRow(source.openTensor(info, file.dataOffset), 0, type, n, out, 0)
        return out
    }

    private fun requiredNormWeights(name: String, expectedLength: Int): FloatArray =
        normWeightsOf(requiredInfo(name), expectedLength)

    private fun optionalNormWeights(name: String, expectedLength: Int): FloatArray? =
        file.tensor(name)?.let { normWeightsOf(it, expectedLength) }

    private fun loadLayer(index: Int): LayerWeights {
        val p = "blk.$index."
        val emb = config.embeddingLength
        return LayerWeights(
            attnNorm = requiredNormWeights(p + "attn_norm", emb),
            attnQ = requiredHandle(p + "attn_q"),
            attnK = requiredHandle(p + "attn_k"),
            attnV = requiredHandle(p + "attn_v"),
            attnQBias = optionalNormWeights(p + "attn_q.bias", config.headCount * config.keyLength),
            attnKBias = optionalNormWeights(p + "attn_k.bias", config.headCountKv * config.keyLength),
            attnVBias = optionalNormWeights(p + "attn_v.bias", config.headCountKv * config.valueLength),
            attnQNorm = optionalNormWeights(p + "attn_q_norm", config.keyLength),
            attnKNorm = optionalNormWeights(p + "attn_k_norm", config.keyLength),
            attnOutput = requiredHandle(p + "attn_output"),
            ffnNorm = requiredNormWeights(p + "ffn_norm", emb),
            ffnGate = requiredHandle(p + "ffn_gate"),
            ffnUp = requiredHandle(p + "ffn_up"),
            ffnDown = requiredHandle(p + "ffn_down"),
        )
    }

    /** Clears KV caches (positions restart from 0). Accomplished by overwriting on next forwards. */
    fun reset() {
        // Caches are indexed by absolute position and fully overwritten as
        // tokens are forwarded again; nothing else to clear.
    }

    /**
     * Runs one token through the network and returns logits for the next token.
     * Tokens must be forwarded in order starting at position 0 after [reset].
     */
    fun forward(tokenId: Int, position: Int): FloatArray {
        require(position in 0 until maxContext) { "position $position out of range 0..${maxContext - 1}" }
        require(tokenId in 0 until config.vocabSize) { "tokenId $tokenId out of vocab range" }
        val cfg = config
        val emb = cfg.embeddingLength

        QuantKernels.dequantizeRow(tokenEmbd.buffer, tokenId * tokenEmbd.rowBytes, tokenEmbd.type, emb, x, 0)

        for (li in layers.indices) {
            val layer = layers[li]
            // --- attention block (pre-norm) ---
            rmsNormInto(x, layer.attnNorm, h)
            matVec(layer.attnQ, h, q)
            layer.attnQBias?.let { bias -> for (i in q.indices) q[i] += bias[i] }
            matVec(layer.attnK, h, k)
            layer.attnKBias?.let { bias -> for (i in k.indices) k[i] += bias[i] }
            matVec(layer.attnV, h, v)
            layer.attnVBias?.let { bias -> for (i in v.indices) v[i] += bias[i] }

            layer.attnQNorm?.let { w -> applyPerHeadNorm(q, cfg.headCount, cfg.keyLength, w) }
            layer.attnKNorm?.let { w -> applyPerHeadNorm(k, cfg.headCountKv, cfg.keyLength, w) }

            applyRope(q, cfg.headCount, cfg.keyLength, position)
            applyRope(k, cfg.headCountKv, cfg.keyLength, position)
            if (cfg.qScale != 1.0f) {
                for (i in q.indices) q[i] *= cfg.qScale
            }

            // Store K/V for this position.
            val kCacheL = kCache[li]
            val vCacheL = vCache[li]
            val kOff = position * cfg.headCountKv * cfg.keyLength
            val vOff = position * cfg.headCountKv * cfg.valueLength
            System.arraycopy(k, 0, kCacheL, kOff, k.size)
            System.arraycopy(v, 0, vCacheL, vOff, v.size)

            val windowStart = if (cfg.slidingWindow > 0) {
                maxOf(0, position - cfg.slidingWindow + 1)
            } else {
                0
            }
            val scale = (1.0 / sqrt(cfg.keyLength.toDouble())).toFloat()
            val groupDivisor = cfg.headCount / cfg.headCountKv
            for (head in 0 until cfg.headCount) {
                val kvHead = if (cfg.headCount % cfg.headCountKv == 0) head / groupDivisor
                else head * cfg.headCountKv / cfg.headCount
                val qBase = head * cfg.keyLength
                var maxScore = Float.NEGATIVE_INFINITY
                for (t in windowStart..position) {
                    var dot = 0f
                    val kBase = t * cfg.headCountKv * cfg.keyLength + kvHead * cfg.keyLength
                    for (d in 0 until cfg.keyLength) {
                        dot += q[qBase + d] * kCacheL[kBase + d]
                    }
                    val s = dot * scale
                    scores[t] = s
                    if (s > maxScore) maxScore = s
                }
                var sum = 0f
                for (t in windowStart..position) {
                    val e = exp((scores[t] - maxScore).toDouble()).toFloat()
                    scores[t] = e
                    sum += e
                }
                val invSum = 1.0f / sum
                val outBase = head * cfg.valueLength
                for (d in 0 until cfg.valueLength) attnHeads[outBase + d] = 0f
                for (t in windowStart..position) {
                    val prob = scores[t] * invSum
                    val vBase = t * cfg.headCountKv * cfg.valueLength + kvHead * cfg.valueLength
                    for (d in 0 until cfg.valueLength) {
                        attnHeads[outBase + d] += prob * vCacheL[vBase + d]
                    }
                }
            }
            matVec(layer.attnOutput, attnHeads, residual)
            for (i in 0 until emb) x[i] += residual[i]

            // --- MLP block (pre-norm, SwiGLU) ---
            rmsNormInto(x, layer.ffnNorm, h)
            matVec(layer.ffnGate, h, gate)
            matVec(layer.ffnUp, h, up)
            for (i in gate.indices) {
                val g = gate[i]
                val silu = g / (1.0f + exp(-g.toDouble()).toFloat())
                gate[i] = silu * up[i]
            }
            matVec(layer.ffnDown, gate, residual)
            for (i in 0 until emb) x[i] += residual[i]
        }

        rmsNormInto(x, outputNorm, h)
        val logits = FloatArray(config.vocabSize)
        matVec(output, h, logits)
        return logits
    }

    private fun matVec(handle: TensorHandle, input: FloatArray, out: FloatArray) {
        val buf = handle.buffer
        val type = handle.type
        val n = handle.inFeatures
        val rows = handle.outFeatures
        val rb = handle.rowBytes
        for (row in 0 until rows) {
            out[row] = QuantKernels.dot(buf, row * rb, type, input, 0, n)
        }
    }

    private fun rmsNormInto(input: FloatArray, weight: FloatArray, out: FloatArray) {
        var ss = 0f
        for (i in input.indices) {
            val v = input[i]
            ss += v * v
        }
        val scale = (1.0 / sqrt((ss / input.size + config.rmsEps).toDouble())).toFloat()
        for (i in input.indices) out[i] = input[i] * scale * weight[i]
    }

    private fun applyPerHeadNorm(vec: FloatArray, heads: Int, headDim: Int, weight: FloatArray) {
        for (head in 0 until heads) {
            val base = head * headDim
            var ss = 0f
            for (d in 0 until headDim) {
                val val_ = vec[base + d]
                ss += val_ * val_
            }
            val scale = (1.0 / sqrt((ss / headDim + config.rmsEps).toDouble())).toFloat()
            for (d in 0 until headDim) vec[base + d] = vec[base + d] * scale * weight[d]
        }
    }

    private fun applyRope(vec: FloatArray, heads: Int, headDim: Int, position: Int) {
        if (ropeHalf == 0) return
        val ropeDim = config.ropeDimCount
        val cosBase = position * ropeHalf
        for (head in 0 until heads) {
            val base = head * headDim
            for (i in 0 until ropeHalf) {
                val cos = cosTable[cosBase + i]
                val sin = sinTable[cosBase + i]
                val a = vec[base + i]
                val b = vec[base + ropeHalf + i]
                vec[base + i] = a * cos - b * sin
                vec[base + ropeHalf + i] = b * cos + a * sin
            }
            // dims beyond ropeDimCount pass through unchanged
            @Suppress("UNUSED_EXPRESSION")
            ropeDim
        }
    }

    override fun close() {
        source.close()
    }
}
