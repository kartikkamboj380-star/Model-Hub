package com.modelhub.app.ui.detail

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.modelhub.app.core.compat.CompatibilityEngine
import com.modelhub.app.core.compat.CompatibilityResult
import com.modelhub.app.core.compat.DeviceProfile
import com.modelhub.app.core.formats.ModelPlan
import com.modelhub.app.core.formats.ModelSupport
import com.modelhub.app.data.cloud.CloudEndpointStore
import com.modelhub.app.data.download.DownloadException
import com.modelhub.app.data.download.DownloadRepository
import com.modelhub.app.data.download.DownloadStatus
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
    /** The download/support plan built from the real repo file list. */
    val plan: ModelPlan? = null,
    /** Device-fit estimate for the planned GGUF weights (null for other formats). */
    val compat: CompatibilityResult? = null,
    /** The user's optional OpenAI-compatible endpoint, when configured. */
    val endpoint: CloudEndpointStore.Endpoint? = null,
    val device: DeviceProfile? = null,
    val isLoading: Boolean = true,
    val error: String? = null,
    val actionError: String? = null,
)

class ModelDetailViewModel(
    private val hfRepository: HfRepository,
    private val downloadRepository: DownloadRepository,
    private val modelId: String,
    private val cloudStore: CloudEndpointStore?,
    private val deviceProfileProvider: (() -> DeviceProfile)?,
) : ViewModel() {

    private val _state = MutableStateFlow(ModelDetailUiState(modelId = modelId))
    val state: StateFlow<ModelDetailUiState> = _state.asStateFlow()

    /** Live download records (observed by the screen for progress). */
    val records = downloadRepository.records

    init {
        load()
    }

    fun load() {
        viewModelScope.launch {
            _state.value = _state.value.copy(isLoading = true, error = null)
            try {
                val detail = hfRepository.detail(modelId)
                val plan = ModelSupport.analyze(detail)
                val device = deviceProfileProvider?.invoke()
                val compat = if (plan.primaryFilename != null && device != null) {
                    CompatibilityEngine.evaluate(device, CompatibilityEngine.sizeInfoFromFileSize(plan.requiredBytes, plan.quantLabel))
                } else {
                    null
                }
                _state.value = _state.value.copy(
                    detail = detail,
                    plan = plan,
                    compat = compat,
                    endpoint = cloudStore?.get(),
                    device = device,
                    isLoading = false,
                )
            } catch (e: Exception) {
                _state.value = _state.value.copy(
                    isLoading = false,
                    error = e.message ?: "Could not load model details",
                )
            }
        }
    }

    /** Starts (or resumes) the whole planned download for this model. */
    fun downloadPlan() {
        val plan = _state.value.plan ?: return
        viewModelScope.launch {
            _state.value = _state.value.copy(actionError = null)
            try {
                downloadRepository.enqueuePlan(plan)
            } catch (e: DownloadException) {
                _state.value = _state.value.copy(actionError = e.message)
            } catch (e: Exception) {
                _state.value = _state.value.copy(actionError = e.message ?: "Could not start download")
            }
        }
    }

    /** Downloads one specific file (variant picker / companion files). */
    fun download(file: HfFileInfo) {
        viewModelScope.launch {
            _state.value = _state.value.copy(actionError = null)
            try {
                downloadRepository.enqueue(
                    modelId = modelId,
                    filename = file.filename,
                    url = hfRepository.downloadUrl(modelId, file.filename),
                    expectedSizeBytes = file.sizeBytes,
                    revision = _state.value.plan?.revision,
                )
            } catch (e: DownloadException) {
                _state.value = _state.value.copy(actionError = e.message)
            } catch (e: Exception) {
                _state.value = _state.value.copy(actionError = e.message ?: "Could not start download")
            }
        }
    }

    fun pauseModelDownload() {
        val groupId = groupGroupId() ?: return
        viewModelScope.launch { downloadRepository.pauseGroup(groupId) }
    }

    fun resumeModelDownload() {
        val groupId = groupGroupId() ?: return
        viewModelScope.launch { downloadRepository.resumeGroup(groupId) }
    }

    fun deleteModelDownload() {
        val groupId = groupGroupId() ?: return
        viewModelScope.launch { downloadRepository.deleteGroup(groupId) }
    }

    private fun groupGroupId(): String? =
        records.value.firstOrNull { it.modelId == modelId && it.groupId != null }?.groupId

    /** Aggregate progress over all group records of this model. */
    fun modelGroupProgress(): com.modelhub.app.data.download.GroupProgress.GroupState? {
        val group = records.value.filter { it.modelId == modelId && it.groupId != null }
        return com.modelhub.app.data.download.GroupProgress.aggregate(group)
    }

    /** Relative path of the primary (single-file) GGUF, once fully downloaded. */
    fun chatPath(): String? {
        val plan = _state.value.plan ?: return null
        val primary = plan.primaryFilename ?: return null
        val relative = "${com.modelhub.app.data.download.DownloadPaths.sanitize(modelId)}/$primary"
        val record = records.value.firstOrNull { it.localRelativePath == relative }
        if (record?.status != DownloadStatus.COMPLETED) return null
        return relative
    }

    fun clearActionError() {
        _state.value = _state.value.copy(actionError = null)
    }

    companion object {
        fun factory(
            hfRepository: HfRepository,
            downloadRepository: DownloadRepository,
            cloudStore: CloudEndpointStore?,
            deviceProfileProvider: (() -> DeviceProfile)?,
            modelId: String,
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                require(modelClass.isAssignableFrom(ModelDetailViewModel::class.java))
                return ModelDetailViewModel(hfRepository, downloadRepository, modelId, cloudStore, deviceProfileProvider) as T
            }
        }
    }
}
