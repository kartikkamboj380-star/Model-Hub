package com.modelhub.app.data.download

import com.modelhub.app.data.hf.HfException
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Regression tests for the download-crash fix round:
 *  - registry records must round-trip through JSON exactly (the UI and the
 *    worker both read this state; corruption here wedges downloads),
 *  - model ids must sanitize to safe directory names,
 *  - gated-model errors must explain that access is required (and public
 *    downloads must never need a token — the client sends no Authorization
 *    header when none is saved; see HfApiClient).
 */
class DownloadRegressionTest {

    @Test
    fun recordJsonRoundTripPreservesAllFields() {
        val record = DownloadRecord(
            id = "abc123",
            modelId = "Qwen/Qwen2.5-0.5B-Instruct-GGUF",
            filename = "qwen2.5-0.5b-instruct-q4_k_m.gguf",
            url = "https://huggingface.co/Qwen/Qwen2.5-0.5B-Instruct-GGUF/resolve/main/qwen2.5-0.5b-instruct-q4_k_m.gguf",
            totalBytes = 491_400_032L,
            downloadedBytes = 123_456L,
            status = DownloadStatus.PAUSED,
            errorMessage = null,
            createdAtMillis = 1_700_000_000_000L,
            localRelativePath = "Qwen__Qwen2.5-0.5B-Instruct-GGUF/qwen2.5-0.5b-instruct-q4_k_m.gguf",
        )
        val restored = DownloadRecord.fromJson(DownloadRecord.toJson(record))
        assertEquals(record, restored)
        assertEquals(0f, restored.progressFraction.coerceAtLeast(0f), 0.001f)
    }

    @Test
    fun failedRecordKeepsItsErrorMessage() {
        val record = DownloadRecord(
            id = "x1",
            modelId = "a/b",
            filename = "m.gguf",
            url = "https://example.invalid/m.gguf",
            totalBytes = 10L,
            downloadedBytes = 4L,
            status = DownloadStatus.FAILED,
            errorMessage = "This model requires Hugging Face access (401).",
            createdAtMillis = 5L,
            localRelativePath = "a__b/m.gguf",
        )
        val restored = DownloadRecord.fromJson(DownloadRecord.toJson(record))
        assertEquals(record, restored)
        assertEquals(0.4f, restored.progressFraction, 0.001f)
    }

    @Test
    fun sanitizeProducesSafeDirectoryNames() {
        assertEquals(
            "Qwen__Qwen2.5-0.5B-Instruct-GGUF",
            DownloadRepository.sanitize("Qwen/Qwen2.5-0.5B-Instruct-GGUF"),
        )
        assertEquals("a__b_c", DownloadRepository.sanitize("a/b c"))
        assertEquals("plain", DownloadRepository.sanitize("plain"))
    }

    @Test
    fun gatedErrorsExplainAccessIsRequired() {
        assertTrue(HfException.Unauthorized().message!!.contains("requires Hugging Face access"))
        assertTrue(HfException.Forbidden().message!!.contains("requires Hugging Face access"))
    }
}
