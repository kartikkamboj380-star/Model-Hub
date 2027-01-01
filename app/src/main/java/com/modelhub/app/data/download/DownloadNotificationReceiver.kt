package com.modelhub.app.data.download

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.work.WorkManager
import com.modelhub.app.data.device.DeviceInfoProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.io.File

/**
 * Notification actions for downloads (brief §12): Pause and Cancel from the
 * progress notification. Works outside the app process UI — the registry is
 * the source of truth; the worker's cancellation handler preserves the state.
 */
class DownloadNotificationReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                handle(context, intent)
            } finally {
                pending.finish()
            }
        }
    }

    private suspend fun handle(context: Context, intent: Intent) {
        val recordId = intent.getStringExtra(EXTRA_RECORD_ID) ?: return
        val registry = DownloadRegistry(context)
        val modelsDir = DeviceInfoProvider.modelsDir(context)
        when (intent.action) {
            ACTION_PAUSE -> {
                val record = registry.findById(recordId) ?: return
                val part = File(modelsDir, record.localRelativePath + ".part")
                registry.update(recordId) {
                    it.copy(
                        status = DownloadStatus.PAUSED,
                        downloadedBytes = if (part.exists()) part.length() else it.downloadedBytes,
                    )
                }
                WorkManager.getInstance(context).cancelUniqueWork(DownloadWorker.uniqueWorkName(recordId))
            }
            ACTION_CANCEL -> {
                WorkManager.getInstance(context).cancelUniqueWork(DownloadWorker.uniqueWorkName(recordId))
                val record = registry.findById(recordId)
                registry.remove(recordId)
                record?.let { rec ->
                    File(modelsDir, rec.localRelativePath).delete()
                    File(modelsDir, rec.localRelativePath + ".part").delete()
                }
            }
        }
    }

    companion object {
        const val ACTION_PAUSE = "com.modelhub.app.DOWNLOAD_PAUSE"
        const val ACTION_CANCEL = "com.modelhub.app.DOWNLOAD_CANCEL"
        const val EXTRA_RECORD_ID = "record_id"

        private fun intent(context: Context, action: String, recordId: String): PendingIntent {
            val i = Intent(context, DownloadNotificationReceiver::class.java).setAction(action)
                .putExtra(EXTRA_RECORD_ID, recordId)
            return PendingIntent.getBroadcast(
                context,
                (action + recordId).hashCode(),
                i,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        }

        fun pausePendingIntent(context: Context, recordId: String): PendingIntent =
            intent(context, ACTION_PAUSE, recordId)

        fun cancelPendingIntent(context: Context, recordId: String): PendingIntent =
            intent(context, ACTION_CANCEL, recordId)
    }
}
