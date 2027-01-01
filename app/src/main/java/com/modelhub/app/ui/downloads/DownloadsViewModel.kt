package com.modelhub.app.ui.downloads

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.modelhub.app.data.download.DownloadRecord
import com.modelhub.app.data.download.DownloadRepository
import com.modelhub.app.data.download.DownloadStatus
import com.modelhub.app.data.download.GroupProgress
import kotlinx.coroutines.launch

class DownloadsViewModel(private val repository: DownloadRepository) : ViewModel() {

    val records = repository.records

    /** One card per model download: group records aggregate, standalone files stay their own card. */
    fun groups(all: List<DownloadRecord>): List<DownloadGroupUi> {
        val byGroup = all.groupBy { it.groupId ?: "standalone-${it.id}" }
        return byGroup.map { (_, groupRecords) ->
            val ordered = groupRecords.sortedBy { it.localRelativePath }
            val state = GroupProgress.aggregate(ordered) ?: return@map null
            val groupId = ordered.first().groupId
            val primary = ordered.firstOrNull { it.status != DownloadStatus.COMPLETED } ?: ordered.first()
            DownloadGroupUi(
                groupId = groupId,
                modelId = primary.modelId,
                displayName = primary.modelId.substringAfter('/'),
                state = state,
                records = ordered,
            )
        }.filterNotNull().sortedByDescending { it.records.maxOf { it.createdAtMillis } }
    }

    fun pauseGroup(groupId: String?) {
        viewModelScope.launch {
            if (groupId == null) return@launch
            repository.pauseGroup(groupId)
        }
    }

    fun resumeGroup(groupId: String?) {
        viewModelScope.launch {
            if (groupId == null) return@launch
            repository.resumeGroup(groupId)
        }
    }

    fun deleteGroup(groupId: String?) {
        viewModelScope.launch {
            if (groupId == null) return@launch
            repository.deleteGroup(groupId)
        }
    }
}

data class DownloadGroupUi(
    val groupId: String?,
    val modelId: String,
    val displayName: String,
    val state: GroupProgress.GroupState,
    val records: List<DownloadRecord>,
)

    companion object {
        fun factory(repository: DownloadRepository): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                require(modelClass.isAssignableFrom(DownloadsViewModel::class.java))
                return DownloadsViewModel(repository) as T
            }
        }
    }
}
