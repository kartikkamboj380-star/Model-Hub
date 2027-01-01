package com.modelhub.app.core.inference

import com.modelhub.app.core.tokenizer.Tokenizer
import kotlin.random.Random

/** Picks the next token id from a logit vector. */
fun interface Sampler {
    fun sample(logits: FloatArray): Int
}

object Samplers {

    fun argmax(logits: FloatArray): Int {
        var best = 0
        var bestVal = logits[0]
        for (i in 1 until logits.size) {
            if (logits[i] > bestVal) {
                bestVal = logits[i]
                best = i
            }
        }
        return best
    }

    fun greedy(): Sampler = Sampler { logits -> argmax(logits) }

    /**
     * Temperature sampling with optional top-k and nucleus (top-p) filtering.
     * temperature <= 0 behaves as greedy. topK <= 0 disables the top-k filter.
     */
    fun stochastic(
        temperature: Float,
        topK: Int,
        topP: Float,
        random: Random = Random.Default,
    ): Sampler {
        if (temperature <= 0f) return greedy()
        return Sampler { logits ->
            val n = logits.size
            var maxLogit = Float.NEGATIVE_INFINITY
            for (v in logits) if (v > maxLogit) maxLogit = v

            // Probability proportional to exp((logit - max) / temp); unnormalized is fine.
            val probs = FloatArray(n)
            var total = 0f
            for (i in 0 until n) {
                val p = kotlin.math.exp(((logits[i] - maxLogit) / temperature).toDouble()).toFloat()
                probs[i] = p
                total += p
            }
            if (total <= 0f || total.isNaN()) return@Sampler argmax(logits)
            for (i in 0 until n) probs[i] /= total

            val order = (0 until n).sortedByDescending { probs[it] }
            val keep = BooleanArray(n) { true }
            if (topK in 1 until n) {
                for (rank in topK until n) keep[order[rank]] = false
            }
            if (topP in 0f..1f && topP < 1f) {
                var cumulative = 0f
                var keptAny = false
                for (idx in order) {
                    if (!keep[idx]) continue
                    if (keptAny && cumulative + probs[idx] > topP) {
                        keep[idx] = false
                    } else {
                        cumulative += probs[idx]
                        keptAny = true
                    }
                }
            }

            var keptTotal = 0f
            for (i in 0 until n) if (keep[i]) keptTotal += probs[i]
            if (keptTotal <= 0f) return@Sampler argmax(logits)
            var r = random.nextFloat() * keptTotal
            for (i in 0 until n) {
                if (!keep[i]) continue
                r -= probs[i]
                if (r <= 0f) return@Sampler i
            }
            argmax(logits)
        }
    }

    fun create(temperature: Float, topK: Int, topP: Float, seed: Long?): Sampler {
        val random = if (seed != null) Random(seed) else Random.Default
        return stochastic(temperature, topK, topP, random)
    }
}

/**
 * Token generation loop: prefills the prompt, then samples autoregressively,
 * invoking [onToken] for every generated token (including a terminating stop
 * token). Stops at [maxNewTokens], at a stop token, when the context is full,
 * or when [isCancelled] becomes true (checked between tokens).
 */
class TextGenerator(
    private val engine: InferenceEngine,
    private val tokenizer: Tokenizer,
) {
    fun generate(
        promptIds: IntArray,
        maxNewTokens: Int,
        sampler: Sampler,
        isCancelled: () -> Boolean = { false },
        onToken: (tokenId: Int, piece: String) -> Unit = { _, _ -> },
    ): List<Int> {
        require(promptIds.isNotEmpty()) { "prompt must contain at least one token" }
        require(promptIds.size <= engine.maxContext) {
            "prompt of ${promptIds.size} tokens exceeds the ${engine.maxContext}-token context"
        }
        engine.reset()
        var position = 0
        var logits: FloatArray? = null
        for (id in promptIds) {
            logits = engine.forward(id, position)
            position++
        }
        val generated = ArrayList<Int>()
        val stopIds = tokenizer.stopTokenIds
        for (step in 0 until maxNewTokens) {
            if (isCancelled()) break
            val current = logits ?: break
            val next = sampler.sample(current)
            generated.add(next)
            onToken(next, tokenizer.decode(next))
            if (next in stopIds) break
            if (step == maxNewTokens - 1) break
            if (position >= engine.maxContext) break
            logits = engine.forward(next, position)
            position++
        }
        return generated
    }
}
