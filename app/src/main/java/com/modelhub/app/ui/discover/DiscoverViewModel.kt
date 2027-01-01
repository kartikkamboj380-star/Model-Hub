package com.modelhub.app.ui.discover

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.modelhub.app.core.compat.CompatLevel
import com.modelhub.app.core.compat.CompatibilityEngine
import com.modelhub.app.core.compat.DeviceProfile
import com.modelhub.app.core.formats.ModelSupport
import com.modelhub.app.data.hf.HfModelSummary
import com.modelhub.app.data.hf.HfRepository
import com.modelhub.app.di.AppContainer
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** Browse categories, mapped to real Hub pipeline tags. */
enum class TaskCategory(val label: String, val pipelineTag: String?, val ggufOnly: Boolean) {
    CHAT_READY("Chat (on-device)", "text-generation", true),
    TEXT_GENERATION("Text models", "text-generation", false),
    EMBEDDINGS("Embeddings", "feature-extraction", false),
    VISION("Vision-language", "image-text-to-text", false),
    ALL("All", null, false),
}

/** One "for your phone" recommendation with a real fit reason. */
data class RecommendationItem(
    val summary: HfModelSummary,
    val fitLevel: CompatLevel? = null,
    val fitMessage: String? = null,
    val totalBytes: Long? = null,
)

/** Filters sheet choices (brief section 7.3). Fit applies where size is known. */
enum class FitFilter(val label: String) {
    ANY("Any model"),
    RUNS_WELL("Runs well only"),
    INCLUDES_TIGHT("Well or tight"),
}

data class DiscoverUiState(
    val query: String = "",
    val mode: HfRepository.SearchMode = HfRepository.SearchMode.All,
    val task: TaskCategory = TaskCategory.CHAT_READY,
    val sort: HfRepository.Sort = HfRepository.Sort.DOWNLOADS,
    val models: List<HfModelSummary> = emptyList(),
    val isLoading: Boolean = false,
    val isLoadingMore: Boolean = false,
    val error: String? = null,
    val endReached: Boolean = false,
    val hasSearched: Boolean = false,
    val recommendations: List<RecommendationItem> = emptyList(),
    val recommendationsLoading: Boolean = true,
    val device: DeviceProfile? = null,
    val fitFilter: FitFilter = FitFilter.ANY,
    val maxSizeBytes: Long? = null,
)

class DiscoverViewModel(
    private val repository: HfRepository,
    private val container: AppContainer?,
) : ViewModel() {

    private var recommendationsRaw: List<RecommendationItem> = emptyList()

    private val _state = MutableStateFlow(DiscoverUiState())
    val state: StateFlow<DiscoverUiState> = _state.asStateFlow()

    private var nextCursor: String? = null
    private var searchJob: Job? = null

    init {
        if (container != null) {
            _state.value = _state.value.copy(device = container.deviceProfile())
        }
        refresh()
        loadRecommendations()
    }

    fun onTaskChange(task: TaskCategory) {
        _state.value = _state.value.copy(task = task)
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

    fun onFitFilterChange(filter: FitFilter) {
        _state.value = _state.value.copy(
            fitFilter = filter,
            recommendations = applyRecommendationFilters(recommendationsRaw),
        )
    }

    fun onMaxSizeChange(maxBytes: Long?) {
        _state.value = _state.value.copy(
            maxSizeBytes = maxBytes,
            recommendations = applyRecommendationFilters(recommendationsRaw),
        )
    }

    /** Fit/size filters apply to the "for this phone" list (sizes known here). */
    private fun applyRecommendationFilters(items: List<RecommendationItem>): List<RecommendationItem> {
        val fit = _state.value.fitFilter
        val maxBytes = _state.value.maxSizeBytes
        return items.filter { item ->
            val fitOk = when (fit) {
                FitFilter.ANY -> true
                FitFilter.RUNS_WELL -> item.fitLevel == com.modelhub.app.core.compat.CompatLevel.RECOMMENDED
                FitFilter.INCLUDES_TIGHT -> item.fitLevel == com.modelhub.app.core.compat.CompatLevel.RECOMMENDED ||
                    item.fitLevel == com.modelhub.app.core.compat.CompatLevel.TIGHT
            }
            val sizeOk = maxBytes == null || item.totalBytes == null || item.totalBytes <= maxBytes
            fitOk && sizeOk
        }
    }

    fun onSortChange(sort: HfRepository.Sort) {
        _state.value = _state.value.copy(sort = sort)
        refresh()
    }

    fun refresh() {
        searchJob?.cancel()
        val snapshot = _state.value
        val mode = when {
            snapshot.task.ggufOnly -> HfRepository.SearchMode.Gguf
            else -> snapshot.mode
        }
        searchJob = viewModelScope.launch {
            _state.value = snapshot.copy(isLoading = true, error = null, hasSearched = true, mode = mode)
            try {
                val first = repository.search(
                    snapshot.query, snapshot.task.pipelineTag, mode, snapshot.sort, limit = PAGE_SIZE,
                )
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
                        snapshot.query, snapshot.task.pipelineTag, mode, snapshot.sort,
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
                    current.query, current.task.pipelineTag, current.mode, current.sort,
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

    /**
     * "For your phone": real Hub GGUF models (most downloaded), each checked
     * against THIS device via a detail fetch (file sizes -> RAM estimate).
     * Sequential to stay polite to the API; failures simply drop the item.
     */
    private fun loadRecommendations() {
        val container = container ?: return
        viewModelScope.launch {
            _state.value = _state.value.copy(recommendationsLoading = true)
            try {
                val page = repository.search(
                    query = "", pipelineTag = "text-generation",
                    mode = HfRepository.SearchMode.Gguf, sort = HfRepository.Sort.DOWNLOADS,
                    limit = RECOMMENDATION_CANDIDATES * 3,
                )
                val device = container.deviceProfile()
                val items = ArrayList<RecommendationItem>()
                for (summary in page.models) {
                    if (items.size >= RECOMMENDATION_CANDIDATES) break
                    try {
                        val detail = repository.detail(summary.id)
                        val plan = ModelSupport.analyze(detail)
                        if (plan.support != com.modelhub.app.core.formats.SupportLevel.SUPPORTED_LOCALLY) continue
                        val bytes = plan.requiredBytes
                        if (bytes <= 0) continue
                        val compat = CompatibilityEngine.evaluate(device, CompatibilityEngine.sizeInfoFromFileSize(bytes, plan.quantLabel))
                        val level = when {
                            compat.level == com.modelhub.app.core.compat.CompatLevel.RECOMMENDED ||
                                compat.level == com.modelhub.app.core.compat.CompatLevel.TIGHT -> compat.level
                            else -> null // skip models that won't fit; keep recommendations useful
                        }
                        if (level == null) continue
                        items.add(
                            RecommendationItem(
                                summary = summary,
                                fitLevel = level,
                                fitMessage = compat.reasons.firstOrNull() ?: compat.message,
                                totalBytes = bytes,
                            )
                        )
                    } catch (e: Exception) {
                        // A single candidate failing must not break the section.
                    }
                }
                recommendationsRaw = items
                _state.value = _state.value.copy(
                    recommendations = applyRecommendationFilters(items),
                    recommendationsLoading = false,
                )
            } catch (e: Exception) {
                _state.value = _state.value.copy(recommendationsLoading = false)
            }
        }
    }

    companion object {
        private const val PAGE_SIZE = 24
        private const val RECOMMENDATION_CANDIDATES = 6
        private const val SEARCH_DEBOUNCE_MS = 450L
        private const val MIN_GGUF_VISIBLE = 8
        private const val MAX_GGUF_PAGES = 4

        fun factory(container: AppContainer): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                require(modelClass.isAssignableFrom(DiscoverViewModel::class.java))
                return DiscoverViewModel(container.hfRepository, container) as T
            }
        }
    }
}
