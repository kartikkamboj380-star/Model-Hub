package com.modelhub.app.data.speed

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

/** Speed-test metrics (brief §7.15): measured numbers only. */
class SpeedTestTest {

    @TempDir
    lateinit var tmp: Path

    @Test
    fun collectorComputesLoadTtftAndThroughput() {
        var clock = 0L
        val collector = SpeedTestCollector(now = { clock })
        collector.markStart()
        clock += 1_200
        collector.markLoaded()
        clock += 350
        collector.markToken()
        repeat(9) {
            clock += 150
            collector.markToken()
        }
        val result = collector.build("q4_k_m", "/m/model.gguf", 491_400_032L, "fixed prompt")!!
        assertEquals(1_200L, result.loadMillis)
        assertEquals(350L, result.timeToFirstTokenMillis)
        assertTrue(result.tokensPerSecond > 7.0 && result.tokensPerSecond < 7.5, "tps=${result.tokensPerSecond}")
        assertEquals(10, result.totalTokens)
        assertEquals("OK", result.rating())
    }

    @Test
    fun ratingBands() {
        fun tps(v: Double) = SpeedTestResult("m", "/m", 0L, 0L, 0L, v, 10, "p", 0L).rating()
        assertEquals("Fast", tps(9.0))
        assertEquals("OK", tps(4.0))
        assertEquals("Slow", tps(1.0))
    }

    @Test
    fun incompleteRunsReturnNullAndStoreKeepsLatestPerModel() {
        var clock = 0L
        val collector = SpeedTestCollector(now = { clock })
        collector.markStart()
        assertNull(collector.build("m", "/m", 0L, "p"))
        val store = SpeedTestStoreCore(tmp.toFile())
        store.save(SpeedTestResult("a", "/a", 1L, 10L, 20L, 5.0, 30, "p", 100L))
        store.save(SpeedTestResult("a", "/a", 1L, 11L, 21L, 6.0, 31, "p", 200L))
        assertEquals(6.0, store.latestFor("/a")!!.tokensPerSecond, 1e-9)
    }
}
