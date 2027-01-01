package com.modelhub.app.core

import com.modelhub.app.core.compat.CompatLevel
import com.modelhub.app.core.compat.CompatibilityEngine
import com.modelhub.app.core.compat.DeviceProfile
import com.modelhub.app.core.compat.ModelSizeInfo
import com.modelhub.app.core.inference.Samplers
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.random.Random

class CompatibilityAndSamplingTest {

    private val device8Gb = DeviceProfile(
        totalRamBytes = 8L * 1024 * 1024 * 1024,
        freeStorageBytes = 50L * 1024 * 1024 * 1024,
        cpuCores = 8,
        abis = listOf("arm64-v8a"),
        androidVersion = 35,
        deviceName = "TestPhone",
    )

    @Test
    fun smallModelIsRecommendedOn8GbDevice() {
        // ~0.5B Q4 file (400 MB): peak = 440 MB weights + 66 MB KV fallback + 384 MB overhead ≈ 0.87 GiB
        val result = CompatibilityEngine.evaluate(device8Gb, ModelSizeInfo(fileSizeBytes = 400_000_000L))
        assertEquals(CompatLevel.RECOMMENDED, result.level)
        assertEquals(true, result.storageOk)
    }

    @Test
    fun mediumModelIsTightOn8GbDevice() {
        // 3.4 GB file: peak ≈ 3.74 + 0.51 + 0.40 ≈ 4.65 GiB — between 45% (3.87 GiB) and 60% (5.15 GiB) of 8 GiB
        val result = CompatibilityEngine.evaluate(device8Gb, ModelSizeInfo(fileSizeBytes = 3_400_000_000L))
        assertEquals(CompatLevel.TIGHT, result.level)
        assertTrue(result.reasons.any { it.contains("May be slow") })
    }

    @Test
    fun smallModelRunsWellOn8GbDevice() {
        // 1.5 GB file: peak ≈ 1.65 + KV + 0.38 ≈ ~2.4 GiB — under 45% of 8 GiB
        val result = CompatibilityEngine.evaluate(device8Gb, ModelSizeInfo(fileSizeBytes = 1_500_000_000L))
        assertEquals(CompatLevel.RECOMMENDED, result.level)
    }

    @Test
    fun overSixtyPercentIsTooBigEvenIfItFits() {
        // 4.5 GB file: peak ≈ 4.95 + 0.7 + 0.38 ≈ ~6.0 GiB — over 60% of 8 GiB but under 100%
        val result = CompatibilityEngine.evaluate(device8Gb, ModelSizeInfo(fileSizeBytes = 4_500_000_000L))
        assertEquals(CompatLevel.TOO_LARGE, result.level)
        assertTrue(result.reasons.any { it.contains("60%") })
    }

    @Test
    fun oversizedModelIsRejected() {
        // 7.5 GB file cannot fit in 8 GiB RAM
        val result = CompatibilityEngine.evaluate(device8Gb, ModelSizeInfo(fileSizeBytes = 7_500_000_000L))
        assertEquals(CompatLevel.TOO_LARGE, result.level)
        assertTrue(result.reasons.any { it.contains("exceeds") || it.contains("60%") })
    }

    @Test
    fun unknownSizeIsUnknown() {
        val result = CompatibilityEngine.evaluate(device8Gb, ModelSizeInfo())
        assertEquals(CompatLevel.UNKNOWN, result.level)
    }

    @Test
    fun insufficientStorageIsFlagged() {
        val cramped = device8Gb.copy(freeStorageBytes = 100L * 1024 * 1024)
        val result = CompatibilityEngine.evaluate(cramped, ModelSizeInfo(fileSizeBytes = 400_000_000L))
        assertFalse(result.storageOk)
        assertTrue(result.reasons.any { it.contains("storage") })
    }

    @Test
    fun exactKvEstimateUsesArchitectureMetadata() {
        // 32 layers, 8 KV heads, head_dim 128, ctx capped 2048:
        // KV = (128+128) * 8 * 4 * 32 * 2048 = 512 MiB exactly.
        val model = ModelSizeInfo(
            fileSizeBytes = 4_000_000_000L,
            blockCount = 32,
            headCountKv = 8,
            keyLength = 128,
            valueLength = 128,
            contextLength = 8192,
        )
        val result = CompatibilityEngine.evaluate(device8Gb, model)
        val expectedWeights = (4_000_000_000L * 1.10).toLong()
        val expectedKv = 512L * 1024 * 1024
        val expectedPeak = expectedWeights + expectedKv + 384L * 1024 * 1024
        assertEquals(expectedPeak, result.estimatedPeakBytes)
    }

    @Test
    fun greedySamplerPicksArgmax() {
        val sampler = Samplers.greedy()
        assertEquals(2, sampler.sample(floatArrayOf(0.1f, 0.2f, 9f, -1f)))
        assertEquals(0, Samplers.argmax(floatArrayOf(5f, 1f)))
    }

    @Test
    fun zeroTemperatureIsGreedy() {
        val sampler = Samplers.stochastic(temperature = 0f, topK = 0, topP = 1f, random = Random(1))
        assertEquals(1, sampler.sample(floatArrayOf(0f, 3f, 1f)))
    }

    @Test
    fun topKOneIsGreedy() {
        val sampler = Samplers.stochastic(temperature = 1.0f, topK = 1, topP = 1f, random = Random(42))
        repeat(20) {
            assertEquals(0, sampler.sample(floatArrayOf(10f, 0f, 0f)))
        }
    }

    @Test
    fun stochasticSamplerIsDeterministicWithSeedAndExplores() {
        val logits = floatArrayOf(2f, 1.9f, 1.8f, 0f)
        fun draws(seed: Long): List<Int> {
            val sampler = Samplers.stochastic(temperature = 1.0f, topK = 0, topP = 1.0f, random = Random(seed))
            return (1..50).map { sampler.sample(logits) }
        }
        assertEquals(draws(7), draws(7))
        // With a moderate temperature the sampler should not always pick argmax.
        assertTrue(draws(7).any { it != 0 })
    }
}
