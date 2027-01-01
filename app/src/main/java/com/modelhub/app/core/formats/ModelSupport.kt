package com.modelhub.app.core.formats

import com.modelhub.app.data.hf.HfFileInfo
import com.modelhub.app.data.hf.HfModelDetail
import com.modelhub.app.data.hf.QuantLabels
import com.modelhub.app.core.gguf.QuantSupport
import com.modelhub.app.core.inference.ModelConfig

/**
 * What the model's weights are stored as, detected from the actual repo
 * file list (and API hints). Detection is honest: an UNKNOWN result means
 * the repository has no weight files this app understands.
 */
enum class ModelFormat(val label: String) {
    GGUF("GGUF"),
    SAFETENSORS("Safetensors"),
    ONNX("ONNX"),
    TFLITE("TFLite / LiteRT"),
    PYTORCH("PyTorch"),
    UNKNOWN("Unknown"),
}

/**
 * The runtime that would serve the model. [bundled] is true only for
 * runtimes that ship inside this APK and can run end-to-end on-device.
 */
enum class RuntimeKind(val label: String, val bundled: Boolean) {
    LOCAL_GGUF("Built-in GGUF runtime (llama / Qwen families)", true),
    CLOUD_API("Your own OpenAI-compatible server (optional)", false),
    NONE("No compatible runtime bundled on Android", false),
}

/**
 * The four honest support states the UI must distinguish. A model is only
 * ever marked SUPPORTED_LOCALLY when the bundled runtime can load and run
 * it end-to-end (verified for GGUF llama/qwen2/qwen3 — see tests).
 */
enum class SupportLevel(val label: String) {
    SUPPORTED_LOCALLY("Runs on this phone"),
    SUPPORTED_VIA_CLOUD("Runs via your own server"),
    DOWNLOADABLE_NOT_RUNNABLE("Downloadable, not runnable on Android"),
    NOT_SUPPORTED("Not supported"),
}

/** Role of a file inside a model repository (drives which files are required). */
enum class FileRole { WEIGHTS, TOKENIZER, CONFIG, PROJECTOR, INDEX, OTHER }

/** One file the app would download for a model, and why. */
data class PlannedFile(
    val filename: String,
    val sizeBytes: Long?,
    val sha256: String?,
    val required: Boolean,
    val role: FileRole,
)

/**
 * The complete pre-download plan for a model: which files are needed, how
 * big they are, which runtime would serve them, and whether that runtime
 * actually exists on-device or via a user-configured server.
 */
data class ModelPlan(
    val modelId: String,
    val format: ModelFormat,
    val runtime: RuntimeKind,
    val support: SupportLevel,
    /** Files this app would download, in download order. */
    val plannedFiles: List<PlannedFile>,
    /** Files in the repo that are NOT part of the plan (docs, duplicates, ...). */
    val otherFiles: List<String>,
    /** Sum of planned-file sizes (null-size files count as 0 here). */
    val totalPlanBytes: Long,
    val quantLabel: String?,
    val isSharded: Boolean,
    val shardCount: Int,
    /** GGUF architecture / repo architecture hint, when advertised. */
    val architecture: String?,
    /** Filename to open for Chat once downloaded (GGUF primary weights). */
    val primaryFilename: String?,
    /** Repo commit to pin download URLs against (null = branch "main"). */
    val revision: String? = null,
    /** The model can be served by a user-configured OpenAI-compatible endpoint. */
    val cloudCapable: Boolean,
    /** Human-readable explanation of the support decision. */
    val reasons: List<String>,
) {
    val requiredBytes: Long get() = plannedFiles.filter { it.required }.sumOf { it.sizeBytes ?: 0L }
}

/**
 * Pure analysis of a Hugging Face model repository: format detection,
 * required-file planning (including sharded weights and companion files),
 * runtime routing and honest support classification. No Android imports —
 * fully unit-testable.
 */
object ModelSupport {

    /**
     * Ordered best-first preference among SUPPORTED quants only (single source:
     * QuantSupport). Unsupported quants (IQ*, Q2_K, Q3_K) are never suggested
     * and never offered for download — the engine cannot run them.
     */
    val QUANT_PREFERENCE: List<String> get() = QuantSupport.SUPPORTED_LABELS

    /** Repos commonly mix formats; GGUF is what the bundled runtime serves best. */
    private val FORMAT_PRIORITY = listOf(ModelFormat.GGUF, ModelFormat.SAFETENSORS, ModelFormat.ONNX, ModelFormat.TFLITE, ModelFormat.PYTORCH)

    private val SHARD_REGEX = Regex("^(.*?)-(\\d{5})-of-(\\d{5})\\.gguf$", RegexOption.IGNORE_CASE)

    private val ONNX_RE = Regex("\\.onnx$", RegexOption.IGNORE_CASE)
    private val TFLITE_RE = Regex("\\.tflite$", RegexOption.IGNORE_CASE)
    private val SAFETENSORS_RE = Regex("\\.safetensors$", RegexOption.IGNORE_CASE)
    private val PYTORCH_RE = Regex("(pytorch_model.*\\.bin|\\.pt$|\\.pth$)", RegexOption.IGNORE_CASE)
    private val MMPROJ_RE = Regex("mmproj", RegexOption.IGNORE_CASE)

    private val TOKENIZER_FILES = setOf("tokenizer.json", "tokenizer.model", "tokenizer_config.json", "special_tokens_map.json")
    private val CONFIG_FILES = setOf("config.json", "generation_config.json")
    private val OPTIONAL_COMPANIONS = setOf(
        "preprocessor_config.json", "processor_config.json", "added_tokens.json",
        "chat_template.jinja", "merges.txt", "vocab.json",
    )

    /** True when the repo advertises a chat-capable model usable via an API server. */
    private fun cloudCapableOf(detail: HfModelDetail): Boolean =
        detail.pipelineTag in setOf("text-generation", "conversational") ||
            detail.tags.any { it.equals("conversational", ignoreCase = true) }

    fun detectFormat(files: List<HfFileInfo>, libraryName: String?): ModelFormat {
        val names = files.map { it.filename }
        val has = { re: Regex -> names.any { re.containsMatchIn(it) } }
        val formats = LinkedHashSet<ModelFormat>()
        if (has(Regex("\\.gguf$", RegexOption.IGNORE_CASE))) formats.add(ModelFormat.GGUF)
        if (has(SAFETENSORS_RE)) formats.add(ModelFormat.SAFETENSORS)
        if (has(ONNX_RE)) formats.add(ModelFormat.ONNX)
        if (has(TFLITE_RE)) formats.add(ModelFormat.TFLITE)
        if (has(PYTORCH_RE)) formats.add(ModelFormat.PYTORCH)
        if (formats.isEmpty()) {
            // Fall back to the repo's advertised library when no weight file exists yet,
            // so the analysis can explain exactly what is missing.
            return if (libraryName?.lowercase() == "gguf") ModelFormat.GGUF else ModelFormat.UNKNOWN
        }
        return FORMAT_PRIORITY.firstOrNull { formats.contains(it) } ?: ModelFormat.UNKNOWN
    }

    /**
     * Builds the full download/support plan for a model repository.
     *
     * GGUF repos: pick the best single-file quant (or ALL shards when
     * sharded) + optional vision projectors. Transformer repos: weights +
     * all required companion files. The support verdict never claims more
     * than the bundled runtimes can actually do.
     */
    fun analyze(detail: HfModelDetail): ModelPlan {
        val format = detectFormat(detail.files, detail.libraryName)
        return when (format) {
            ModelFormat.GGUF -> analyzeGguf(detail)
            ModelFormat.SAFETENSORS, ModelFormat.ONNX, ModelFormat.TFLITE, ModelFormat.PYTORCH ->
                analyzeCompanionWeights(detail, format)
            ModelFormat.UNKNOWN -> ModelPlan(
                modelId = detail.id,
                format = ModelFormat.UNKNOWN,
                runtime = RuntimeKind.NONE,
                support = SupportLevel.NOT_SUPPORTED,
                plannedFiles = emptyList(),
                otherFiles = detail.files.map { it.filename },
                totalPlanBytes = 0L,
                quantLabel = null,
                isSharded = false,
                shardCount = 0,
                architecture = detail.ggufArchitecture,
                primaryFilename = null,
                revision = detail.repoSha,
                cloudCapable = cloudCapableOf(detail),
                reasons = listOf(
                    "This repository does not contain weight files this app can identify " +
                        "(no GGUF, Safetensors, ONNX, TFLite or PyTorch weights were found)."
                ),
            )
        }
    }

    // ---- GGUF ----

    private fun analyzeGguf(detail: HfModelDetail): ModelPlan {
        val reasons = ArrayList<String>()
        val weights = detail.files.filter { it.isGguf && !MMPROJ_RE.containsMatchIn(it.filename) }
        val projectors = detail.files.filter { it.isGguf && MMPROJ_RE.containsMatchIn(it.filename) }

        if (weights.isEmpty()) {
            return ModelPlan(
                modelId = detail.id,
                format = ModelFormat.GGUF,
                runtime = RuntimeKind.NONE,
                support = SupportLevel.NOT_SUPPORTED,
                plannedFiles = emptyList(),
                otherFiles = detail.files.map { it.filename },
                totalPlanBytes = 0L,
                quantLabel = null,
                isSharded = false,
                shardCount = 0,
                architecture = detail.ggufArchitecture,
                primaryFilename = null,
                revision = detail.repoSha,
                cloudCapable = cloudCapableOf(detail),
                reasons = listOf("The repository is tagged GGUF but contains no .gguf weight files yet."),
            )
        }

        val selection = selectGgufWeights(weights)
        val isSharded = selection.sharded
        val plannedWeights = selection.files
        val quantLabel = selection.quantLabel
        val quantSupported = !isSharded && quantLabel != null && QuantSupport.isSupported(quantLabel)

        val planned = ArrayList<PlannedFile>()
        plannedWeights.sortedBy { it.filename }.forEach {
            planned.add(PlannedFile(it.filename, it.sizeBytes, it.sha256, required = true, role = FileRole.WEIGHTS))
        }
        if (planned.isEmpty() && !isSharded) {
            // No runnable quant: nothing is downloadable (brief §10/§11).
        }

        val otherFiles = detail.files.map { it.filename }.toSet() - planned.map { it.filename }.toSet()

        val arch = detail.ggufArchitecture
        val archSupported = arch == null || arch.lowercase() in ModelConfig.SUPPORTED_ARCHITECTURES
        val runtime = RuntimeKind.LOCAL_GGUF
        // One support list decides everything (brief §10): a version is offered
        // only when architecture AND quantization AND single-file shape are all
        // supported by the loader. Anything else is "Not supported" and the UI
        // shows the reason with NO Download button.
        val support = when {
            !archSupported -> SupportLevel.NOT_SUPPORTED
            isSharded -> SupportLevel.NOT_SUPPORTED
            !quantSupported -> SupportLevel.NOT_SUPPORTED
            else -> SupportLevel.SUPPORTED_LOCALLY
        }

        reasons.add("Weights are GGUF (llama.cpp format).")
        if (isSharded) {
            reasons.add(
                "Weights are split across ${weights.size} shard files; the built-in runtime loads a single .gguf file, so split models are not supported yet."
            )
        }
        if (arch != null && !archSupported) {
            reasons.add(
                "Architecture '$arch' is not supported (supported: ${ModelConfig.SUPPORTED_ARCHITECTURES.sorted().joinToString(", ")})."
            )
        }
        if (!quantSupported && !isSharded) {
            reasons.add(
                "Quantization ${quantLabel ?: "?"} is not supported by the built-in engine. Supported: " +
                    QuantSupport.SUPPORTED_LABELS.joinToString(", ") + "."
            )
        }
        if (archSupported && quantSupported && !isSharded) {
            reasons.add("Architecture ${arch ?: "(detected at load time)"} and quantization $quantLabel run on this phone via the built-in engine.")
        }
        if (projectors.isNotEmpty()) {
            reasons.add("Vision projector (mmproj) files are not chat models and are not offered for chat.")
        }

        return ModelPlan(
            modelId = detail.id,
            format = ModelFormat.GGUF,
            runtime = runtime,
            support = support,
            plannedFiles = if (support == SupportLevel.SUPPORTED_LOCALLY) planned else emptyList(),
            otherFiles = otherFiles.toList(),
            totalPlanBytes = planned.sumOf { it.sizeBytes ?: 0L },
            quantLabel = quantLabel,
            isSharded = isSharded,
            shardCount = selection.shardCount,
            architecture = arch,
            primaryFilename = if (support == SupportLevel.SUPPORTED_LOCALLY) plannedWeights.firstOrNull()?.filename else null,
            revision = detail.repoSha,
            cloudCapable = cloudCapableOf(detail),
            reasons = reasons,
        )
    }

    private data class GgufSelection(val files: List<HfFileInfo>, val quantLabel: String?, val sharded: Boolean, val shardCount: Int = 1)

    /** Multi-shard groups win (all shards are one model); otherwise best single quant. */
    private fun selectGgufWeights(weights: List<HfFileInfo>): GgufSelection {
        val groups = LinkedHashMap<String, MutableList<HfFileInfo>>()
        val singles = ArrayList<HfFileInfo>()
        for (f in weights) {
            val m = SHARD_REGEX.matchEntire(f.filename)
            if (m == null) {
                singles.add(f)
                continue
            }
            groups.getOrPut(m.groupValues[1]) { mutableListOf() }.add(f)
        }
        val multi = groups.entries.filter { it.value.size > 1 }.maxByOrNull { it.value.size }
        return if (multi != null) {
            GgufSelection(emptyList(), QuantLabels.fromFilename(multi.key), true, multi.value.size)
        } else {
            val pool = singles.ifEmpty { groups.values.flatten() }
            val pick = pickBestQuant(pool)
            if (pick == null) GgufSelection(emptyList(), pool.firstOrNull()?.quantLabel, false, 1)
            else GgufSelection(listOf(pick), pick.quantLabel, false, 1)
        }
    }

    /**
     * Deterministic best-quant pick among SUPPORTED quants; null when the repo
     * only offers quants this engine cannot run (=> no download is offered).
     */
    fun pickBestQuant(weights: List<HfFileInfo>): HfFileInfo? {
        val pool = weights.filter { QuantSupport.isSupported(it.quantLabel) }
        if (pool.isEmpty()) return null
        return pool.minWithOrNull(
            compareBy(
                { f -> f.quantLabel?.let { QuantSupport.preferenceIndex(it) } ?: QuantSupport.SUPPORTED_LABELS.size },
                { f -> f.sizeBytes ?: Long.MAX_VALUE },
                { f -> f.filename },
            )
        )
    }

    // ---- Transformers-family formats (Safetensors / ONNX / TFLite / PyTorch) ----

    private fun analyzeCompanionWeights(detail: HfModelDetail, format: ModelFormat): ModelPlan {
        val reasons = ArrayList<String>()
        val weights = detail.files.filter { isWeightFile(it.filename, format) }
        val indexFiles = detail.files.filter {
            Regex("\\.index\\.json$", RegexOption.IGNORE_CASE).containsMatchIn(it.filename)
        }

        val planned = ArrayList<PlannedFile>()
        weights.sortedBy { it.filename }.forEach {
            planned.add(PlannedFile(it.filename, it.sizeBytes, it.sha256, required = true, role = FileRole.WEIGHTS))
        }
        indexFiles.forEach {
            planned.add(PlannedFile(it.filename, it.sizeBytes, it.sha256, required = weights.size > 1, role = FileRole.INDEX))
        }
        detail.files.forEach { f ->
            val name = f.filename.substringAfterLast('/')
            val role = when {
                name in TOKENIZER_FILES -> FileRole.TOKENIZER
                name in CONFIG_FILES -> FileRole.CONFIG
                name in OPTIONAL_COMPANIONS -> FileRole.CONFIG
                else -> null
            }
            if (role != null) {
                val required = role == FileRole.CONFIG && name == "config.json" ||
                    role == FileRole.TOKENIZER && (name == "tokenizer.json" || name == "tokenizer.model")
                planned.add(PlannedFile(f.filename, f.sizeBytes, f.sha256, required = required, role = role))
            }
        }

        val plannedNames = planned.map { it.filename }.toSet()
        val otherFiles = detail.files.map { it.filename }.filter { it !in plannedNames }

        // Companion presence decides whether the download would even be usable.
        val hasTokenizer = planned.any { it.role == FileRole.TOKENIZER && it.required }
        val hasConfig = planned.any { it.role == FileRole.CONFIG && it.filename.substringAfterLast('/') == "config.json" }
        val usableBundle = hasTokenizer && hasConfig

        if (!usableBundle) {
            reasons.add(
                "This repository is missing required companion files " +
                    (if (!hasConfig) "(config.json) " else "" ) +
                    (if (!hasTokenizer) "(tokenizer.json / tokenizer.model)" else "") +
                    " — the app will not pretend a download would be usable."
            )
        }

        reasons.add(when (format) {
            ModelFormat.SAFETENSORS -> "Weights are Transformers Safetensors. Android has no bundled runtime for them in this build."
            ModelFormat.ONNX -> "Weights are ONNX. The ONNX Runtime is not bundled in this build, so files can be downloaded but not executed on-device."
            ModelFormat.TFLITE -> "Weights are TFLite/LiteRT. No LiteRT inference pipeline is bundled in this build."
            else -> "Weights are PyTorch (.pt/.pth/.bin). They cannot be executed on Android by this app."
        })

        return ModelPlan(
            modelId = detail.id,
            format = format,
            runtime = RuntimeKind.NONE,
            support = SupportLevel.DOWNLOADABLE_NOT_RUNNABLE,
            plannedFiles = planned,
            otherFiles = otherFiles,
            totalPlanBytes = planned.sumOf { it.sizeBytes ?: 0L },
            quantLabel = null,
            isSharded = weights.size > 1,
            shardCount = weights.size,
            architecture = null,
            primaryFilename = null,
            revision = detail.repoSha,
            cloudCapable = cloudCapableOf(detail),
            reasons = reasons,
        )
    }

    private fun isWeightFile(filename: String, format: ModelFormat): Boolean = when (format) {
        ModelFormat.SAFETENSORS -> SAFETENSORS_RE.containsMatchIn(filename)
        ModelFormat.ONNX -> ONNX_RE.containsMatchIn(filename) || Regex("\\.onnx_data$", RegexOption.IGNORE_CASE).containsMatchIn(filename)
        ModelFormat.TFLITE -> TFLITE_RE.containsMatchIn(filename)
        ModelFormat.PYTORCH -> PYTORCH_RE.containsMatchIn(filename)
        else -> false
    }
}
