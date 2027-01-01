package com.modelhub.app.data.download

import org.json.JSONObject

enum class DownloadStatus { QUEUED, RUNNING, PAUSED, FAILED, COMPLETED }

/**
 * One model-file download. [localRelativePath] is relative to the models
 * directory (e.g. "Qwen__Qwen2.5-0.5B-Instruct-GGUF/model-q4_k_m.gguf").
 * Partial downloads live next to it with a ".part" suffix and are resumed
 * with an HTTP Range request.
 *
 * [groupId] ties together the files of one model download (multi-file plans);
 * null for standalone single-file downloads. [expectedSha256], when known
 * from the Hub listing, is verified before the file may be marked COMPLETED.
 *
 * Pure data + JSON serialization: no Android imports, so it is unit-testable.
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
    val groupId: String? = null,
    val expectedSha256: String? = null,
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
            put("groupId", r.groupId ?: JSONObject.NULL)
            put("expectedSha256", r.expectedSha256 ?: JSONObject.NULL)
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
            groupId = if (o.isNull("groupId")) null else o.optString("groupId").ifBlank { null },
            expectedSha256 = if (o.isNull("expectedSha256")) null else o.optString("expectedSha256").ifBlank { null },
        )
    }
}

/** Safe path helpers shared by the download stack (pure, unit-testable). */
object DownloadPaths {
    fun sanitize(modelId: String): String =
        modelId.replace("/", "__").replace(Regex("[^A-Za-z0-9._-]"), "_")
}
