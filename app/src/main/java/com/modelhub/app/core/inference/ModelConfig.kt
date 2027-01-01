package com.modelhub.app.core.inference

import com.modelhub.app.core.gguf.GgufFile
import com.modelhub.app.core.gguf.GgufMetadata.archGetDouble
import com.modelhub.app.core.gguf.GgufMetadata.archGetFloat
import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.pow

/** Thrown when a GGUF file's architecture is not runnable by this engine. */
class UnsupportedModelException(message: String) : Exception(message)

/**
 * Runtime configuration derived from GGUF metadata for the llama / qwen2 /
 * qwen3 architecture family (pre-norm transformer with RMSNorm, RoPE,
 * SwiGLU MLP and optional GQA / QKV biases / QK-norm — all detected from
 * tensor presence, so Mistral-style GGUFs, which use the "llama" arch,
 * work unchanged).
 */
data class ModelConfig(
    val architecture: String,
    val contextLength: Int,
    val embeddingLength: Int,
    val blockCount: Int,
    val headCount: Int,
    val headCountKv: Int,
    /** Per-head key/query dimension (attention.key_length). */
    val keyLength: Int,
    /** Per-head value dimension (attention.value_length). */
    val valueLength: Int,
    val feedForwardLength: Int,
    val ropeDimCount: Int,
    val ropeBase: Float,
    /** 0 = none, 1 = linear, 2 = yarn (ggml rope scaling types 0/1/2). */
    val ropeScalingType: Int,
    val ropeScalingFactor: Float,
    val yarnAttnFactor: Float,
    val yarnBetaFast: Float,
    val yarnBetaSlow: Float,
    val yarnOriginalContextLength: Int,
    val rmsEps: Float,
    /** 0 = no sliding window. */
    val slidingWindow: Int,
    val vocabSize: Int,
) {
    val headDim: Int get() = keyLength

    /** Effective scale applied to queries after RoPE (YaRN magnitude correction). */
    val qScale: Float
        get() = if (ropeScalingType == ROPE_SCALING_YARN) {
            yarnAttnFactor * (1.0f + 0.1f * ln(ropeScalingFactor))
        } else {
            1.0f
        }

    /**
     * Per-dimension RoPE frequencies theta_i for i in 0 until ropeDimCount/2,
     * with linear/YaRN correction applied (mirrors ggml's rope_yarn).
     */
    fun ropeFrequencies(): FloatArray {
        val half = ropeDimCount / 2
        val freqs = FloatArray(half)
        for (i in 0 until half) {
            val theta = ropeBase.toDouble().pow(-2.0 * i / ropeDimCount)
            freqs[i] = when (ropeScalingType) {
                ROPE_SCALING_LINEAR -> (theta / ropeScalingFactor).toFloat()
                ROPE_SCALING_YARN -> {
                    val (low, high) = yarnCorrectionDims()
                    val rampMix = yarnRamp(low.toFloat(), high.toFloat(), i) * 1.0f
                    val interpolated = theta / ropeScalingFactor
                    (interpolated * (1.0 - rampMix) + theta * rampMix).toFloat()
                }
                else -> theta.toFloat()
            }
        }
        return freqs
    }

    private fun yarnRamp(low: Float, high: Float, i: Int): Float {
        val y = (i - low) / maxOf(0.001f, high - low)
        return 1.0f - y.coerceIn(0f, 1f)
    }

    private fun yarnCorrectionDims(): Pair<Int, Int> {
        val half = ropeDimCount / 2
        val origCtx = yarnOriginalContextLength.coerceAtLeast(1).toDouble()
        fun boundary(beta: Float): Double =
            half * ln(origCtx / (2.0 * PI * beta)) / ln(ropeBase.toDouble())
        val low = floor(boundary(yarnBetaFast)).toInt().coerceIn(0, half)
        val high = ceil(boundary(yarnBetaSlow)).toInt().coerceIn(0, half)
        return low to high
    }

    /** Exact KV-cache bytes per token (K: keyLength dims, V: valueLength dims, all layers). */
    fun kvBytesPerToken(): Long {
        val perLayer = (keyLength.toLong() + valueLength.toLong()) * headCountKv * 4L
        return perLayer * blockCount
    }

    companion object {
        const val ROPE_SCALING_NONE = 0
        const val ROPE_SCALING_LINEAR = 1
        const val ROPE_SCALING_YARN = 2

        val SUPPORTED_ARCHITECTURES = setOf("llama", "qwen2", "qwen3")

        fun fromGguf(file: GgufFile): ModelConfig {
            val arch = file.architecture
                ?: throw UnsupportedModelException("GGUF metadata is missing general.architecture")
            if (arch !in SUPPORTED_ARCHITECTURES) {
                throw UnsupportedModelException(
                    "Architecture '$arch' is not supported by Model Hub's local engine yet. " +
                        "Supported architectures: llama (incl. Mistral), qwen2, qwen3."
                )
            }
            val meta = file.metadata
            fun archInt(suffix: String, default: Int? = null): Int =
                meta["$arch.$suffix"]?.asInt() ?: default
                    ?: throw UnsupportedModelException("GGUF metadata is missing required key '$arch.$suffix'")
            fun archIntOrNull(suffix: String): Int? = meta["$arch.$suffix"]?.asInt()

            val embeddingLength = archInt("embedding_length")
            val headCount = archInt("attention.head_count")
            val keyLength = archIntOrNull("attention.key_length") ?: (embeddingLength / headCount)
            val valueLength = archIntOrNull("attention.value_length") ?: keyLength
            val scalingFactor = meta.archGetFloat(arch, "rope.scaling.factor") ?: 1.0f
            val scalingType = archInt("rope.scaling.type", ROPE_SCALING_NONE)
            val yarnAttnFactor = meta.archGetFloat(arch, "rope.scaling.yarn_attn_factor")
                ?: if (scalingType == ROPE_SCALING_YARN && scalingFactor > 1.0f) {
                    (0.1 * ln(scalingFactor.toDouble()) + 1.0).toFloat()
                } else {
                    1.0f
                }
            return ModelConfig(
                architecture = arch,
                contextLength = archInt("context_length"),
                embeddingLength = embeddingLength,
                blockCount = archInt("block_count"),
                headCount = headCount,
                headCountKv = archIntOrNull("attention.head_count_kv") ?: headCount,
                keyLength = keyLength,
                valueLength = valueLength,
                feedForwardLength = archInt("feed_forward_length"),
                ropeDimCount = archIntOrNull("rope.dimension_count") ?: keyLength,
                ropeBase = meta.archGetFloat(arch, "rope.freq_base") ?: 10000.0f,
                ropeScalingType = scalingType,
                ropeScalingFactor = scalingFactor,
                yarnAttnFactor = yarnAttnFactor,
                yarnBetaFast = meta.archGetFloat(arch, "rope.scaling.yarn_beta_fast") ?: 32.0f,
                yarnBetaSlow = meta.archGetFloat(arch, "rope.scaling.yarn_beta_slow") ?: 1.0f,
                yarnOriginalContextLength = archIntOrNull("rope.scaling.original_context_length")
                    ?: archInt("context_length"),
                rmsEps = meta.archGetFloat(arch, "attention.layer_norm_rms_epsilon") ?: 1e-5f,
                slidingWindow = archInt("attention.sliding_window", 0),
                vocabSize = archIntOrNull("vocab_size")
                    ?: file.tensor("token_embd")?.dims?.getOrNull(1)?.toInt()
                    ?: file.tensor("output")?.dims?.getOrNull(1)?.toInt()
                    ?: throw UnsupportedModelException("Cannot determine vocabulary size from GGUF metadata"),
            )
        }
    }
}
