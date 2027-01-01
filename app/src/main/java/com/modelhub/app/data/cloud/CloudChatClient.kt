package com.modelhub.app.data.cloud

import com.modelhub.app.core.cloud.CloudResponseException
import com.modelhub.app.core.cloud.OpenAiCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.BufferedReader
import java.io.IOException
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets

/**
 * Streams a chat completion from the user's configured OpenAI-compatible
 * endpoint. No model weights are involved — the server runs the model; the
 * phone only sends/receives chat text (the UI states this plainly).
 */
class CloudChatClient(private val store: CloudEndpointStore) {

    /** Streams the assistant reply; [onDelta] is called on the IO dispatcher as chunks arrive. */
    suspend fun streamChat(
        model: String,
        messages: List<Pair<String, String>>,
        temperature: Float?,
        maxTokens: Int?,
        isCancelled: () -> Boolean,
        onDelta: (String) -> Unit,
    ): String = withContext(Dispatchers.IO) {
        val endpoint = store.get()
            ?: throw CloudResponseException("No cloud server is configured. Add one in Settings first.")
        val url = OpenAiCompat.chatCompletionsUrl(OpenAiCompat.normalizeBaseUrl(endpoint.baseUrl) ?: endpoint.baseUrl)
        val body = OpenAiCompat.buildChatRequest(
            model = model.ifBlank { endpoint.model ?: endpoint.baseUrl },
            messages = messages,
            temperature = temperature,
            maxTokens = maxTokens,
            stream = true,
        )

        val conn = try {
            (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 15_000
                readTimeout = 120_000
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("Accept", "text/event-stream")
                endpoint.apiKey?.takeIf { it.isNotBlank() }?.let {
                    setRequestProperty("Authorization", "Bearer $it")
                }
            }
        } catch (e: IOException) {
            throw CloudResponseException("Could not reach ${redact(endpoint.baseUrl)}: ${e.message ?: e.javaClass.simpleName}")
        }

        try {
            val bytes = body.toByteArray(StandardCharsets.UTF_8)
            conn.setFixedLengthStreamingMode(bytes.size)
            conn.outputStream.use { it.write(bytes) }

            val code = conn.responseCode
            if (code !in 200..299) {
                val serverMessage = try {
                    conn.errorStream?.bufferedReader(StandardCharsets.UTF_8)?.use {
                        it.readText().take(400)
                    }
                } catch (e: Exception) {
                    null
                }
                throw mapHttpError(code, serverMessage)
            }

            val full = StringBuilder()
            conn.inputStream.use { stream ->
                BufferedReader(InputStreamReader(stream, StandardCharsets.UTF_8)).use { reader ->
                    while (true) {
                        if (isCancelled()) break
                        val line = reader.readLine() ?: break
                        val delta = OpenAiCompat.parseStreamDelta(line) ?: continue
                        full.append(delta)
                        onDelta(delta)
                    }
                }
            }
            full.toString()
        } catch (e: CloudResponseException) {
            throw e
        } catch (e: IOException) {
            throw CloudResponseException("Connection to ${redact(endpoint.baseUrl)} failed: ${e.message ?: e.javaClass.simpleName}")
        } finally {
            conn.disconnect()
        }
    }

    private fun mapHttpError(code: Int, serverMessage: String?): CloudResponseException {
        val detail = serverMessage?.let {
            try {
                JSONObject(it).optString("error").ifBlank { null } ?: it
            } catch (e: Exception) {
                it
            }
        }?.take(200)
        return when (code) {
            401 -> CloudResponseException("The server rejected the API key (401)." + (detail?.let { " $it" } ?: ""))
            404 -> CloudResponseException("Endpoint not found (404). Check the base URL (it should include /v1) and the model name." + (detail?.let { " $it" } ?: ""))
            429 -> CloudResponseException("The server is rate limiting (429). Try again shortly.")
            else -> CloudResponseException("Server error (HTTP $code)." + (detail?.let { " $it" } ?: ""))
        }
    }

    /** Never include the API key in messages; only the host is useful. */
    private fun redact(baseUrl: String): String = try {
        java.net.URI(baseUrl).host ?: baseUrl
    } catch (e: Exception) {
        baseUrl
    }
}
