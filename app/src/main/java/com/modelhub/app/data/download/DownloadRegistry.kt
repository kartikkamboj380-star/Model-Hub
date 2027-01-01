package com.modelhub.app.data.download

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

enum class DownloadStatus { QUEUED, RUNNING, PAUSED, FAILED, COMPLETED }

/**
 * One model-file download. [localRelativePath] is relative to the models
 * directory (e.g. "Qwen__Qwen2.5-0.5B-Instruct-GGUF/model-q4_k_m.gguf").
 * Partial downloads live next to it with a ".part" suffix and are resumed
 * with an HTTP Range request.
 */
data class DownloadRecord(
    val id: String,
    val modelId: String,
    val filename: String,
    val url: String,
    val totalBytes: Long,
    val downloadedBytes: Long,
    val status: DownloadStatus,
    val errorMessage: String? = null,
    val createdAtMillis: Long,
    val localRelativePath: String,
) {
    val progressFraction: Float
        get() = if (totalBytes > 0) (downloadedBytes.toFloat() / totalBytes).coerceIn(0f, 1f) else 0f

    val isActive: Boolean get() = status == DownloadStatus.QUEUED || status == DownloadStatus.RUNNING

    companion object {
        fun toJson(r: DownloadRecord): JSONObject = JSONObject().apply {
            put("id", r.id)
            put("modelId", r.modelId)
            put("filename", r.filename)
            put("url", r.url)
            put("totalBytes", r.totalBytes)
            put("downloadedBytes", r.downloadedBytes)
            put("status", r.status.name)
            put("errorMessage", r.errorMessage ?: JSONObject.NULL)
            put("createdAtMillis", r.createdAtMillis)
            put("localRelativePath", r.localRelativePath)
        }

        fun fromJson(o: JSONObject): DownloadRecord = DownloadRecord(
            id = o.getString("id"),
            modelId = o.getString("modelId"),
            filename = o.getString("filename"),
            url = o.getString("url"),
            totalBytes = o.optLong("totalBytes"),
            downloadedBytes = o.optLong("downloadedBytes"),
            status = runCatching { DownloadStatus.valueOf(o.getString("status")) }
                .getOrDefault(DownloadStatus.FAILED),
            errorMessage = if (o.isNull("errorMessage")) null else o.optString("errorMessage").ifBlank { null },
            createdAtMillis = o.optLong("createdAtMillis"),
            localRelativePath = o.getString("localRelativePath"),
        )
    }
}

/**
 * Persistent download registry (JSON file in internal storage) exposed as a
 * [StateFlow]. All mutations are serialized and written atomically
 * (temp file + rename) so process death cannot corrupt the state.
 */
class DownloadRegistry(context: Context) {

    private val file = File(context.applicationContext.filesDir, "downloads_registry.json")
    private val tmpFile = File(context.applicationContext.filesDir, "downloads_registry.json.tmp")
    private val mutex = Mutex()

    private val _records = MutableStateFlow<List<DownloadRecord>>(emptyList())
    val records: StateFlow<List<DownloadRecord>> = _records.asStateFlow()

    suspend fun load() {
        mutex.withLock {
            val loaded = try {
                if (file.exists()) {
                    val arr = JSONArray(file.readText())
                    (0 until arr.length()).mapNotNull { i ->
                        runCatching { DownloadRecord.fromJson(arr.getJSONObject(i)) }.getOrNull()
                    }
                } else {
                    emptyList()
                }
            } catch (e: Exception) {
                emptyList()
            }
            _records.value = loaded.sortedByDescending { it.createdAtMillis }
        }
    }

    fun findById(id: String): DownloadRecord? = _records.value.firstOrNull { it.id == id }

    fun findForFile(modelId: String, filename: String): DownloadRecord? =
        _records.value.firstOrNull { it.modelId == modelId && it.filename == filename }

    fun findForPath(relativePath: String): DownloadRecord? =
        _records.value.firstOrNull { it.localRelativePath == relativePath }

    suspend fun upsert(record: DownloadRecord) {
        mutex.withLock {
            val next = _records.value.filter { it.id != record.id } + record
            persistLocked(next)
        }
    }

    suspend fun update(id: String, transform: (DownloadRecord) -> DownloadRecord) {
        mutex.withLock {
            val current = _records.value.firstOrNull { it.id == id } ?: return
            val next = _records.value.map { if (it.id == id) transform(current) else it }
            persistLocked(next)
        }
    }

    suspend fun remove(id: String) {
        mutex.withLock {
            persistLocked(_records.value.filter { it.id != id })
        }
    }

    private fun persistLocked(next: List<DownloadRecord>) {
        val sorted = next.sortedByDescending { it.createdAtMillis }
        _records.value = sorted
        val arr = JSONArray()
        sorted.forEach { arr.put(DownloadRecord.toJson(it)) }
        tmpFile.writeText(arr.toString())
        if (!tmpFile.renameTo(file)) {
            // Fall back to direct write if rename fails (same filesystem, defensive).
            file.writeText(arr.toString())
            tmpFile.delete()
        }
    }
}
