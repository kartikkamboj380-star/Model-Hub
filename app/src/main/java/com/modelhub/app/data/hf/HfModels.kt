package com.modelhub.app.data.hf

import org.json.JSONArray
import org.json.JSONObject

/** Errors surfaced by the Hugging Face API client, mapped for UI display. */
sealed class HfException(message: String, val httpCode: Int? = null) : Exception(message) {
    class Unauthorized(message: String = "This model requires Hugging Face access (401). If you have access on huggingface.co, add your token in Settings \u2192 Hugging Face token.") :
        HfException(message, 401)

    class Forbidden(message: String = "This model requires Hugging Face access (403). The repository may be gated, or your token does not have access \u2014 check Settings \u2192 Hugging Face token.") :
        HfException(message, 403)

    class NotFound(modelId: String) : HfException("Model '$modelId' was not found on Hugging Face (404).", 404)

    class RateLimited(retryAfterSeconds: Long?) :
        HfException(
            "Hugging Face rate limit reached (429)." +
                (retryAfterSeconds?.let { " Retry after $it seconds." } ?: " Wait a moment and try again, or add a token in Settings."),
            429,
        )

    class Http(code: Int, serverMessage: String?) :
        HfException("Hugging Face request failed with HTTP $code" + (serverMessage?.let { ": $it" } ?: "."), code)

    class Network(cause: Throwable) :
        HfException("Network error: ${cause.message ?: cause.javaClass.simpleName}. Check your connection.")

    class Parse(message: String) : HfException("Could not parse Hugging Face response: $message")
}

/** One row of GET /api/models (summary representation). */
data class HfModelSummary(
    val id: String,
    val author: String,
    val pipelineTag: String?,
    val tags: List<String>,
    val downloads: Long,
    val likes: Long,
    val createdAt: String?,
    val lastModified: String?,
    val gated: Boolean,
    val disabled: Boolean,
    val libraryName: String?,
    val license: String?,
) {
    /** Heuristic: repo advertises GGUF files (from API tags / library name). */
    val likelyGguf: Boolean
        get() = tags.any { it.equals("gguf", ignoreCase = true) } ||
            libraryName.equals("gguf", ignoreCase = true) ||
            id.contains("GGUF", ignoreCase = true)
}

/** One downloadable file in a model repo (from GET /api/models/{id}?blobs=true). */
data class HfFileInfo(
    val filename: String,
    val sizeBytes: Long?,
    val sha256: String?,
) {
    val isGguf: Boolean get() = filename.endsWith(".gguf", ignoreCase = true)

    /** Best-effort quantization label parsed from the filename (e.g. "Q4_K_M"). */
    val quantLabel: String? get() = QuantLabels.fromFilename(filename)
}

/** GET /api/models/{id}?blobs=true representation. */
data class HfModelDetail(
    val id: String,
    val author: String,
    val pipelineTag: String?,
    val tags: List<String>,
    val downloads: Long,
    val likes: Long,
    val createdAt: String?,
    val lastModified: String?,
    val gated: Boolean,
    val license: String?,
    val language: List<String>,
    val baseModel: String?,
    val ggufArchitecture: String?,
    val ggufContextLength: Long?,
    val libraryName: String?,
    /** Repo commit hash at fetch time — used to pin download URLs (brief §9). */
    val repoSha: String?,
    val files: List<HfFileInfo>,
) {
    val ggufFiles: List<HfFileInfo> get() = files.filter { it.isGguf }
}

object QuantLabels {
    // Longest/most-specific first so e.g. Q4_K_S wins over Q4_K.
    private val known = listOf(
        "IQ4_XS", "IQ4_NL", "IQ3_M", "IQ3_S", "IQ3_XXS", "IQ2_M", "IQ2_XS", "IQ2_XXS", "IQ1_M", "IQ1_S",
        "Q4_K_M", "Q4_K_S", "Q5_K_M", "Q5_K_S", "Q3_K_M", "Q3_K_S", "Q3_K_L", "Q6_K", "Q8_0", "Q4_K", "Q5_K",
        "Q4_0", "Q4_1", "Q5_0", "Q5_1", "Q2_K", "F16", "F32", "Q8_1",
    )

    fun fromFilename(filename: String): String? {
        val upper = filename.uppercase()
        // Prefer a label that appears as a delimited token (e.g. "-q4_k_m.gguf").
        for (label in known) {
            if (upper.contains(label)) return label
        }
        return null
    }
}

private fun JSONObject.optStringOrNull(key: String): String? =
    if (isNull(key)) null else optString(key).ifBlank { null }

private fun JSONObject.optLongOrNull(key: String): Long? =
    if (!has(key) || isNull(key)) null else optLong(key)

private fun JSONObject.optStringList(key: String): List<String> {
    val arr: JSONArray = optJSONArray(key) ?: return emptyList()
    return (0 until arr.length()).mapNotNull { i ->
        val v = arr.opt(i)
        when (v) {
            is String -> v
            else -> v?.toString()
        }
    }
}

private fun extractLicense(json: JSONObject): String? {
    json.optJSONObject("cardData")?.optStringOrNull("license")?.let { return it }
    val tags = json.optStringList("tags")
    return tags.firstOrNull { it.startsWith("license:") }?.removePrefix("license:")
}

fun parseModelSummary(json: JSONObject): HfModelSummary {
    val id = json.optString("id").ifBlank { json.optString("modelId") }
    val author = json.optStringOrNull("author") ?: id.substringBefore('/')
    return HfModelSummary(
        id = id,
        author = author,
        pipelineTag = json.optStringOrNull("pipeline_tag"),
        tags = json.optStringList("tags"),
        downloads = json.optLong("downloads"),
        likes = json.optLong("likes"),
        createdAt = json.optStringOrNull("createdAt"),
        lastModified = json.optStringOrNull("lastModified"),
        gated = when (val g = json.opt("gated")) {
            is Boolean -> g
            is String -> g.isNotBlank()
            else -> false
        },
        disabled = json.optBoolean("disabled"),
        libraryName = json.optStringOrNull("library_name"),
        license = extractLicense(json),
    )
}

fun parseModelDetail(json: JSONObject): HfModelDetail {
    val id = json.optString("id").ifBlank { json.optString("modelId") }
    val siblings = json.optJSONArray("siblings") ?: JSONArray()
    val files = (0 until siblings.length()).mapNotNull { i ->
        val f = siblings.optJSONObject(i) ?: return@mapNotNull null
        val name = f.optStringOrNull("rfilename") ?: return@mapNotNull null
        val size = f.optLongOrNull("size") ?: f.optJSONObject("lfs")?.optLongOrNull("size")
        val sha = f.optJSONObject("lfs")?.optStringOrNull("sha256")
        HfFileInfo(filename = name, sizeBytes = size, sha256 = sha)
    }
    val gguf = json.optJSONObject("gguf")
    val card = json.optJSONObject("cardData")
    return HfModelDetail(
        id = id,
        author = json.optStringOrNull("author") ?: id.substringBefore('/'),
        pipelineTag = json.optStringOrNull("pipeline_tag"),
        tags = json.optStringList("tags"),
        downloads = json.optLong("downloads"),
        likes = json.optLong("likes"),
        createdAt = json.optStringOrNull("createdAt"),
        lastModified = json.optStringOrNull("lastModified"),
        gated = when (val g = json.opt("gated")) {
            is Boolean -> g
            is String -> g.isNotBlank()
            else -> false
        },
        license = extractLicense(json),
        language = card?.optStringList("language") ?: emptyList(),
        baseModel = card?.optStringOrNull("base_model"),
        ggufArchitecture = gguf?.optStringOrNull("architecture"),
        ggufContextLength = gguf?.optLongOrNull("context_length"),
        libraryName = json.optStringOrNull("library_name"),
        repoSha = json.optStringOrNull("sha"),
        files = files,
    )
}
