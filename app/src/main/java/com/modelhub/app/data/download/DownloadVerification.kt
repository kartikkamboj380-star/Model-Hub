package com.modelhub.app.data.download

import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest

/**
 * Post-download verification helpers (pure JVM, unit-testable).
 * A download is only COMPLETED when its byte size matches, the content is a
 * real GGUF (when expected), and the LFS SHA-256 matches when the Hub
 * publishes one. Anything else stays FAILED with a human-readable reason.
 */
object DownloadVerification {

    /** Streams the file through SHA-256 and returns lowercase hex. */
    fun sha256Hex(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { input ->
            val buf = ByteArray(1 shl 20)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                digest.update(buf, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    /** GGUF magic: "GGUF" little-endian = 0x46 0x55 0x47 0x47. */
    fun looksLikeGguf(file: File): Boolean {
        if (file.length() < 4) return false
        FileInputStream(file).use { input ->
            val magic = ByteArray(4)
            var read = 0
            while (read < 4) {
                val n = input.read(magic, read, 4 - read)
                if (n < 0) return false
                read += n
            }
            return magic[0] == 'G'.code.toByte() && magic[1] == 'G'.code.toByte() &&
                magic[2] == 'U'.code.toByte() && magic[3] == 'F'.code.toByte()
        }
    }

    /**
     * Hub repo-relative filenames may contain subfolders ("data/00001.gguf").
     * Normalizes them for safe joining under the model directory: no absolute
     * paths, no "..", no leading separators; segments keep the folder structure.
     */
    fun safeRelativeName(filename: String): String? {
        val parts = filename.split('/').filter { it.isNotBlank() }
        if (parts.isEmpty()) return null
        if (parts.any { it == "." || it == ".." || it.contains('\\') }) return null
        return parts.joinToString("/")
    }
}

/**
 * Pure aggregation of one download group (all files of a model plan) so the
 * UI can show a single truthful progress/status for the whole model.
 */
object GroupProgress {

    data class GroupState(
        val status: DownloadStatus,
        val downloadedBytes: Long,
        val totalBytes: Long,
        /** Message of the first failed file, if any. */
        val errorMessage: String?,
        val filesTotal: Int,
        val filesCompleted: Int,
    ) {
        val fraction: Float get() = if (totalBytes > 0) (downloadedBytes.toFloat() / totalBytes).coerceIn(0f, 1f) else 0f
    }

    fun aggregate(records: List<DownloadRecord>): GroupState? {
        if (records.isEmpty()) return null
        val downloaded = records.sumOf { it.downloadedBytes }
        val total = records.sumOf { it.totalBytes }
        val completed = records.count { it.status == DownloadStatus.COMPLETED }
        val failed = records.filter { it.status == DownloadStatus.FAILED }
        val running = records.any { it.status == DownloadStatus.RUNNING }
        val queued = records.any { it.status == DownloadStatus.QUEUED }
        val paused = records.any { it.status == DownloadStatus.PAUSED }

        val status = when {
            failed.isNotEmpty() -> DownloadStatus.FAILED
            completed == records.size -> DownloadStatus.COMPLETED
            running -> DownloadStatus.RUNNING
            queued -> DownloadStatus.QUEUED
            paused -> DownloadStatus.PAUSED
            else -> DownloadStatus.QUEUED
        }
        return GroupState(
            status = status,
            downloadedBytes = downloaded,
            totalBytes = total,
            errorMessage = failed.firstOrNull()?.errorMessage,
            filesTotal = records.size,
            filesCompleted = completed,
        )
    }
}
