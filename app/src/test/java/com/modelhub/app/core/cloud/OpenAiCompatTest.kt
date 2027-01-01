package com.modelhub.app.core.cloud

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Wire-format tests for the optional user-configured cloud route. */
class OpenAiCompatTest {

    @Test
    fun chatRequestCarriesModelMessagesAndOptions() {
        val body = OpenAiCompat.buildChatRequest(
            model = "Qwen/Qwen2.5-0.5B-Instruct",
            messages = listOf("system" to "You are terse.", "user" to "Hello!"),
            temperature = 0.7f,
            maxTokens = 256,
            stream = true,
        )
        val json = org.json.JSONObject(body)
        assertEquals("Qwen/Qwen2.5-0.5B-Instruct", json.getString("model"))
        assertEquals(true, json.getBoolean("stream"))
        assertEquals(0.7, json.getDouble("temperature"), 1e-6)
        assertEquals(256, json.getInt("max_tokens"))
        val messages = json.getJSONArray("messages")
        assertEquals(2, messages.length())
        assertEquals("system", messages.getJSONObject(0).getString("role"))
        assertEquals("Hello!", messages.getJSONObject(1).getString("content"))
    }

    @Test
    fun nonStreamingResponseParsesContent() {
        val response = """
            {"id":"1","object":"chat.completion",
             "choices":[{"index":0,"finish_reason":"stop",
               "message":{"role":"assistant","content":"Hi there!"}}],
             "usage":{"total_tokens":9}}
        """.trimIndent()
        assertEquals("Hi there!", OpenAiCompat.parseChatResponse(response))
    }

    @Test
    fun malformedResponsesExplainTheProblem() {
        val e1 = org.junit.jupiter.api.Assertions.assertThrows(CloudResponseException::class.java) {
            OpenAiCompat.parseChatResponse("<html>not json</html>")
        }
        assertTrue(e1.message!!.contains("not JSON"))
        val e2 = org.junit.jupiter.api.Assertions.assertThrows(CloudResponseException::class.java) {
            OpenAiCompat.parseChatResponse("""{"error":"no choices"}""")
        }
        assertTrue(e2.message!!.contains("choices"))
    }

    @Test
    fun sseDeltasParseAndTerminatorsAreIgnored() {
        assertEquals("Hel", OpenAiCompat.parseStreamDelta("""data: {"choices":[{"delta":{"content":"Hel"}}]}"""))
        assertEquals("lo", OpenAiCompat.parseStreamDelta("""data: {"choices":[{"delta":{"content":"lo"}}]}"""))
        assertNull(OpenAiCompat.parseStreamDelta("data: [DONE]"))
        assertNull(OpenAiCompat.parseStreamDelta(": keep-alive"))
        assertNull(OpenAiCompat.parseStreamDelta(""))
        assertNull(OpenAiCompat.parseStreamDelta("""data: {"choices":[{"delta":{}}]}"""))
    }

    @Test
    fun baseUrlNormalizationAddsV1() {
        assertEquals("https://api.openai.com/v1", OpenAiCompat.normalizeBaseUrl("https://api.openai.com/v1/"))
        assertEquals("https://api.openai.com/v1", OpenAiCompat.normalizeBaseUrl("api.openai.com"))
        assertEquals("http://192.168.1.10:8080/v1", OpenAiCompat.normalizeBaseUrl("http://192.168.1.10:8080"))
        assertEquals(
            "https://api.openai.com/v1/chat/completions",
            OpenAiCompat.chatCompletionsUrl("https://api.openai.com/v1"),
        )
    }
}
