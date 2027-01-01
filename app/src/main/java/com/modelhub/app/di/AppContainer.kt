package com.modelhub.app.di

import android.content.Context
import com.modelhub.app.core.compat.DeviceProfile
import com.modelhub.app.data.device.DeviceInfoProvider
import com.modelhub.app.data.download.DownloadRegistry
import com.modelhub.app.data.download.DownloadRepository
import com.modelhub.app.data.hf.HfApiClient
import com.modelhub.app.data.hf.HfRepository
import com.modelhub.app.data.storage.AppSettings
import com.modelhub.app.data.storage.LoadGuard
import com.modelhub.app.data.chat.ConversationStore
import com.modelhub.app.data.speed.SpeedTestStore
import com.modelhub.app.data.cloud.CloudChatClient
import com.modelhub.app.data.cloud.CloudEndpointStore
import com.modelhub.app.data.storage.UserTokenStore
import kotlinx.coroutines.flow.first
import java.io.File

/** Manual dependency container (no DI framework needed at this size). */
class AppContainer(context: Context) {

    private val appContext = context.applicationContext

    val modelsDir: File = DeviceInfoProvider.modelsDir(appContext)

    val tokenStore = UserTokenStore(appContext)
    val settings = AppSettings(appContext)

    /** Crash-loop guard: tracks model loads that may have killed the process. */
    val loadGuard = LoadGuard(appContext)

    /** Chat persistence: chats survive closing the app (brief §13/§14). */
    val conversations = ConversationStore(appContext)

    /** Measured speed-test results, latest per model (brief §7.15). */
    val speedTests = SpeedTestStore(appContext)

    /** Optional user-configured OpenAI-compatible server (the cloud route). */
    val cloudStore = CloudEndpointStore(appContext)
    val cloudClient = CloudChatClient(cloudStore)

    private val hfClient = HfApiClient(tokenProvider = { tokenStore.getToken() })
    val hfRepository = HfRepository(hfClient)

    val downloadRegistry = DownloadRegistry(appContext)
    val downloadRepository = DownloadRepository(
        appContext,
        downloadRegistry,
        modelsDir,
        _urlBuilder = { modelId, filename, revision -> hfClient.resolveUrl(modelId, filename, revision) },
        wifiOnlyProvider = {
            kotlinx.coroutines.runBlocking { settings.settings.first().wifiOnlyDownloads }
        },
    )

    /** Refreshed on demand (free storage changes as downloads progress). */
    fun deviceProfile(): DeviceProfile = DeviceInfoProvider.profile(appContext)
}
