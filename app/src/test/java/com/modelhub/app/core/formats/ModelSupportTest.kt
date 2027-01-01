package com.modelhub.app.core.formats

import com.modelhub.app.data.hf.HfFileInfo
import com.modelhub.app.data.hf.HfModelDetail
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Format detection, required-file planning and honest support decisions,
 * driven by payloads shaped like real Hugging Face repositories.
 */
class ModelSupportTest {

    private fun file(name: String, size: Long = 1_000_000L, sha: String? = null) =
        HfFileInfo(filename = name, sizeBytes = size, sha256 = sha)

    private fun detail(
        id: String,
        files: List<HfFileInfo>,
        pipelineTag: String? = "text-generation",
        libraryName: String? = null,
        ggufArch: String? = null,
        tags: List<String> = listOf("gguf"),
    ) = HfModelDetail(
        id = id,
        author = id.substringBefore('/'),
        pipelineTag = pipelineTag,
        tags = tags,
        downloads = 1234L,
        likes = 10L,
        createdAt = "2024-01-01T00:00:00.000Z",
        lastModified = "2024-06-01T00:00:00.000Z",
        gated = false,
        license = "apache-2.0",
        language = listOf("en"),
        baseModel = null,
        ggufArchitecture = ggufArch,
        ggufContextLength = null,
        libraryName = libraryName,
        repoSha = "9217f5db79a29953eb74d5343926648285ec7e67",
        files = files,
    )

    // ---- GGUF ----

    @Test
    fun ggufSingleRepoPicksBestQuantAndIsLocallySupported() {
        val d = detail(
            "Qwen/Qwen2.5-0.5B-Instruct-GGUF",
            listOf(
                file("qwen2.5-0.5b-instruct-f16.gguf", 990_000_000L),
                file("qwen2.5-0.5b-instruct-q8_0.gguf", 530_000_000L),
                file("qwen2.5-0.5b-instruct-q4_k_m.gguf", 400_000_000L),
                file("README.md"),
            ),
            ggufArch = "qwen2",
        )
        val plan = ModelSupport.analyze(d)
        assertEquals(ModelFormat.GGUF, plan.format)
        assertEquals(SupportLevel.SUPPORTED_LOCALLY, plan.support)
        assertEquals(RuntimeKind.LOCAL_GGUF, plan.runtime)
        assertEquals("Q4_K_M", plan.quantLabel)
        assertEquals(listOf("qwen2.5-0.5b-instruct-q4_k_m.gguf"), plan.plannedFiles.map { it.filename })
        assertEquals(400_000_000L, plan.requiredBytes)
        assertEquals("qwen2.5-0.5b-instruct-q4_k_m.gguf", plan.primaryFilename)
        assertFalse(plan.isSharded)
        assertTrue(plan.reasons.any { it.contains("qwen2") })
    }

    @Test
    fun ggufShardedRepoRequiresEveryShard() {
        val d = detail(
            "unsloth/Llama-3.3-70B-Instruct-GGUF",
            listOf(
                file("Llama-3.3-70B-Instruct-Q4_K_M-00001-of-00003.gguf", 13_000_000_000L),
                file("Llama-3.3-70B-Instruct-Q4_K_M-00002-of-00003.gguf", 13_000_000_000L),
                file("Llama-3.3-70B-Instruct-Q4_K_M-00003-of-00003.gguf", 6_000_000_000L),
                file("mmproj-model-f16.gguf", 800_000L),
            ),
            ggufArch = "llama",
        )
        val plan = ModelSupport.analyze(d)
        assertTrue(plan.isSharded)
        assertEquals(3, plan.shardCount)
        // Honest (brief §10): the engine loads single .gguf files only, so a
        // sharded model is NOT supported and NO download is offered.
        assertEquals(SupportLevel.NOT_SUPPORTED, plan.support)
        assertTrue(plan.plannedFiles.isEmpty())
        assertEquals(0L, plan.requiredBytes)
        assertNull(plan.primaryFilename)
        assertTrue(plan.reasons.any { it.contains("split across") })
        assertTrue(plan.reasons.any { it.contains("not supported yet") })
    }

    @Test
    fun ggufWithUnsupportedArchitectureIsDownloadableButNotRunnable() {
        val d = detail("test/gemma-gguf", listOf(file("gemma-2b-q4_k_m.gguf")), ggufArch = "gemma")
        val plan = ModelSupport.analyze(d)
        assertEquals(ModelFormat.GGUF, plan.format)
        assertEquals(SupportLevel.NOT_SUPPORTED, plan.support)
        assertTrue(plan.plannedFiles.isEmpty())
        assertTrue(plan.reasons.any { it.contains("gemma") })
    }

    @Test
    fun unsupportedQuantizationOffersNoDownload() {
        val d = detail(
            "test/iq-model",
            listOf(
                file("model-IQ4_XS.gguf", 300_000_000L),
                file("model-Q2_K.gguf", 250_000_000L),
            ),
        )
        val plan = ModelSupport.analyze(d)
        assertEquals(ModelFormat.GGUF, plan.format)
        assertEquals(SupportLevel.NOT_SUPPORTED, plan.support)
        assertTrue(plan.plannedFiles.isEmpty())
        assertNull(plan.primaryFilename)
        assertTrue(plan.reasons.any { it.contains("not supported", ignoreCase = true) })
        // The suggested-quant picker must refuse the unsupported pool entirely.
        assertNull(ModelSupport.pickBestQuant(d.files))
    }

    @Test
    fun supportedQuantAmongMixedRepoIsPicked() {
        val d = detail(
            "test/mixed-quants",
            listOf(
                file("a-IQ4_XS.gguf", 100L),
                file("a-q4_k_m.gguf", 400L),
                file("a-q6_k.gguf", 600L),
            ),
        )
        assertEquals("a-q4_k_m.gguf", ModelSupport.pickBestQuant(d.files)!!.filename)
        val plan = ModelSupport.analyze(d)
        assertEquals(SupportLevel.SUPPORTED_LOCALLY, plan.support)
        assertEquals(listOf("a-q4_k_m.gguf"), plan.plannedFiles.map { it.filename })
    }

    @Test
    fun ggufTagWithoutWeightFilesExplainsMissing() {
        val d = detail("test/empty-gguf", listOf(file("README.md")), libraryName = "gguf", tags = listOf("gguf"))
        val plan = ModelSupport.analyze(d)
        assertEquals(ModelFormat.GGUF, plan.format)
        assertEquals(SupportLevel.NOT_SUPPORTED, plan.support)
        assertTrue(plan.plannedFiles.isEmpty())
    }

    @Test
    fun unknownArchStaysLocallySupportedAndDetectedAtLoad() {
        val d = detail("test/mistral-gguf", listOf(file("mistral-7b-q4_0.gguf", 4_000_000_000L)), ggufArch = null)
        val plan = ModelSupport.analyze(d)
        assertEquals(SupportLevel.SUPPORTED_LOCALLY, plan.support)
        assertTrue(plan.reasons.any { it.contains("detected at load time") })
    }

    // ---- Transformers-family formats ----

    @Test
    fun safetensorsRepoPlansWeightsAndCompanionsButIsNotRunnableLocally() {
        val d = detail(
            "meta-llama/Llama-2-7b-hf",
            listOf(
                file("model-00001-of-00002.safetensors", 9_000_000_000L),
                file("model-00002-of-00002.safetensors", 5_000_000_000L),
                file("model.safetensors.index.json", 50_000L),
                file("config.json", 1_000L),
                file("tokenizer.json", 1_800_000L),
                file("tokenizer.model", 500_000L),
                file("tokenizer_config.json", 2_000L),
                file("special_tokens_map.json", 800L),
                file("generation_config.json", 300L),
                file("README.md", 10_000L),
            ),
            libraryName = null,
            tags = listOf("text-generation"),
        )
        val plan = ModelSupport.analyze(d)
        assertEquals(ModelFormat.SAFETENSORS, plan.format)
        assertEquals(SupportLevel.DOWNLOADABLE_NOT_RUNNABLE, plan.support)
        assertEquals(RuntimeKind.NONE, plan.runtime)
        assertTrue(plan.isSharded)
        // Required: 2 shards + index (multi-weight repo) + config.json + tokenizer.json
        val requiredNames = plan.plannedFiles.filter { it.required }.map { it.filename.substringAfterLast('/') }.toSet()
        assertTrue("model-00001-of-00002.safetensors" in requiredNames)
        assertTrue("config.json" in requiredNames)
        assertTrue("tokenizer.json" in requiredNames)
        assertFalse("generation_config.json" in requiredNames)
        assertFalse("README.md" in plan.plannedFiles.map { it.filename })
        assertTrue(plan.reasons.any { it.contains("no bundled runtime", ignoreCase = true) || it.contains("not bundled", ignoreCase = true) })
    }

    @Test
    fun onnxRepoDetectedAndPlanned() {
        val d = detail(
            "test/onnx-model",
            listOf(
                file("model.onnx", 700_000_000L),
                file("config.json", 900L),
                file("tokenizer.json", 700_000L),
            ),
            libraryName = "onnx",
        )
        val plan = ModelSupport.analyze(d)
        assertEquals(ModelFormat.ONNX, plan.format)
        assertEquals(SupportLevel.DOWNLOADABLE_NOT_RUNNABLE, plan.support)
        assertEquals(3, plan.plannedFiles.size)
    }

    @Test
    fun tfliteAndPytorchReposDetected() {
        val t = ModelSupport.analyze(detail("test/tflite", listOf(file("model.tflite"), file("config.json"), file("tokenizer.model"))))
        assertEquals(ModelFormat.TFLITE, t.format)
        val p = ModelSupport.analyze(detail("test/pt", listOf(file("pytorch_model.bin", 400_000_000L), file("config.json"), file("tokenizer.json"))))
        assertEquals(ModelFormat.PYTORCH, p.format)
        assertEquals(SupportLevel.DOWNLOADABLE_NOT_RUNNABLE, p.support)
    }

    @Test
    fun missingCompanionsAreReportedHonestly() {
        val d = detail("test/no-tokenizer", listOf(file("model.safetensors", 1_000_000L)))
        val plan = ModelSupport.analyze(d)
        assertEquals(ModelFormat.SAFETENSORS, plan.format)
        assertTrue(plan.reasons.any { it.contains("missing required companion files") })
    }

    // ---- Mixed / unknown ----

    @Test
    fun mixedRepoPrefersGguf() {
        val d = detail(
            "test/mixed",
            listOf(
                file("model.gguf", 4_000_000_000L),
                file("model.safetensors", 8_000_000_000L),
                file("config.json"),
                file("tokenizer.json"),
            ),
            ggufArch = "llama",
        )
        val plan = ModelSupport.analyze(d)
        assertEquals(ModelFormat.GGUF, plan.format)
    }

    @Test
    fun repoWithNoRecognizedWeightsIsNotSupported() {
        val d = detail("test/docs-only", listOf(file("README.md"), file("LICENSE")))
        val plan = ModelSupport.analyze(d)
        assertEquals(ModelFormat.UNKNOWN, plan.format)
        assertEquals(SupportLevel.NOT_SUPPORTED, plan.support)
        assertNull(plan.primaryFilename)
    }

    @Test
    fun cloudCapabilityFollowsPipelineTag() {
        assertTrue(ModelSupport.analyze(detail("t/a", listOf(file("m.gguf")), pipelineTag = "text-generation")).cloudCapable)
        assertFalse(ModelSupport.analyze(detail("t/b", listOf(file("m.gguf")), pipelineTag = "fill-mask")).cloudCapable)
    }

    @Test
    fun quantPreferenceOrdering() {
        val weights = listOf(
            file("a-f16.gguf", 9L),
            file("a-q8_0.gguf", 8L),
            file("a-q4_k_m.gguf", 4L),
        )
        assertEquals("a-q4_k_m.gguf", ModelSupport.pickBestQuant(weights)!!.filename)
        val noQ4 = weights.filter { !it.filename.contains("q4_k_m") }
        assertEquals("a-q8_0.gguf", ModelSupport.pickBestQuant(noQ4)!!.filename)
        // Unsupported-only pools return null instead of an unrunnable pick.
        assertNull(ModelSupport.pickBestQuant(listOf(file("a-q2_k.gguf", 2L))))
    }

    @Test
    fun planCarriesRepoRevisionForPinnedDownloads() {
        val d = detail("test/pinned", listOf(file("model-q4_k_m.gguf")))
        val plan = ModelSupport.analyze(d)
        assertEquals("9217f5db79a29953eb74d5343926648285ec7e67", plan.revision)
    }
}
