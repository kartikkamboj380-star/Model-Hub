package com.modelhub.app.ui.detail

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.modelhub.app.data.download.DownloadException
import com.modelhub.app.data.download.DownloadRepository
import com.modelhub.app.data.hf.HfFileInfo
import com.modelhub.app.data.hf.HfModelDetail
import com.modelhub.app.data.hf.HfRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class ModelDetailUiState(
    val modelId: String,
    val detail: HfModelDetail? = null,
    val isLoading: Boolean = true,
    val error: String? = null,
    val actionError: String? = null,
)

class ModelDetailViewModel(
    private val hfRepository: HfRepository,
    private val downloadRepository: DownloadRepository,
    private val modelId: String,
) : ViewModel() {

    private val _state = MutableStateFlow(ModelDetailUiState(modelId = modelId))
    val state: StateFlow<ModelDetailUiState> = _state.asStateFlow()

    /** Live download records (observed by the screen to show per-file progress). */
    val records = downloadRepository.records

    init {
        load()
    }

    fun load() {
        viewModelScope.launch {
            _state.value = _state.value.copy(isLoading = true, error = null)
            try {
                val detail = hfRepository.detail(modelId)
                _state.value = _state.value.copy(detail = detail, isLoading = false)
            } catch (e: Exception) {
                _state.value = _state.value.copy(
                    isLoading = false,
                    error = e.message ?: "Could not load model details",
                )
            }
        }
    }

    fun download(file: HfFileInfo) {
        viewModelScope.launch {
            _state.value = _state.value.copy(actionError = null)
            try {
                downloadRepository.enqueue(
                    modelId = modelId,
                    filename = file.filename,
                    url = hfRepository.downloadUrl(modelId, file.filename),
                    expectedSizeBytes = file.sizeBytes,
                )
            } catch (e: DownloadException) {
                _state.value = _state.value.copy(actionError = e.message)
            } catch (e: Exception) {
                _state.value = _state.value.copy(actionError = e.message ?: "Could not start download")
            }
        }
    }

    fun clearActionError() {
        _state.value = _state.value.copy(actionError = null)
    }

    companion object {
        fun factory(
            hfRepository: HfRepository,
            downloadRepository: DownloadRepository,
            modelId: String,
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                require(modelClass.isAssignableFrom(ModelDetailViewModel::class.java))
                return ModelDetailViewModel(hfRepository, downloadRepository, modelId) as T
            }
        }
    }
}
