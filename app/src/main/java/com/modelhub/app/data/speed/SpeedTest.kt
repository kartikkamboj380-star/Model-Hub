package com.modelhub.app.data.speed

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** One measured speed-test run (brief §7.15). Never a prediction — measured. */
data class SpeedTestResult(
    val modelName: String,
    val modelPath: String,
    val sizeBytes: Long,
    val loadMillis: Long,
    val timeToFirstTokenMillis: Long,
    val tokensPerSecond: Double,
    val totalTokens: Int,
    val prompt: String,
    val finishedAtMillis: Long,
) {
    /**
     * Rating bands are DEFAULTS, explicitly not calibrated yet (brief §11/§15
     * forbid claiming measured performance without hardware runs):
     *  - ≥ 8 tokens/s → Fast
     *  - ≥ 3 tokens/s → OK
     *  - otherwise → Slow
     */
    fun rating(): String = when {
        tokensPerSecond >= 8.0 -> "Fast"
        tokensPerSecond >= 3.0 -> "OK"
        else -> "Slow"
    }

    fun toJson(): JSONObject = JSONObject()
        .put("modelName", modelName)
        .put("modelPath", modelPath)
        .put("sizeBytes", sizeBytes)
        .put("loadMillis", loadMillis)
        .put("timeToFirstTokenMillis", timeToFirstTokenMillis)
        .put("tokensPerSecond", tokensPerSecond)
        .put("totalTokens", totalTokens)
        .put("prompt", prompt)
        .put("finishedAtMillis", finishedAtMillis)

    companion object {
        fun fromJson(o: JSONObject): SpeedTestResult = SpeedTestResult(
            modelName = o.optString("modelName"),
            modelPath = o.optString("modelPath"),
            sizeBytes = o.optLong("sizeBytes"),
            loadMillis = o.optLong("loadMillis"),
            timeToFirstTokenMillis = o.optLong("timeToFirstTokenMillis"),
            tokensPerSecond = o.optDouble("tokensPerSecond"),
            totalTokens = o.optInt("totalTokens"),
            prompt = o.optString("prompt"),
            finishedAtMillis = o.optLong("finishedAtMillis"),
        )
    }
}

/**
 * Pure stopwatch collector: the screen reports lifecycle events, this class
 * computes the metrics. Unit-tested with fake clocks.
 */
class SpeedTestCollector(private val now: () -> Long = { System.currentTimeMillis() }) {
    private var startedAt: Long = -1
    private var loadedAt: Long = -1
    private var firstTokenAt: Long = -1
    private var lastTokenAt: Long = -1
    private var tokenCount = 0

    fun markStart() {
        startedAt = now()
    }

    fun markLoaded() {
        loadedAt = now()
    }

    fun markToken() {
        val t = now()
        if (firstTokenAt < 0) firstTokenAt = t
        lastTokenAt = t
        tokenCount++
    }

    fun build(modelName: String, modelPath: String, sizeBytes: Long, prompt: String): SpeedTestResult? {
        if (startedAt < 0 || loadedAt < 0 || firstTokenAt < 0) return null
        val span = (lastTokenAt - firstTokenAt).coerceAtLeast(1)
        val seconds = span / 1000.0
        val tps = if (tokenCount >= 2) tokenCount / seconds else 0.0
        return SpeedTestResult(
            modelName = modelName,
            modelPath = modelPath,
            sizeBytes = sizeBytes,
            loadMillis = loadedAt - startedAt,
            timeToFirstTokenMillis = firstTokenAt - loadedAt,
            tokensPerSecond = tps,
            totalTokens = tokenCount,
            prompt = prompt,
            finishedAtMillis = lastTokenAt,
        )
    }
}

/** Pure core store: latest result per model path (one JSON file). */
open class SpeedTestStoreCore(private val dir: File) {
    private val file get() = File(dir, "speed_tests.json")
    private val tmp get() = File(dir, "speed_tests.json.tmp")

    fun all(): List<SpeedTestResult> {
        if (!file.exists()) return emptyList()
        return runCatching {
            val arr = JSONArray(file.readText())
            (0 until arr.length()).mapNotNull { i -> arr.optJSONObject(i)?.let { SpeedTestResult.fromJson(it) } }
        }.getOrDefault(emptyList())
    }

    fun latestFor(modelPath: String): SpeedTestResult? =
        all().filter { it.modelPath == modelPath }.maxByOrNull { it.finishedAtMillis }

    fun save(result: SpeedTestResult) {
        val next = all().filter { it.modelPath != result.modelPath } + result
        val arr = JSONArray()
        next.sortedByDescending { it.finishedAtMillis }.take(50).forEach { arr.put(it.toJson()) }
        tmp.writeText(arr.toString())
        if (!tmp.renameTo(file)) {
            file.writeText(arr.toString())
            tmp.delete()
        }
    }
}


/** Android store: results live in filesDir (app-private). */
class SpeedTestStore(context: Context) : SpeedTestStoreCore(speedDir(context))


private fun speedDir(context: android.content.Context): java.io.File {
    val dir = context.getApplicationContext().getFilesDir()
    dir.mkdirs()
    return dir
}
