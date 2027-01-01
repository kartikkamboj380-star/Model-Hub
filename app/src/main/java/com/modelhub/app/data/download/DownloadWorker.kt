package com.modelhub.app.data.download

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.modelhub.app.ModelHubApp
import com.modelhub.app.data.hf.HfApiClient
import com.modelhub.app.data.hf.HfException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection

/**
 * Downloads one GGUF file with HTTP Range resume into a ".part" file, then
 * atomically renames it to its final location after verifying size and the
 * GGUF magic. Progress is published to the [DownloadRegistry] (UI) and to
 * WorkManager (foreground notification).
 */
class DownloadWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    private val container get() = (applicationContext as ModelHubApp).container
    private val registry get() = container.downloadRegistry

    override suspend fun getForegroundInfo(): ForegroundInfo {
        // WorkManager calls this before doWork(), outside its try/catch. A
        // throw here fails the worker before it starts, so fall back to a
        // minimal notification instead of propagating.
        return try {
            val recordId = inputData.getString(KEY_RECORD_ID) ?: ""
            val record = registry.findById(recordId)
            foregroundInfo(record)
        } catch (e: Exception) {
            android.util.Log.w(TAG, "getForegroundInfo failed, using minimal notification", e)
            minimalForegroundInfo()
        }
    }

    private fun minimalForegroundInfo(): ForegroundInfo {
        ensureChannel(applicationContext)
        val notification: Notification = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("Downloading model")
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
        return if (Build.VERSION.SDK_INT >= 29) {
            ForegroundInfo(1, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(1, notification)
        }
    }

    override suspend fun doWork(): Result {
        val recordId = inputData.getString(KEY_RECORD_ID) ?: return Result.failure()
        val record = registry.findById(recordId) ?: return Result.failure()
        val modelsDir = container.modelsDir
        val finalFile = File(modelsDir, record.localRelativePath)
        val partFile = File(modelsDir, record.localRelativePath + ".part")
        finalFile.parentFile?.mkdirs()

        try {
            // One active download at a time (brief §12): every worker waits on
            // this process-wide lock; the DB record stays QUEUED while it
            // waits. Cancellation while waiting keeps the .part state.
            queueMutex.withLock {
                try {
                    setForeground(foregroundInfo(record.copy(status = DownloadStatus.RUNNING)))
                } catch (e: SecurityException) {
                    // Android 12+ rejects foreground promotion in some states
                    // (background-start restrictions, missing service-type
                    // declaration). Continue the download without the progress
                    // notification rather than crashing the process.
                    android.util.Log.w(TAG, "setForeground rejected; continuing without foreground service", e)
                }
                registry.update(recordId) { it.copy(status = DownloadStatus.RUNNING, errorMessage = null) }

            val resumeFrom = if (partFile.exists()) partFile.length() else 0L
            val client = HfApiClient(tokenProvider = { container.tokenStore.getToken() })
            val conn = client.openDownloadConnection(record.url, resumeFrom)
            try {
                val code = conn.responseCode
                when (code) {
                    200, 206 -> Unit
                    401 -> throw HfException.Unauthorized()
                    403 -> throw HfException.Forbidden()
                    404 -> throw HfException.NotFound(record.modelId)
                    429 -> throw HfException.RateLimited(conn.getHeaderField("Retry-After")?.toLongOrNull())
                    416 -> {
                        // Range not satisfiable: .part is already complete (or stale).
                        if (record.totalBytes > 0 && partFile.length() == record.totalBytes) {
                            finishDownload(record, partFile, finalFile)
                            return Result.success()
                        }
                        partFile.delete()
                        throw IOException("Server rejected resume offset; restarting download")
                    }
                    else -> throw HfException.Http(code, null)
                }

                val append = code == 206 && resumeFrom > 0
                val downloaded = if (append) resumeFrom else 0L
                val contentLength = conn.contentLengthLong
                var total = record.totalBytes
                if (total <= 0 && contentLength > 0) {
                    total = downloaded + contentLength
                }

                conn.inputStream.use { input ->
                    FileOutputStream(partFile, append).use { output ->
                        val buffer = ByteArray(128 * 1024)
                        var done = downloaded
                        var lastUpdateMillis = 0L
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val read = input.read(buffer)
                            if (read < 0) break
                            output.write(buffer, 0, read)
                            done += read
                            val now = System.currentTimeMillis()
                            if (now - lastUpdateMillis >= PROGRESS_UPDATE_INTERVAL_MS) {
                                lastUpdateMillis = now
                                val snapshotTotal = total
                                registry.update(recordId) { it.copy(downloadedBytes = done, totalBytes = snapshotTotal) }
                                setProgress(workDataOf(KEY_DOWNLOADED to done, KEY_TOTAL to total))
                            }
                        }
                        output.flush()
                    }
                }
            } finally {
                conn.disconnect()
            }

                finishDownload(record, partFile, finalFile)
                return Result.success()
            }
        } catch (e: CancellationException) {
            // User paused (or the work was cancelled): keep the .part file for resume.
            registry.update(recordId) {
                if (it.status == DownloadStatus.COMPLETED) it
                else it.copy(status = DownloadStatus.PAUSED, downloadedBytes = partFile.length())
            }
            throw e
        } catch (e: HfException) {
            registry.update(recordId) {
                it.copy(status = DownloadStatus.FAILED, errorMessage = e.message, downloadedBytes = partFile.length())
            }
            // Auth/rate-limit/not-found will not fix themselves on immediate retry loops beyond backoff;
            // still return retry() so transient failures benefit from WorkManager backoff,
            // except deterministic auth/not-found failures.
            return when (e) {
                is HfException.Unauthorized, is HfException.Forbidden, is HfException.NotFound -> Result.failure()
                else -> if (runAttemptCount < MAX_RETRIES) Result.retry() else Result.failure()
            }
        } catch (e: IOException) {
            registry.update(recordId) {
                it.copy(
                    status = DownloadStatus.FAILED,
                    // Preserve a specific validation message set by finishDownload().
                    errorMessage = it.errorMessage ?: "Network error: ${e.message}",
                    downloadedBytes = partFile.length(),
                )
            }
            return if (runAttemptCount < MAX_RETRIES) Result.retry() else Result.failure()
        } catch (e: Exception) {
            registry.update(recordId) {
                it.copy(
                    status = DownloadStatus.FAILED,
                    errorMessage = it.errorMessage ?: "Download failed: ${e.message ?: e.javaClass.simpleName}",
                    downloadedBytes = partFile.length(),
                )
            }
            return Result.failure()
        }
    }

    private suspend fun finishDownload(record: DownloadRecord, partFile: File, finalFile: File) {
        val size = partFile.length()
        if (record.totalBytes > 0 && size != record.totalBytes) {
            registry.update(record.id) {
                it.copy(
                    status = DownloadStatus.FAILED,
                    errorMessage = "Downloaded size ($size bytes) does not match the expected " +
                        "${record.totalBytes} bytes — the file may be corrupt. Delete it and try again.",
                    downloadedBytes = size,
                )
            }
            throw IOException("size mismatch")
        }
        // Sanity check: first four bytes must be the GGUF magic (catches error pages).
        val magicOk = partFile.inputStream().use { input ->
            val magic = ByteArray(4)
            val read = input.read(magic)
            read == 4 && magic.contentEquals(byteArrayOf(0x47, 0x47, 0x55, 0x46)) // "GGUF"
        }
        if (!magicOk) {
            registry.update(record.id) {
                it.copy(
                    status = DownloadStatus.FAILED,
                    errorMessage = "Downloaded file is not a valid GGUF model (bad magic). " +
                        "The server may have returned an error page — delete and retry.",
                    downloadedBytes = size,
                )
            }
            throw IOException("bad GGUF magic")
        }
        // LFS SHA-256 (when the Hub publishes one) must match, else this was
        // a corrupted/interrupted transfer — never mark it COMPLETED.
        record.expectedSha256?.takeIf { it.isNotBlank() }?.let { expected ->
            val actual = DownloadVerification.sha256Hex(partFile)
            if (!actual.equals(expected, ignoreCase = true)) {
                registry.update(record.id) {
                    it.copy(
                        status = DownloadStatus.FAILED,
                        errorMessage = "Checksum mismatch: the download is corrupted (SHA-256 did not match). " +
                            "Retry the download; the partial file was removed.",
                    )
                }
                partFile.delete()
                return
            }
        }
        if (finalFile.exists()) finalFile.delete()
        check(partFile.renameTo(finalFile)) { "could not move completed download into place" }
        registry.update(record.id) {
            it.copy(status = DownloadStatus.COMPLETED, downloadedBytes = size, totalBytes = size, errorMessage = null)
        }
    }

    private fun foregroundInfo(record: DownloadRecord?): ForegroundInfo {
        val context = applicationContext
        ensureChannel(context)
        val fraction = record?.progressFraction ?: 0f
        val indeterminate = (record?.totalBytes ?: 0L) <= 0L
        val percent = if (indeterminate) 0 else (fraction * 100).toInt()
        val notification: Notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("Downloading model")
            .setContentText(
                when {
                    record == null -> "Preparing download…"
                    indeterminate -> "${record.filename} · ${formatBytes(record.downloadedBytes)} downloaded"
                    else -> "${record.filename} · $percent% (${formatBytes(record.downloadedBytes)} / ${formatBytes(record.totalBytes)})"
                }
            )
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setProgress(100, percent, indeterminate)
            .apply {
                if (record != null) {
                    addAction(
                        android.R.drawable.ic_media_pause,
                        "Pause",
                        DownloadNotificationReceiver.pausePendingIntent(context, record.id),
                    )
                    addAction(
                        android.R.drawable.ic_menu_close_clear_cancel,
                        "Cancel",
                        DownloadNotificationReceiver.cancelPendingIntent(context, record.id),
                    )
                }
            }
            .build()
        val notificationId = (record?.id ?: "download").hashCode()
        return if (Build.VERSION.SDK_INT >= 29) {
            ForegroundInfo(notificationId, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(notificationId, notification)
        }
    }

    private fun formatBytes(bytes: Long): String {
        if (bytes < 1024) return "$bytes B"
        val units = arrayOf("KiB", "MiB", "GiB")
        var value = bytes.toDouble()
        var unit = "B"
        for (u in units) {
            value /= 1024.0
            unit = u
            if (value < 1024.0) break
        }
        return String.format("%.1f %s", value, unit)
    }

    companion object {
        /** Serialises downloads: one active at a time (brief §12). */
        private val queueMutex = Mutex()

        const val KEY_RECORD_ID = "record_id"
        const val KEY_DOWNLOADED = "downloaded"
        const val KEY_TOTAL = "total"
        const val CHANNEL_ID = "model_downloads"
        const val TAG = "ModelHubDownload"
        private const val PROGRESS_UPDATE_INTERVAL_MS = 500L // brief §12: at most twice a second
        private const val MAX_RETRIES = 3

        fun uniqueWorkName(recordId: String): String = "download-$recordId"

        fun ensureChannel(context: Context) {
            val manager = context.getSystemService(NotificationManager::class.java) ?: return
            if (manager.getNotificationChannel(CHANNEL_ID) == null) {
                val channel = NotificationChannel(
                    CHANNEL_ID,
                    "Model downloads",
                    NotificationManager.IMPORTANCE_LOW,
                ).apply {
                    description = "Progress of model file downloads"
                    setShowBadge(false)
                }
                manager.createNotificationChannel(channel)
            }
        }
    }
}
