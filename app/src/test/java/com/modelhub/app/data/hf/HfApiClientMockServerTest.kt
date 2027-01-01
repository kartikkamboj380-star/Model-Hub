package com.modelhub.app.data.hf

import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.atomic.AtomicReference

/**
 * Mock-server tests (brief §19) against a small hand-rolled HTTP fake built
 * on plain java.net sockets (the JDK's HttpServer module is not on AGP's
 * unit-test compile path). Covers HTTP error mapping, Link-header paging,
 * Range-on-resume, the token-never-leaves-huggingface.co rule, and
 * revision-pinned URLs.
 */
class HfApiClientMockServerTest {

    /**
     * Minimal single-request-per-connection HTTP server: parses the request
     * line + headers, hands them to [route], writes status/headers/body.
     */
    class TinyHttpServer(private val route: (Request) -> Response) {
        data class Request(val method: String, val path: String, val query: String?, val headers: Map<String, String>)
        data class Response(val status: Int, val headers: Map<String, String> = emptyMap(), val body: ByteArray)

        private lateinit var server: ServerSocket
        @Volatile private var running = true
        val lastRequest = AtomicReference<Request?>(null)

        fun start(): Int {
            server = ServerSocket(0, 50, java.net.InetAddress.getByName("127.0.0.1"))
            val port = server.localPort
            Thread {
                while (running) {
                    val socket = try { server.accept() } catch (e: Exception) { if (!running) return@Thread else throw e }
                    handle(socket)
                }
            }.apply { isDaemon = true }.start()
            return port
        }

        private fun handle(socket: Socket) {
            try {
                socket.getInputStream().buffered().let { input ->
                    val reader = BufferedReader(InputStreamReader(input, Charsets.US_ASCII))
                    val requestLine = reader.readLine() ?: return
                    val parts = requestLine.split(" ")
                    val method = parts.getOrNull(0) ?: "GET"
                    val target = parts.getOrNull(1) ?: "/"
                    val headers = HashMap<String, String>()
                    while (true) {
                        val line = reader.readLine() ?: break
                        if (line.isEmpty()) break
                        val idx = line.indexOf(':')
                        if (idx > 0) headers[line.substring(0, idx).trim().lowercase()] = line.substring(idx + 1).trim()
                    }
                    val pathAndQuery = target
                    val path = pathAndQuery.substringBefore('?')
                    val query = pathAndQuery.substringAfter('?', "").ifEmpty { null }
                    val req = Request(method, path, query, headers)
                    lastRequest.set(req)
                    val res = route(req)
                    val head = buildString {
                        append("HTTP/1.1 ${res.status} S\r\n")
                        append("Content-Length: ${res.body.size}\r\n")
                        append("Connection: close\r\n")
                        res.headers.forEach { (k, v) -> append("$k: $v\r\n") }
                        append("\r\n")
                    }
                    socket.getOutputStream().use { out ->
                        out.write(head.toByteArray(Charsets.US_ASCII))
                        out.write(res.body)
                        out.flush()
                    }
                }
            } catch (e: Exception) {
                // client aborted / test ended
            } finally {
                try { socket.close() } catch (e: Exception) {}
            }
        }

        fun stop() {
            running = false
            try { server.close() } catch (e: Exception) {}
        }
    }

    private lateinit var apiServer: TinyHttpServer
    private lateinit var cdnServer: TinyHttpServer
    private var apiUrl: String = ""
    private var cdnUrl: String = ""

    @BeforeEach
    fun start() {
        apiServer = TinyHttpServer { req ->
            when {
                req.path.endsWith("/missing") -> TinyHttpServer.Response(404, body = """{"error":"not found"}""".toByteArray())
                req.path.endsWith("/gated401") -> TinyHttpServer.Response(401, body = """{"error":"auth"}""".toByteArray())
                req.path.endsWith("/forbidden403") -> TinyHttpServer.Response(403, body = """{"error":"gated"}""".toByteArray())
                req.path.endsWith("/rate429") ->
                    TinyHttpServer.Response(429, headers = mapOf("Retry-After" to "7"), body = """{"error":"slow down"}""".toByteArray())
                req.path.endsWith("/boom500") -> TinyHttpServer.Response(500, body = "oops".toByteArray())
                req.path.startsWith("/api/models") && req.query?.contains("page=2") == true ->
                    TinyHttpServer.Response(200, body = """[{"id":"c/d","downloads":6}]""".toByteArray())
                req.path.startsWith("/api/models") ->
                    TinyHttpServer.Response(
                        200,
                        headers = mapOf("Link" to "<$apiUrl/api/models?page=2&limit=2>; rel=\"next\""),
                        body = """[{"id":"a/b","downloads":5}]""".toByteArray(),
                    )
                req.path.endsWith("/missing") -> TinyHttpServer.Response(404, body = """{"error":"not found"}""".toByteArray())
                req.path.endsWith("/gated401") -> TinyHttpServer.Response(401, body = """{"error":"auth"}""".toByteArray())
                req.path.endsWith("/forbidden403") -> TinyHttpServer.Response(403, body = """{"error":"gated"}""".toByteArray())
                req.path.endsWith("/rate429") ->
                    TinyHttpServer.Response(429, headers = mapOf("Retry-After" to "7"), body = """{"error":"slow down"}""".toByteArray())
                req.path.endsWith("/boom500") -> TinyHttpServer.Response(500, body = "oops".toByteArray())
                req.path.startsWith("/api/models") && req.query?.contains("page=2") == true ->
                    TinyHttpServer.Response(200, body = """[{"id":"c/d","downloads":6}]""".toByteArray())
                req.path.startsWith("/api/models") ->
                    TinyHttpServer.Response(
                        200,
                        headers = mapOf("Link" to "<$apiUrl/api/models?page=2&limit=2>; rel=\"next\""),
                        body = """[{"id":"a/b","downloads":5}]""".toByteArray(),
                    )
                else -> TinyHttpServer.Response(404, body = ByteArray(0))
            }
        }
        cdnServer = TinyHttpServer { req ->
            TinyHttpServer.Response(200, body = "GGUF-payload".toByteArray())
        }
        apiUrl = "http://127.0.0.1:${apiServer.start()}"
        cdnUrl = "http://127.0.0.1:${cdnServer.start()}"
    }

    @AfterEach
    fun stop() {
        apiServer.stop()
        cdnServer.stop()
    }

    private fun client(withToken: String? = null): HfApiClient =
        HfApiClient(tokenProvider = { withToken }, baseUrl = apiUrl)

    // ---- error mapping ----

    @Test
    fun notFoundMapsTo404WithModelId() = runBlockingTest {
        val e = runCatching { client().getModelDetail("missing") }.exceptionOrNull()
        assertTrue(e is HfException.NotFound)
        assertEquals(404, (e as HfException).httpCode)
    }

    @Test
    fun unauthorizedMapsTo401() = runBlockingTest {
        val e = runCatching { client().getModelDetail("gated401") }.exceptionOrNull()
        assertTrue(e is HfException.Unauthorized)
    }

    @Test
    fun forbiddenMapsTo403() = runBlockingTest {
        val e = runCatching { client().getModelDetail("forbidden403") }.exceptionOrNull()
        assertTrue(e is HfException.Forbidden)
    }

    @Test
    fun rateLimitedHonorsRetryAfter() = runBlockingTest {
        val e = runCatching { client().getModelDetail("rate429") }.exceptionOrNull()
        assertTrue(e is HfException.RateLimited)
        assertTrue(e!!.message!!.contains("7"))
    }

    @Test
    fun serverErrorMapsToHttp500() = runBlockingTest {
        val e = runCatching { client().getModelDetail("boom500") }.exceptionOrNull()
        assertTrue(e is HfException.Http)
        assertEquals(500, (e as HfException.Http).httpCode)
    }

    // ---- pagination ----

    @Test
    fun linkHeaderPaginationIsFollowed() = runBlockingTest {
        val page = client().searchModels("", null, "downloads", limit = 2)
        assertEquals(1, page.models.size)
        assertTrue(page.nextCursorUrl!!.endsWith("/api/models?page=2&limit=2"))
    }

    // ---- download connection: Range on resume + redirect hop ----

    @Test
    fun redirectIsFollowedManuallyWithRangePreserved() {
        // apiServer 302s to the CDN path when routed as a download
        val downloadServer = TinyHttpServer { req ->
            if (req.path.endsWith("/resolve/main/file.gguf")) {
                TinyHttpServer.Response(302, headers = mapOf("Location" to "$cdnUrl/file.gguf"), body = ByteArray(0))
            } else {
                TinyHttpServer.Response(200, body = "GGUF-payload".toByteArray())
            }
        }
        val port = downloadServer.start()
        val conn = client().openDownloadConnection("http://127.0.0.1:$port/repo/resolve/main/file.gguf", 1234)
        assertEquals(200, conn.responseCode)
        conn.disconnect()
        // The redirect hop re-issued the SAME Range request.
        assertEquals("bytes=1234-", cdnServer.lastRequest.get()!!.headers["range"])
        downloadServer.stop()
    }

    // ---- token rule (pure + end-to-end) ----

    @Test
    fun authIsOnlySentToTheApiHost() {
        // The single rule both connection paths use: only the configured API
        // host (huggingface.co in production) receives the token.
        val production = HfApiClient(tokenProvider = { "hf_secret_token" })
        assertTrue(production.shouldSendAuthTo("https://huggingface.co/a/b/resolve/main/f.gguf"))
        assertTrue(production.shouldSendAuthTo("https://huggingface.co/api/models?x=1"))
        assertEquals(false, production.shouldSendAuthTo("https://cdn-lfs.huggingface.co/repo/9217f5db/f.gguf"))
        assertEquals(false, production.shouldSendAuthTo("https://evil.example.com/steal"))
        val mocked = client(withToken = "hf_secret_token")
        assertTrue(mocked.shouldSendAuthTo("$apiUrl/api/models?x=1"))
        assertEquals(false, mocked.shouldSendAuthTo("http://127.0.0.2:9999/file.gguf"))
        assertEquals(false, mocked.shouldSendAuthTo("https://evil.example.com/steal"))
    }

    @Test
    fun noTokenMeansNoAuthorizationHeader() {
        val downloadServer = TinyHttpServer { _ -> TinyHttpServer.Response(200, body = "x".toByteArray()) }
        val port = downloadServer.start()
        val conn = client().openDownloadConnection("http://127.0.0.1:$port/f.gguf", 0)
        assertEquals(200, conn.responseCode)
        conn.disconnect()
        assertNull(downloadServer.lastRequest.get()!!.headers["authorization"])
        downloadServer.stop()
    }

    // ---- revision-pinned URLs ----

    @Test
    fun resolveUrlPinsRevisionAndFallsBackToMain() {
        val production = HfApiClient(tokenProvider = { null })
        assertEquals(
            "https://huggingface.co/a/b/resolve/9217f5db/file.gguf",
            production.resolveUrl("a/b", "file.gguf", "9217f5db"),
        )
        assertEquals(
            "https://huggingface.co/a/b/resolve/main/file.gguf",
            production.resolveUrl("a/b", "file.gguf", null),
        )
    }

    private fun runBlockingTest(block: suspend () -> Unit) = runBlocking { block() }
}
