package com.modelhub.app.ui.settings

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.modelhub.app.core.compat.DeviceProfile
import com.modelhub.app.data.cloud.CloudEndpointStore
import com.modelhub.app.data.storage.AnswerStyle
import com.modelhub.app.data.storage.AppSettingsData
import com.modelhub.app.data.storage.ContextChoice
import com.modelhub.app.data.storage.ThemeMode
import com.modelhub.app.di.AppContainer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class SettingsViewModel(private val container: AppContainer) : ViewModel() {

    val settings: StateFlow<AppSettingsData> = container.settings.settings
        .stateIn(viewModelScope, SharingStarted.Eagerly, AppSettingsData())

    var device by mutableStateOf<DeviceProfile?>(null)
        private set

    var modelsUsedBytes by mutableStateOf<Long?>(null)
        private set

    var tokenInput by mutableStateOf("")
    var hasToken by mutableStateOf(container.tokenStore.hasToken())
        private set

    // Optional cloud route: the user's own OpenAI-compatible server.
    var cloudUrlInput by mutableStateOf("")
    var cloudKeyInput by mutableStateOf("")
    var cloudModelInput by mutableStateOf("")
    var cloudEndpoint by mutableStateOf<CloudEndpointStore.Endpoint?>(null)
        private set

    var notice by mutableStateOf<String?>(null)

    var isDeletingAll by mutableStateOf(false)
        private set

    init {
        refreshDevice()
        refreshCloudEndpoint()
    }

    fun refreshCloudEndpoint() {
        cloudEndpoint = container.cloudStore.get()
    }

    fun saveCloudEndpoint() {
        val url = cloudUrlInput.trim()
        if (url.isEmpty()) {
            notice = "Enter a base URL (e.g. http://192.168.1.10:8080/v1) first."
            return
        }
        container.cloudStore.save(url, cloudKeyInput.trim().ifBlank { null }, cloudModelInput.trim().ifBlank { null })
        cloudUrlInput = ""
        cloudKeyInput = ""
        refreshCloudEndpoint()
        notice = "Server saved securely on this device. Your messages will be sent to it when you use cloud chat."
    }

    fun clearCloudEndpoint() {
        container.cloudStore.clear()
        cloudModelInput = ""
        refreshCloudEndpoint()
        notice = "Server configuration cleared."
    }


    fun refreshDevice() {
        device = container.deviceProfile()
        viewModelScope.launch(Dispatchers.IO) {
            val bytes = runCatching {
                container.modelsDir.walkTopDown().filter { it.isFile }.map { it.length() }.sum()
            }.getOrNull()
            modelsUsedBytes = bytes
        }
    }

    fun onTokenInputChange(value: String) {
        tokenInput = value
    }

    fun saveToken() {
        container.tokenStore.saveToken(tokenInput)
        hasToken = container.tokenStore.hasToken()
        tokenInput = ""
        notice = if (hasToken) "Token saved securely on this device." else "Token cleared."
    }

    fun clearToken() {
        container.tokenStore.clear()
        hasToken = container.tokenStore.hasToken()
        tokenInput = ""
        notice = "Token cleared."
    }

    fun clearNotice() {
        notice = null
    }

    fun setSystemPrompt(value: String) {
        viewModelScope.launch { container.settings.setSystemPrompt(value) }
    }

    fun setTemperature(value: Float) {
        viewModelScope.launch { container.settings.setTemperature(value) }
    }

    fun setTopP(value: Float) {
        viewModelScope.launch { container.settings.setTopP(value) }
    }

    fun setTopK(value: Int) {
        viewModelScope.launch { container.settings.setTopK(value) }
    }

    fun setMaxNewTokens(value: Int) {
        viewModelScope.launch { container.settings.setMaxNewTokens(value) }
    }

    fun setContextChoice(value: ContextChoice) {
        viewModelScope.launch { container.settings.setContextChoice(value) }
    }

    fun setThemeMode(value: ThemeMode) {
        viewModelScope.launch { container.settings.setThemeMode(value) }
    }

    fun setMatchWallpaper(value: Boolean) {
        viewModelScope.launch { container.settings.setMatchWallpaper(value) }
    }

    /** Applies an answer-style preset (temperature/top-p/top-k in one shot). */
    fun setAnswerStyle(value: AnswerStyle) {
        viewModelScope.launch { container.settings.setAnswerStyle(value) }
    }

    fun setWifiOnlyDownloads(value: Boolean) {
        viewModelScope.launch { container.settings.setWifiOnlyDownloads(value) }
    }

    fun deleteAllModels() {
        if (isDeletingAll) return
        isDeletingAll = true
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    container.downloadRepository.deleteAll()
                    // Also remove orphaned files (e.g. manually copied models).
                    container.modelsDir.walkTopDown()
                        .filter { it.isFile }
                        .forEach { it.delete() }
                }
                notice = "All downloaded models were deleted."
            } catch (e: Exception) {
                notice = "Could not delete all models: ${e.message}"
            } finally {
                isDeletingAll = false
                refreshDevice()
            }
        }
    }

    companion object {
        fun factory(container: AppContainer): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                require(modelClass.isAssignableFrom(SettingsViewModel::class.java))
                return SettingsViewModel(container) as T
            }
        }
    }
}
