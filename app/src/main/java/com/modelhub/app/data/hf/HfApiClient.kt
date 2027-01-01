package com.modelhub.app.data.hf

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

/**
 * Minimal Hugging Face Hub REST client using only [HttpURLConnection]
 * (no third-party HTTP/JSON dependencies).
 *
 * Endpoints used:
 *  - GET https://huggingface.co/api/models?...                 (search/list)
 *  - GET https://huggingface.co/api/models/{id}?blobs=true     (detail + file sizes)
 *  - GET https://huggingface.co/{id}/resolve/main/{file}       (file download)
 *
 * An optional personal access token (entered by the user in Settings,
 * stored encrypted on-device) is sent as `Authorization: Bearer …`.
 * Pagination follows the `Link: <url>; rel="next"` response header.
 */
class HfApiClient(
    private val tokenProvider: () -> String?,
    /** Override for tests (mock servers); defaults to the real Hub. */
    private val baseUrl: String = BASE,
) {
    private val base = baseUrl.trimEnd('/')
    data class SearchPage(
        val models: List<HfModelSummary>,
        val nextCursorUrl: String?,
    )

    suspend fun searchModels(
        query: String,
        pipelineTag: String?,
        sort: String,
        limit: Int = 24,
        cursorUrl: String? = null,
    ): SearchPage = withContext(Dispatchers.IO) {
        val url = cursorUrl ?: buildString {
            append("$base/api/models")
            val params = ArrayList<Pair<String, String>>()
            if (query.isNotBlank()) params.add("search" to query)
            if (!pipelineTag.isNullOrBlank()) params.add("pipeline_tag" to pipelineTag)
            params.add("sort" to sort)
            params.add("direction" to "-1")
            params.add("limit" to limit.toString())
            appendParams(params)
        }
        val (body, headers) = getJson(url)
        val arr = try {
            JSONArray(body)
        } catch (e: Exception) {
            throw HfException.Parse("model list was not a JSON array")
        }
        val models = (0 until arr.length()).mapNotNull { i ->
            arr.optJSONObject(i)?.let { parseModelSummary(it) }
        }
        SearchPage(models, parseNextLink(headers.entries.firstOrNull { it.key.equals("link", ignoreCase = true) }?.value))
    }

    suspend fun getModelDetail(modelId: String): HfModelDetail = withContext(Dispatchers.IO) {
        val url = "$base/api/models/${encodePath(modelId)}?blobs=true"
        val (body, _) = getJson(url, notFoundId = modelId)
        val json = try {
            JSONObject(body)
        } catch (e: Exception) {
            throw HfException.Parse("model detail was not a JSON object")
        }
        parseModelDetail(json)
    }

    /**
     * Public download URL for a repo file (token, if any, is added at request
     * time). [revision] should be the repo's commit hash from the detail
     * response so a file cannot change underneath a resumed download.
     */
    fun resolveUrl(modelId: String, filename: String, revision: String? = null): String =
        "$base/${encodePath(modelId)}/resolve/${encodePath(revision?.takeIf { it.isNotBlank() } ?: "main")}/${encodePath(filename)}"

    /**
     * Opens a connection for a (possibly resumed) file download, following up
     * to 5 redirects manually. The Authorization header is only ever sent to
     * huggingface.co: on a redirect to a DIFFERENT host the token is stripped
     * (brief §9: "confirm that redirects to other hosts do not receive it").
     * Caller owns the returned connection and must disconnect it.
     */
    fun openDownloadConnection(url: String, resumeFromBytes: Long): HttpURLConnection {
        var current = url
        val token = tokenProvider()?.takeIf { it.isNotBlank() }
        repeat(MAX_REDIRECTS) { redirect ->
            val conn = (URL(current).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 30_000
                readTimeout = 120_000
                instanceFollowRedirects = false
                setRequestProperty("User-Agent", USER_AGENT)
                if (shouldSendAuthTo(current)) {
                    token?.let { setRequestProperty("Authorization", "Bearer $it") }
                }
                if (resumeFromBytes > 0) {
                    setRequestProperty("Range", "bytes=$resumeFromBytes-")
                }
            }
            val code = conn.responseCode
            if (code in 300..399) {
                val location = conn.getHeaderField("Location")
                conn.disconnect()
                if (location.isNullOrBlank()) {
                    throw HfException.Http(code, "redirect without Location")
                }
                current = resolveRedirect(current, location)
                return@repeat
            }
            return conn
        }
        throw HfException.Http(310, "Too many redirects")
    }

    /** Resolves a Location header against the current URL. */
    private fun resolveRedirect(current: String, location: String): String {
        if (location.startsWith("http://") || location.startsWith("https://")) return location
        val base = URL(current)
        val path = if (location.startsWith("/")) location else "/" + location
        return URL(base.protocol, base.host, base.port, path).toString()
    }

    private fun sameHost(url: String, base: String): Boolean = try {
        URL(url).host.equals(URL(base).host, ignoreCase = true)
    } catch (e: Exception) {
        false
    }

    /**
     * The Authorization header is ONLY ever sent to huggingface.co hosts.
     * Internal (visible to unit tests): this is the single rule both the
     * download and the JSON paths use, verified by test.
     */
    internal fun shouldSendAuthTo(url: String): Boolean = sameHost(url, base)

    private fun getJson(url: String, notFoundId: String? = null): Pair<String, Map<String, String>> {
        val conn = try {
            (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 15_000
                readTimeout = 30_000
                instanceFollowRedirects = false
                setRequestProperty("Accept", "application/json")
                setRequestProperty("User-Agent", USER_AGENT)
                // Same rule as downloads: the token never leaves the API host.
                if (shouldSendAuthTo(url)) {
                    tokenProvider()?.takeIf { it.isNotBlank() }?.let {
                        setRequestProperty("Authorization", "Bearer $it")
                    }
                }
            }
        } catch (e: IOException) {
            throw HfException.Network(e)
        }
        try {
            val code = conn.responseCode
            val headers = conn.headerFields.entries.associate { (k, v) ->
                (k ?: "").lowercase() to (v?.firstOrNull() ?: "")
            }
            if (code !in 200..299) {
                throw mapHttpError(code, conn, notFoundId)
            }
            val body = conn.inputStream.bufferedReader(StandardCharsets.UTF_8).use { it.readText() }
            return body to headers
        } catch (e: HfException) {
            throw e
        } catch (e: IOException) {
            throw HfException.Network(e)
        } finally {
            conn.disconnect()
        }
    }

    private fun mapHttpError(code: Int, conn: HttpURLConnection, notFoundId: String?): HfException {
        val serverMessage = try {
            conn.errorStream?.bufferedReader(StandardCharsets.UTF_8)?.use { reader ->
                val buf = CharArray(1024)
                val n = reader.read(buf)
                if (n > 0) String(buf, 0, n) else null
            }
                ?.let { JSONObject(it).optString("error").ifBlank { null } }
        } catch (e: Exception) {
            null
        }
        return when (code) {
            401 -> HfException.Unauthorized()
            403 -> HfException.Forbidden()
            404 -> HfException.NotFound(notFoundId ?: "unknown")
            429 -> {
                val retry = conn.getHeaderField("Retry-After")?.toLongOrNull()
                HfException.RateLimited(retry)
            }
            else -> HfException.Http(code, serverMessage)
        }
    }

    private fun parseNextLink(linkHeader: String?): String? {
        if (linkHeader.isNullOrBlank()) return null
        // Format: <https://...?p=1&limit=24>; rel="next", <...>; rel="prev"
        return linkHeader.split(',').firstOrNull { it.contains("rel=\"next\"") }
            ?.substringAfter('<')?.substringBefore('>')
    }

    private fun StringBuilder.appendParams(params: List<Pair<String, String>>) {
        if (params.isEmpty()) return
        append('?')
        params.forEachIndexed { i, (k, v) ->
            if (i > 0) append('&')
            append(URLEncoder.encode(k, "UTF-8"))
            append('=')
            append(URLEncoder.encode(v, "UTF-8"))
        }
    }

    companion object {
        const val BASE = "https://huggingface.co"
        const val USER_AGENT = "ModelHub/1.0 (Android; Jetpack Compose)"
        private const val MAX_REDIRECTS = 5

        /** Encodes each path segment; model ids are [A-Za-z0-9._-/] in practice. */
        fun encodePath(path: String): String =
            path.split('/').joinToString("/") { segment ->
                URLEncoder.encode(segment, "UTF-8")
                    .replace("+", "%20")
                    .replace("%7E", "~")
            }
    }
}
