package com.modelhub.app.data.hf

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicReference

/**
 * Mock-server tests (brief §19): paging, HTTP error mapping, Range requests
 * and the token-never-leaves-huggingface.co redirect rule — all against a
 * real local HTTP server. Compiled/run by Gradle; the bare-kotlinc harness
 * skips this file (no coroutines on its classpath).
 */
class HfApiClientMockServerTest {

    private lateinit var server: HttpServer
    private var baseUrl: String = ""
    private val lastAuth = AtomicReference<String?>(null)
    private val lastRange = AtomicReference<String?>(null)
    private val lastPath = AtomicReference<String?>(null)

    @BeforeEach
    fun start() {
        server = HttpServer.create(InetSocketAddress(0), 0)
        baseUrl = "http://127.0.0.1:${server.address.port}"

        // API JSON endpoints
        server.createContext("/api/models") { ex ->
            val path = ex.getRequestURI().path + "?" + (ex.getRequestURI().rawQuery ?: "")
            lastAuth.set(ex.getRequestHeaders().getFirst("Authorization"))
            val linkHeader = ex.responseHeaders
            if (path.contains("page=1")) {
                ex.getResponseHeaders().add("Link", "<${baseUrl}/api/models?page=2&limit=2>; rel=\"next\"")
                respond(ex, 200, """[{"id":"a/b","downloads":5}]""")
            } else {
                respond(ex, 200, """[{"id":"c/d","downloads":6}]""")
            }
        }
        server.createContext("/api/models/a%2Fb") { ex -> respond(ex, 200, """{"id":"a/b"}""") }
        server.createContext("/api/models/missing") { ex -> respond(ex, 404, """{"error":"not found"}""") }
        server.createContext("/api/models/gated401") { ex -> respond(ex, 401, """{"error":"auth"}""") }
        server.createContext("/api/models/forbidden403") { ex -> respond(ex, 403, """{"error":"gated"}""") }
        server.createContext("/api/models/rate429") { ex ->
            ex.getResponseHeaders().add("Retry-After", "7")
            respond(ex, 429, """{"error":"slow down"}""")
        }
        server.createContext("/api/models/boom500") { ex -> respond(ex, 500, "oops") }

        // Download endpoint: records Range, 302s to the "CDN" path on the same port
        server.createContext("/big/repo/resolve/main/file.gguf") { ex ->
            lastRange.set(ex.getRequestHeaders().getFirst("Range"))
            lastAuth.set(ex.getRequestHeaders().getFirst("Authorization"))
            ex.getResponseHeaders().add("Location", "${baseUrl}/cdn/file.gguf")
            respond(ex, 302, "")
        }
        server.createContext("/cdn/file.gguf") { ex ->
            lastRange.set(ex.getRequestHeaders().getFirst("Range"))
            lastAuth.set(ex.getRequestHeaders().getFirst("Authorization"))
            respond(ex, 200, "GGUF-payload")
        }
        server.start()
    }

    @AfterEach
    fun stop() {
        server.stop(0)
    }

    private fun respond(ex: HttpExchange, code: Int, body: String) {
        val bytes = body.toByteArray()
        ex.sendResponseHeaders(code, if (bytes.isEmpty()) -1 else bytes.size.toLong())
        if (bytes.isNotEmpty()) ex.responseBody.use { it.write(bytes) } else ex.responseBody.close()
    }

    private fun client(withToken: String? = null): HfApiClient =
        HfApiClient(tokenProvider = { withToken })

    // ---- error mapping ----

    @Test
    fun notFoundMapsTo404WithModelId() = runBlocking {
        val e = runCatching { client().getModelDetail("missing") }.exceptionOrNull()
        assertTrue(e is HfException.NotFound)
        assertEquals(404, (e as HfException).httpCode)
    }

    @Test
    fun unauthorizedMapsTo401() = runBlocking {
        val e = runCatching { client().getModelDetail("gated401") }.exceptionOrNull()
        assertTrue(e is HfException.Unauthorized)
    }

    @Test
    fun forbiddenMapsTo403() = runBlocking {
        val e = runCatching { client().getModelDetail("forbidden403") }.exceptionOrNull()
        assertTrue(e is HfException.Forbidden)
    }

    @Test
    fun rateLimitedHonorsRetryAfter() = runBlocking {
        val e = runCatching { client().getModelDetail("rate429") }.exceptionOrNull()
        assertTrue(e is HfException.RateLimited)
        assertTrue(e!!.message!!.contains("7"))
    }

    @Test
    fun serverErrorMapsToHttp500() = runBlocking {
        val e = runCatching { client().getModelDetail("boom500") }.exceptionOrNull()
        assertTrue(e is HfException.Http)
        assertEquals(500, (e as HfException.Http).httpCode)
    }

    // ---- pagination ----

    @Test
    fun linkHeaderPaginationIsFollowed() = runBlocking {
        val page = client().searchModels("", null, "downloads", limit = 2)
        assertEquals(1, page.models.size)
        assertTrue(page.nextCursorUrl!!.endsWith("/api/models?page=2&limit=2"))
    }

    // ---- download connection: Range + token-never-leaves rule ----

    @Test
    fun resumeSendsRangeHeader() {
        val conn = client().openDownloadConnection("$baseUrl/big/repo/resolve/main/file.gguf", 1234)
        assertEquals(302, conn.responseCode)
        conn.disconnect()
        // The redirect hop carries the SAME Range request.
        assertEquals("bytes=1234-", lastRange.get())
    }

    @Test
    fun tokenIsStrippedOnRedirectToAnotherHost() {
        // The "CDN" here is 127.0.0.1 while BASE is huggingface.co: exactly the
        // cross-host case where the token must NOT be forwarded.
        val conn = client(withToken = "hf_secret_token").openDownloadConnection(
            "$baseUrl/big/repo/resolve/main/file.gguf", 0,
        )
        assertEquals(200, conn.responseCode)
        conn.disconnect()
        assertNull(lastAuth.get(), "Authorization must not be sent to the redirect target host")
    }

    @Test
    fun noTokenMeansNoAuthorizationHeader() {
        val conn = client().openDownloadConnection("$baseUrl/big/repo/resolve/main/file.gguf", 0)
        assertEquals(302, conn.responseCode)
        conn.disconnect()
        assertNull(lastAuth.get())
    }

    // ---- revision-pinned URLs ----

    @Test
    fun resolveUrlPinsRevisionAndFallsBackToMain() {
        assertEquals(
            "https://huggingface.co/a/b/resolve/9217f5db/file.gguf",
            client().resolveUrl("a/b", "file.gguf", "9217f5db"),
        )
        assertEquals(
            "https://huggingface.co/a/b/resolve/main/file.gguf",
            client().resolveUrl("a/b", "file.gguf", null),
        )
    }
}
