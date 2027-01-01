package com.modelhub.app.data.hf

/**
 * Thin repository over [HfApiClient] that also owns presentation-level
 * queries (e.g. "GGUF files of this model") and download URL building.
 */
class HfRepository(private val client: HfApiClient) {

    sealed interface SearchMode {
        /** Plain text-generation models (or everything when pipelineTag is null). */
        data object All : SearchMode

        /** Only models that advertise GGUF files (tag/library/id heuristic). */
        data object Gguf : SearchMode
    }

    suspend fun search(
        query: String,
        pipelineTag: String? = "text-generation",
        mode: SearchMode = SearchMode.All,
        sort: Sort = Sort.DOWNLOADS,
        limit: Int = 24,
        cursorUrl: String? = null,
    ): HfApiClient.SearchPage {
        // GGUF repos overwhelmingly publish pipeline_tag=text-generation; searching
        // text-generation and filtering client-side is more reliable than text search.
        val page = client.searchModels(
            query = query,
            pipelineTag = pipelineTag,
            sort = sort.apiValue,
            limit = limit,
            cursorUrl = cursorUrl,
        )
        return if (mode == SearchMode.Gguf) {
            page.copy(models = page.models.filter { it.likelyGguf })
        } else {
            page
        }
    }

    suspend fun detail(modelId: String): HfModelDetail = client.getModelDetail(modelId)

    fun downloadUrl(modelId: String, filename: String, revision: String? = null): String =
        client.resolveUrl(modelId, filename, revision)

    enum class Sort(val label: String, val apiValue: String) {
        DOWNLOADS("Most downloaded", "downloads"),
        LIKES("Most liked", "likes"),
        CREATED("Newest", "createdAt"),
        UPDATED("Recently updated", "lastModified"),
    }
}
