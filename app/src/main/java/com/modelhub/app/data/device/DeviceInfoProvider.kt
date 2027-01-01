package com.modelhub.app.data.device

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.StatFs
import com.modelhub.app.core.compat.DeviceProfile
import java.io.File

/** Collects [DeviceProfile] from Android APIs. */
object DeviceInfoProvider {

    fun profile(context: Context): DeviceProfile {
        val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val memInfo = ActivityManager.MemoryInfo()
        activityManager.getMemoryInfo(memInfo)
        val dir = modelsDir(context)
        val stat = StatFs(dir.path)
        return DeviceProfile(
            totalRamBytes = memInfo.totalMem,
            freeStorageBytes = stat.availableBytes,
            cpuCores = Runtime.getRuntime().availableProcessors(),
            abis = Build.SUPPORTED_ABIS?.toList() ?: emptyList(),
            androidVersion = Build.VERSION.SDK_INT,
            deviceName = listOf(Build.MANUFACTURER, Build.MODEL)
                .filter { !it.isNullOrBlank() }
                .joinToString(" ")
                .ifBlank { "Android device" },
        )
    }

    /** Internal app storage for downloaded models (no storage permission needed). */
    fun modelsDir(context: Context): File =
        File(context.filesDir, "models").apply { mkdirs() }
}
