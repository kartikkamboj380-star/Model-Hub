package com.modelhub.app.ui.downloads

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.modelhub.app.data.download.DownloadRepository
import kotlinx.coroutines.launch

class DownloadsViewModel(private val repository: DownloadRepository) : ViewModel() {

    val records = repository.records

    fun pause(recordId: String) {
        viewModelScope.launch { repository.pause(recordId) }
    }

    fun resume(recordId: String) {
        viewModelScope.launch { repository.resume(recordId) }
    }

    fun delete(recordId: String) {
        viewModelScope.launch { repository.delete(recordId) }
    }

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
