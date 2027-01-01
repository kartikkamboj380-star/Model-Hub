package com.modelhub.app

import android.app.Application
import com.modelhub.app.data.download.DownloadWorker
import com.modelhub.app.di.AppContainer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class ModelHubApp : Application() {

    lateinit var container: AppContainer
        private set

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        DownloadWorker.ensureChannel(this)
        appScope.launch {
            container.downloadRepository.reconcile()
        }
    }
}
