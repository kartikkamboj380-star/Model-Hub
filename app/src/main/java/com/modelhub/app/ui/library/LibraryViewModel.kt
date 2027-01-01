package com.modelhub.app.ui.library

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.modelhub.app.core.compat.CompatLevel
import com.modelhub.app.core.compat.CompatibilityEngine
import com.modelhub.app.core.compat.CompatibilityResult
import com.modelhub.app.core.compat.DeviceProfile
import com.modelhub.app.core.compat.ModelSizeInfo
import com.modelhub.app.data.download.DownloadRecord
import com.modelhub.app.data.download.DownloadRepository
import com.modelhub.app.data.models.InstalledModelScanner
import com.modelhub.app.data.models.ScannedModel
import com.modelhub.app.di.AppContainer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

data class LibraryModelUi(
    val scanned: ScannedModel,
    val record: DownloadRecord?,
    val displayName: String,
    val subtitle: String,
    val compat: CompatibilityResult?,
)

data class LibraryUiState(
    val models: List<LibraryModelUi> = emptyList(),
    val isLoading: Boolean = false,
    val totalBytes: Long = 0L,
    val device: DeviceProfile? = null,
    val error: String? = null,
)

class LibraryViewModel(private val container: AppContainer) : ViewModel() {

    private val _state = MutableStateFlow(LibraryUiState())
    val state: StateFlow<LibraryUiState> = _state.asStateFlow()

    init {
        viewModelScope.launch {
            container.downloadRepository.records.collect { refresh() }
        }
        refresh()
    }

    fun refresh() {
        viewModelScope.launch {
            _state.value = _state.value.copy(isLoading = true, error = null)
            try {
                val (models, device, total) = withContext(Dispatchers.IO) {
                    val deviceProfile = container.deviceProfile()
                    val scanned = InstalledModelScanner.scan(container.modelsDir)
                    val recordsByPath = container.downloadRegistry.records.value
                        .associateBy { it.localRelativePath }
                    val uis = scanned.map { model ->
                        val header = model.header
                        val sizeInfo = ModelSizeInfo(
                            fileSizeBytes = model.sizeBytes,
                            paramCount = header?.paramCount,
                            blockCount = header?.blockCount,
                            headCountKv = header?.headCountKv,
                            keyLength = header?.keyLength,
                            valueLength = header?.valueLength,
                            contextLength = header?.contextLength,
                        )
                        val compat = CompatibilityEngine.evaluate(deviceProfile, sizeInfo)
                        LibraryModelUi(
                            scanned = model,
                            record = recordsByPath[model.relativePath],
                            displayName = header?.name ?: model.file.nameWithoutExtension,
                            subtitle = buildSubtitle(model, header, compat.level),
                            compat = compat,
                        )
                    }
                    Triple(uis, deviceProfile, InstalledModelScanner.totalSizeBytes(scanned))
                }
                _state.value = LibraryUiState(
                    models = models,
                    isLoading = false,
                    totalBytes = total,
                    device = device,
                    error = null,
                )
            } catch (e: Exception) {
                _state.value = _state.value.copy(
                    isLoading = false,
                    error = e.message ?: "Could not read the model library",
                )
            }
        }
    }

    fun delete(model: LibraryModelUi) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                val record = model.record
                    ?: container.downloadRegistry.findForPath(model.scanned.relativePath)
                if (record != null) {
                    container.downloadRepository.delete(record.id)
                } else {
                    model.scanned.file.delete()
                }
            }
            refresh()
        }
    }

    private fun buildSubtitle(
        model: ScannedModel,
        header: com.modelhub.app.core.gguf.GgufHeaderInfo?,
        level: CompatLevel,
    ): String {
        val parts = ArrayList<String>()
        header?.architecture?.let { parts.add(it) }
        if (header != null && header.paramCount > 0) {
            parts.add("${CompatibilityEngine.formatCount(header.paramCount)} params")
        }
        val record = container.downloadRegistry.findForPath(model.relativePath)
        val quant = record?.filename?.let { com.modelhub.app.data.hf.QuantLabels.fromFilename(it) }
        parts.add(quant ?: "GGUF")
        parts.add(CompatibilityEngine.formatBytes(model.sizeBytes))
        parts.add(level.label)
        return parts.joinToString(" · ")
    }

    companion object {
        fun factory(container: AppContainer): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                require(modelClass.isAssignableFrom(LibraryViewModel::class.java))
                return LibraryViewModel(container) as T
            }
        }
    }
}

