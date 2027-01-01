package com.modelhub.app.core.cloud

import org.json.JSONArray
import org.json.JSONObject

/**
 * OpenAI-compatible chat-completions wire format (pure functions).
 *
 * Used for the optional cloud route: when the user configures their own
 * OpenAI-compatible server (OpenAI, llama.cpp server, LM Studio, vLLM, …)
 * the app can chat with models served there instead of on-device. All
 * request/response shaping lives here so it can be unit-tested without a
 * network connection.
 */
object OpenAiCompat {

    /** Builds the POST body for /chat/completions (non-exploding defaults). */
    fun buildChatRequest(
        model: String,
        messages: List<Pair<String, String>>,
        temperature: Float?,
        maxTokens: Int?,
        stream: Boolean,
    ): String {
        val body = JSONObject()
        body.put("model", model)
        body.put("stream", stream)
        val arr = JSONArray()
        messages.forEach { (role, content) ->
            arr.put(JSONObject().put("role", role).put("content", content))
        }
        body.put("messages", arr)
        temperature?.let { body.put("temperature", it.toDouble()) }
        maxTokens?.let { body.put("max_tokens", it) }
        return body.toString()
    }

    /** Extracts choices[0].message.content from a non-streaming response. */
    fun parseChatResponse(json: String): String {
        val root = try {
            JSONObject(json)
        } catch (e: Exception) {
            throw CloudResponseException("Server response was not JSON: ${e.message}")
        }
        val choices = root.optJSONArray("choices")
            ?: throw CloudResponseException("Server response has no 'choices' array.")
        val first = choices.optJSONObject(0)
            ?: throw CloudResponseException("Server response 'choices' is empty.")
        val message = first.optJSONObject("message")
            ?: throw CloudResponseException("Server response choice has no 'message'.")
        return message.optString("content").ifBlank { "" }
    }

    /**
     * Parses one SSE line of a streaming response.
     * Returns the delta text, or null for keep-alives / [DONE] / non-data lines.
     */
    fun parseStreamDelta(line: String): String? {
        val trimmed = line.trim()
        if (trimmed.isEmpty() || trimmed.startsWith(":")) return null
        if (!trimmed.startsWith("data:")) return null
        val payload = trimmed.removePrefix("data:").trim()
        if (payload == "[DONE]") return null
        return try {
            val obj = JSONObject(payload)
            val delta = obj.optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("delta")
                ?: return null
            delta.optString("content").takeIf { it.isNotEmpty() }
        } catch (e: Exception) {
            null
        }
    }

    /** Normalizes a user-entered base URL to "<scheme>://host[:port]/v1". */
    fun normalizeBaseUrl(input: String): String? {
        var url = input.trim().trimEnd('/')
        if (url.isEmpty()) return null
        if (!url.startsWith("http://") && !url.startsWith("https://")) {
            url = "https://$url"
        }
        val path = url.removePrefix("http://").removePrefix("https://").substringAfter('/', "")
        if (path.isEmpty()) url = "$url/v1"
        return url
    }

    fun chatCompletionsUrl(baseUrl: String): String =
        baseUrl.trimEnd('/') + "/chat/completions"
}

/** Human-readable server response failures (never leaks the API key). */
class CloudResponseException(message: String) : Exception(message)
