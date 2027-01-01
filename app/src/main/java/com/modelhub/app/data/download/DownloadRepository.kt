package com.modelhub.app.data.download

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.modelhub.app.data.device.DeviceInfoProvider
import com.modelhub.app.core.formats.ModelPlan
import kotlinx.coroutines.flow.StateFlow
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * Owns the download lifecycle: enqueue (with storage pre-check), pause,
 * resume, cancel/delete, and startup reconciliation with the files on disk.
 */
class DownloadRepository(
    private val context: Context,
    val registry: DownloadRegistry,
    val modelsDir: File,
    private val _urlBuilder: (modelId: String, filename: String, revision: String?) -> String =
        { _, _, _ -> "" },
    /** Read at enqueue time: Wi-Fi-only downloads default ON (brief §12). */
    private val wifiOnlyProvider: () -> Boolean = { false },
) {
    val records: StateFlow<List<DownloadRecord>> get() = registry.records

    private val workManager: WorkManager get() = WorkManager.getInstance(context)

    /**
     * Starts (or returns the existing) download for [modelId]/[filename].
     * Returns the record id. Throws [DownloadException] if storage is insufficient.
     */
    suspend fun enqueue(modelId: String, filename: String, url: String, expectedSizeBytes: Long?): String {
        return enqueue(modelId, filename, url, expectedSizeBytes, revision = null)
    }

    suspend fun enqueue(
        modelId: String,
        filename: String,
        url: String,
        expectedSizeBytes: Long?,
        revision: String? = null,
    ): String {
        registry.findForFile(modelId, filename)?.let { existing ->
            when (existing.status) {
                DownloadStatus.COMPLETED, DownloadStatus.QUEUED, DownloadStatus.RUNNING -> return existing.id
                DownloadStatus.PAUSED, DownloadStatus.FAILED -> {
                    // Resume on the same record (Range request continues the .part file).
                    resume(existing.id)
                    return existing.id
                }
            }
        }

        val expected = expectedSizeBytes ?: 0L
        if (expected > 0) {
            val needed = expected + STORAGE_HEADROOM_BYTES
            val profile = DeviceInfoProvider.profile(context)
            if (profile.freeStorageBytes < needed) {
                throw DownloadException(
                    "Not enough free storage: this file needs about ${_format(needed)} free " +
                        "(file plus working room), but only ${_format(profile.freeStorageBytes)} is available."
                )
            }
        }

        val id = UUID.randomUUID().toString().take(12)
        val relativePath = "${sanitize(modelId)}/$filename"
        val record = DownloadRecord(
            id = id,
            modelId = modelId,
            filename = filename,
            url = url,
            totalBytes = expected,
            downloadedBytes = 0L,
            status = DownloadStatus.QUEUED,
            createdAtMillis = System.currentTimeMillis(),
            localRelativePath = relativePath,
        )
        registry.upsert(record)
        schedule(record, ExistingWorkPolicy.REPLACE)
        return id
    }

    /**
     * Downloads a whole model plan (multi-file / sharded): one group id ties
     * the files together, every file keeps its own record, resume and
     * verification. The total plan size is storage-checked before anything
     * is written to disk. Returns the group id.
     */
    suspend fun enqueuePlan(plan: ModelPlan): String {
        val groupId = UUID.randomUUID().toString().take(12)
        val dir = DownloadPaths.sanitize(plan.modelId)

        val totalBytes = plan.plannedFiles.sumOf { it.sizeBytes ?: 0L }
        if (totalBytes > 0) {
            val needed = totalBytes + STORAGE_HEADROOM_BYTES
            val profile = DeviceInfoProvider.profile(context)
            if (profile.freeStorageBytes < needed) {
                throw DownloadException(
                    "Not enough free storage: this model needs about ${_format(needed)} free " +
                        "(files plus working room), but only ${_format(profile.freeStorageBytes)} is available."
                )
            }
        }

        // Reuse existing records for the same files (resume instead of duplicate work).
        val now = System.currentTimeMillis()
        plan.plannedFiles.forEachIndexed { index, pf ->
            val safeName = DownloadVerification.safeRelativeName(pf.filename)
                ?: throw DownloadException("Repository file has an unsafe name: ${pf.filename}")
            val relativePath = "$dir/$safeName"
            val url = _urlBuilder(plan.modelId, pf.filename, plan.revision)
            val existing = registry.records.value.firstOrNull { it.localRelativePath == relativePath }
            val record = DownloadRecord(
                id = existing?.id ?: UUID.randomUUID().toString().take(12),
                modelId = plan.modelId,
                filename = pf.filename,
                url = url,
                totalBytes = pf.sizeBytes ?: 0L,
                downloadedBytes = existing?.downloadedBytes ?: 0L,
                status = when {
                    existing?.status == DownloadStatus.COMPLETED -> DownloadStatus.COMPLETED
                    else -> DownloadStatus.QUEUED
                },
                createdAtMillis = existing?.createdAtMillis ?: (now + index),
                localRelativePath = relativePath,
                groupId = groupId,
                expectedSha256 = pf.sha256,
            )
            registry.upsert(record)
        }

        plan.plannedFiles.forEach { pf ->
            val safeName = DownloadVerification.safeRelativeName(pf.filename) ?: return@forEach
            val relativePath = "$dir/$safeName"
            val record = registry.records.value.firstOrNull { it.localRelativePath == relativePath } ?: return@forEach
            if (record.status != DownloadStatus.COMPLETED) {
                schedule(record, ExistingWorkPolicy.REPLACE)
            }
        }
        return groupId
    }

    fun groupRecords(groupId: String): List<DownloadRecord> =
        registry.records.value.filter { it.groupId == groupId }

    suspend fun pauseGroup(groupId: String) {
        groupRecords(groupId).forEach { if (it.status != DownloadStatus.COMPLETED) pause(it.id) }
    }

    suspend fun resumeGroup(groupId: String) {
        groupRecords(groupId).forEach { if (it.status != DownloadStatus.COMPLETED) resume(it.id) }
    }

    /** Cancels and deletes every file of the group (the whole model folder). */
    suspend fun deleteGroup(groupId: String) {
        val records = groupRecords(groupId)
        records.forEach { workManager.cancelUniqueWork(DownloadWorker.uniqueWorkName(it.id)) }
        records.forEach { registry.remove(it.id) }
        records.map { it.localRelativePath }.distinct().forEach { rel ->
            File(modelsDir, rel).delete()
            File(modelsDir, "$rel.part").delete()
        }
    }

    suspend fun pause(recordId: String) {
        val record = registry.findById(recordId) ?: return
        val part = File(modelsDir, record.localRelativePath + ".part")
        registry.update(recordId) {
            it.copy(status = DownloadStatus.PAUSED, downloadedBytes = if (part.exists()) part.length() else it.downloadedBytes)
        }
        workManager.cancelUniqueWork(DownloadWorker.uniqueWorkName(recordId))
    }

    suspend fun resume(recordId: String) {
        val record = registry.findById(recordId) ?: return
        if (record.status == DownloadStatus.COMPLETED) return
        registry.update(recordId) { it.copy(status = DownloadStatus.QUEUED, errorMessage = null) }
        val refreshed = registry.findById(recordId) ?: record
        schedule(refreshed, ExistingWorkPolicy.REPLACE)
    }

    /** Cancels and removes the record and its files (.part and final). */
    suspend fun delete(recordId: String) {
        val record = registry.findById(recordId) ?: return
        workManager.cancelUniqueWork(DownloadWorker.uniqueWorkName(recordId))
        registry.remove(recordId)
        File(modelsDir, record.localRelativePath).delete()
        File(modelsDir, record.localRelativePath + ".part").delete()
    }

    suspend fun deleteAll() {
        registry.records.value.map { it.id }.forEach { delete(it) }
    }

    /**
     * Reconciles registry state with disk at app start:
     *  - RUNNING/QUEUED records become PAUSED (work was interrupted by process death)
     *  - COMPLETED records whose file vanished become FAILED
     *  - downloadedBytes refreshed from .part sizes
     */
    suspend fun reconcile() {
        registry.load()
        for (record in registry.records.value.toList()) {
            val finalFile = File(modelsDir, record.localRelativePath)
            val partFile = File(modelsDir, record.localRelativePath + ".part")
            when (record.status) {
                DownloadStatus.COMPLETED -> {
                    if (!finalFile.exists()) {
                        registry.update(record.id) {
                            it.copy(status = DownloadStatus.FAILED, errorMessage = "The downloaded file is missing from storage.")
                        }
                    }
                }
                DownloadStatus.QUEUED, DownloadStatus.RUNNING -> {
                    registry.update(record.id) {
                        it.copy(
                            status = DownloadStatus.PAUSED,
                            downloadedBytes = if (partFile.exists()) partFile.length() else 0L,
                        )
                    }
                }
                DownloadStatus.PAUSED, DownloadStatus.FAILED -> {
                    if (partFile.exists()) {
                        registry.update(record.id) { it.copy(downloadedBytes = partFile.length()) }
                    }
                }
            }
        }
    }

    private fun schedule(record: DownloadRecord, policy: ExistingWorkPolicy) {
        val request = OneTimeWorkRequestBuilder<DownloadWorker>()
            .setInputData(workDataOf(DownloadWorker.KEY_RECORD_ID to record.id))
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(
                        // Brief §12: downloads wait for Wi-Fi by default; the
                        // user can allow mobile data in Settings.
                        if (runCatching { wifiOnlyProvider() }.getOrDefault(false)) {
                            NetworkType.UNMETERED
                        } else {
                            NetworkType.CONNECTED
                        }
                    )
                    .build()
            )
            // Expedited: the sanctioned path to run (and go foreground) promptly,
            // including shortly after the app is backgrounded on Android 12+.
            // Falls back to a normal request when the expedited quota is out.
            .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.SECONDS)
            .addTag("model-download")
            .build()
        workManager.enqueueUniqueWork(DownloadWorker.uniqueWorkName(record.id), policy, request)
    }

    private fun _format(bytes: Long): String {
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
        /** Brief §11: require file size + 500 MB free before starting. */
        val STORAGE_HEADROOM_BYTES: Long = 500L * 1024 * 1024

        fun sanitize(modelId: String): String = DownloadPaths.sanitize(modelId)
    }
}

class DownloadException(message: String) : Exception(message)
