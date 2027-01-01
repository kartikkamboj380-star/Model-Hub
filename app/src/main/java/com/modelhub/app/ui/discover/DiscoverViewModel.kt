package com.modelhub.app.ui.discover

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.modelhub.app.data.hf.HfModelSummary
import com.modelhub.app.data.hf.HfRepository
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class DiscoverUiState(
    val query: String = "",
    val mode: HfRepository.SearchMode = HfRepository.SearchMode.All,
    val sort: HfRepository.Sort = HfRepository.Sort.DOWNLOADS,
    val models: List<HfModelSummary> = emptyList(),
    val isLoading: Boolean = false,
    val isLoadingMore: Boolean = false,
    val error: String? = null,
    val endReached: Boolean = false,
    val hasSearched: Boolean = false,
)

class DiscoverViewModel(private val repository: HfRepository) : ViewModel() {

    private val _state = MutableStateFlow(DiscoverUiState())
    val state: StateFlow<DiscoverUiState> = _state.asStateFlow()

    private var nextCursor: String? = null
    private var searchJob: Job? = null

    init {
        refresh()
    }

    fun onQueryChange(query: String) {
        _state.value = _state.value.copy(query = query)
        searchJob?.cancel()
        searchJob = viewModelScope.launch {
            delay(SEARCH_DEBOUNCE_MS)
            refresh()
        }
    }

    fun onModeChange(mode: HfRepository.SearchMode) {
        _state.value = _state.value.copy(mode = mode)
        refresh()
    }

    fun onSortChange(sort: HfRepository.Sort) {
        _state.value = _state.value.copy(sort = sort)
        refresh()
    }

    fun refresh() {
        searchJob?.cancel()
        val snapshot = _state.value
        searchJob = viewModelScope.launch {
            _state.value = snapshot.copy(isLoading = true, error = null, hasSearched = true)
            try {
                val first = repository.search(snapshot.query, snapshot.mode, snapshot.sort, limit = PAGE_SIZE)
                var models = first.models
                var cursor = first.nextCursorUrl
                // In GGUF mode the client-side filter can leave a page nearly empty;
                // pull a few more pages so the grid isn't misleadingly short.
                var pages = 1
                while (
                    snapshot.mode == HfRepository.SearchMode.Gguf &&
                    models.size < MIN_GGUF_VISIBLE &&
                    cursor != null &&
                    pages < MAX_GGUF_PAGES
                ) {
                    val more = repository.search(
                        snapshot.query, snapshot.mode, snapshot.sort,
                        limit = PAGE_SIZE, cursorUrl = cursor,
                    )
                    models = models + more.models
                    cursor = more.nextCursorUrl
                    pages++
                }
                nextCursor = cursor
                _state.value = _state.value.copy(
                    models = models,
                    isLoading = false,
                    endReached = cursor == null,
                )
            } catch (e: Exception) {
                nextCursor = null
                _state.value = _state.value.copy(
                    isLoading = false,
                    error = e.message ?: "Search failed",
                    models = emptyList(),
                    endReached = true,
                )
            }
        }
    }

    fun loadMore() {
        val current = _state.value
        val cursor = nextCursor ?: return
        if (current.isLoading || current.isLoadingMore || current.endReached) return
        viewModelScope.launch {
            _state.value = current.copy(isLoadingMore = true)
            try {
                val page = repository.search(
                    current.query, current.mode, current.sort,
                    limit = PAGE_SIZE, cursorUrl = cursor,
                )
                nextCursor = page.nextCursorUrl
                _state.value = _state.value.copy(
                    models = _state.value.models + page.models,
                    isLoadingMore = false,
                    endReached = page.nextCursorUrl == null,
                )
            } catch (e: Exception) {
                _state.value = _state.value.copy(
                    isLoadingMore = false,
                    error = e.message ?: "Could not load more models",
                )
            }
        }
    }

    companion object {
        private const val PAGE_SIZE = 24
        private const val SEARCH_DEBOUNCE_MS = 450L
        private const val MIN_GGUF_VISIBLE = 8
        private const val MAX_GGUF_PAGES = 4

        fun factory(repository: HfRepository): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                require(modelClass.isAssignableFrom(DiscoverViewModel::class.java))
                return DiscoverViewModel(repository) as T
            }
        }
    }
}
