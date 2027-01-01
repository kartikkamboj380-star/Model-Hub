package com.modelhub.app.core

import com.modelhub.app.data.hf.QuantLabels
import com.modelhub.app.data.hf.parseModelDetail
import com.modelhub.app.data.hf.parseModelSummary
import org.json.JSONArray
import org.json.JSONObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Parsing tests against payloads shaped exactly like the live Hub API
 * (captured from GET /api/models/Qwen/Qwen2.5-0.5B-Instruct-GGUF?blobs=true).
 */
class HfModelsTest {

    @Test
    fun parsesSummaryRow() {
        val json = JSONObject(
            """
            {"_id":"66e98ad5d89bf05ecbbdfe9e","id":"Qwen/Qwen2.5-0.5B-Instruct-GGUF","private":false,
             "pipeline_tag":"text-generation","tags":["gguf","chat","text-generation","license:apache-2.0","conversational"],
             "downloads":1077923,"likes":198,"modelId":"Qwen/Qwen2.5-0.5B-Instruct-GGUF","author":"Qwen",
             "gated":false,"disabled":false,"library_name":"transformers",
             "createdAt":"2024-09-19T08:17:29.000Z","lastModified":"2024-09-20T06:20:24.000Z",
             "cardData":{"license":"apache-2.0"}}
            """.trimIndent()
        )
        val summary = parseModelSummary(json)
        assertEquals("Qwen/Qwen2.5-0.5B-Instruct-GGUF", summary.id)
        assertEquals("Qwen", summary.author)
        assertEquals(1077923L, summary.downloads)
        assertEquals(198L, summary.likes)
        assertFalse(summary.gated)
        assertTrue(summary.likelyGguf)
        assertEquals("apache-2.0", summary.license)
    }

    @Test
    fun parsesDetailWithFileSizesAndGgufInfo() {
        val json = JSONObject(
            """
            {"id":"Qwen/Qwen2.5-0.5B-Instruct-GGUF","author":"Qwen","pipeline_tag":"text-generation",
             "tags":["gguf","text-generation"],"downloads":10,"likes":3,"gated":"auto","disabled":false,
             "cardData":{"license":"apache-2.0","language":["en"],"base_model":"Qwen/Qwen2.5-0.5B-Instruct"},
             "gguf":{"total":630167424,"architecture":"qwen2","context_length":8192,"totalFileSize":1266425696},
             "siblings":[
               {"rfilename":"README.md","size":4856},
               {"rfilename":"qwen2.5-0.5b-instruct-q4_k_m.gguf","size":491400032,
                "lfs":{"sha256":"74a4da8c9fdbcd15bd1f6d01d621410d31c6fc00986f5eb687824e7b93d7a9db","size":491400032}},
               {"rfilename":"qwen2.5-0.5b-instruct-q8_0.gguf","size":675710816}
             ]}
            """.trimIndent()
        )
        val detail = parseModelDetail(json)
        assertTrue(detail.gated) // "auto" gating is reported as gated=true
        assertEquals("qwen2", detail.ggufArchitecture)
        assertEquals(8192L, detail.ggufContextLength)
        assertEquals("apache-2.0", detail.license)
        assertEquals("Qwen/Qwen2.5-0.5B-Instruct", detail.baseModel)
        assertEquals(2, detail.ggufFiles.size)
        val q4 = detail.ggufFiles.first { it.filename.contains("q4_k_m") }
        assertEquals(491400032L, q4.sizeBytes)
        assertEquals("Q4_K_M", q4.quantLabel)
        assertEquals("74a4da8c9fdbcd15bd1f6d01d621410d31c6fc00986f5eb687824e7b93d7a9db", q4.sha256)
    }

    @Test
    fun emptySiblingsArrayParsesToNoFiles() {
        val json = JSONObject("""{"id":"a/b","siblings":[]}""")
        val detail = parseModelDetail(json)
        assertEquals(0, detail.files.size)
    }

    @Test
    fun quantLabelsAreLongestMatch() {
        assertEquals("Q4_K_S", QuantLabels.fromFilename("model-Q4_K_S.gguf"))
        assertEquals("Q4_K_M", QuantLabels.fromFilename("model-q4_k_m.gguf"))
        assertEquals("IQ4_XS", QuantLabels.fromFilename("model-UD-IQ4_XS.gguf"))
        assertEquals("F16", QuantLabels.fromFilename("model-F16.gguf"))
        assertEquals(null, QuantLabels.fromFilename("model.gguf"))
    }

    @Test
    fun summaryDefaultsAreSafeForMissingFields() {
        val arr = JSONArray("""[{"id":"x/y"}]""")
        val summary = parseModelSummary(arr.getJSONObject(0))
        assertEquals("x/y", summary.id)
        assertEquals("x", summary.author)
        assertEquals(0L, summary.downloads)
        assertFalse(summary.gated)
        assertFalse(summary.likelyGguf)
    }
}
