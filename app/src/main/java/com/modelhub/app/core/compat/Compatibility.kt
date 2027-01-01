package com.modelhub.app.core.compat

/**
 * The device characteristics the compatibility engine reasons about.
 * Collected from Android APIs by the app layer (`DeviceInfoProvider`).
 */
data class DeviceProfile(
    val totalRamBytes: Long,
    val freeStorageBytes: Long,
    val cpuCores: Int,
    val abis: List<String>,
    val androidVersion: Int,
    val deviceName: String,
)

/**
 * What is known about a candidate model file before/at download time.
 * All fields except [fileSizeBytes] are optional; they sharpen the estimate
 * when known (e.g. after parsing the GGUF header).
 */
data class ModelSizeInfo(
    val fileSizeBytes: Long? = null,
    val paramCount: Long? = null,
    val blockCount: Int? = null,
    val headCountKv: Int? = null,
    val keyLength: Int? = null,
    val valueLength: Int? = null,
    val contextLength: Int? = null,
)

enum class CompatLevel(val label: String) {
    RECOMMENDED("Recommended"),
    RUNNABLE("Should run"),
    TIGHT("Tight fit"),
    TOO_LARGE("Won't fit"),
    UNKNOWN("Unknown"),
}

data class CompatibilityResult(
    val level: CompatLevel,
    /** Estimated peak RAM (weights + KV cache + runtime overhead), if computable. */
    val estimatedPeakBytes: Long?,
    /** Bytes of free disk needed to store the file (with headroom), if computable. */
    val neededStorageBytes: Long?,
    val storageOk: Boolean,
    val reasons: List<String>,
) {
    /** All reasons joined into one human-readable explanation for the UI. */
    val message: String get() = reasons.joinToString(" ")
}

/**
 * Rule-based compatibility estimate.
 *
 * Peak RAM ≈ weights (file size × 1.10) + KV cache + 384 MiB runtime overhead.
 * The KV cache estimate uses up to 2048 tokens of context (or the model's
 * full context when smaller) and falls back to 15% of the weights when the
 * architecture details are unknown.
 *
 * Verdict thresholds against total RAM:
 *  - ≤ 55% → [CompatLevel.RECOMMENDED]
 *  - ≤ 80% → [CompatLevel.RUNNABLE]
 *  - ≤ 100% → [CompatLevel.TIGHT] (may be killed under memory pressure)
 *  - > 100% → [CompatLevel.TOO_LARGE]
 */
object CompatibilityEngine {

    private const val OVERHEAD_BYTES = 384L * 1024 * 1024
    private const val WEIGHTS_FACTOR = 1.10
    private const val STORAGE_HEADROOM = 1.10
    private const val KV_FALLBACK_FRACTION = 0.15
    private const val KV_CONTEXT_CAP = 2048

    /**
     * Builds a [ModelSizeInfo] from just a file size (the pre-download case,
     * where only the Hub listing is known). The KV-cache estimate then falls
     * back to a fraction of the weights until the GGUF header is parsed.
     */
    fun sizeInfoFromFileSize(fileSizeBytes: Long?, quantizationLabel: String? = null): ModelSizeInfo =
        ModelSizeInfo(fileSizeBytes = fileSizeBytes)

    fun evaluate(device: DeviceProfile, model: ModelSizeInfo): CompatibilityResult {
        val fileSize = model.fileSizeBytes
        if (fileSize == null || fileSize <= 0L) {
            return CompatibilityResult(
                level = CompatLevel.UNKNOWN,
                estimatedPeakBytes = null,
                neededStorageBytes = null,
                storageOk = true,
                reasons = listOf("Model size is unknown, so compatibility cannot be estimated yet."),
            )
        }

        val weightsBytes = (fileSize * WEIGHTS_FACTOR).toLong()
        val kvBytes = estimateKvBytes(model, weightsBytes)
        val peak = weightsBytes + kvBytes + OVERHEAD_BYTES
        val neededStorage = (fileSize * STORAGE_HEADROOM).toLong()
        val storageOk = device.freeStorageBytes >= neededStorage

        val reasons = ArrayList<String>()
        reasons.add("Model file: ${formatBytes(fileSize)}.")
        reasons.add(
            "Estimated peak RAM: ${formatBytes(peak)} (weights ${formatBytes(weightsBytes)} + " +
                "KV cache ${formatBytes(kvBytes)} + runtime overhead ${formatBytes(OVERHEAD_BYTES)})."
        )
        if (!storageOk) {
            reasons.add(
                "Not enough free storage: needs ${formatBytes(neededStorage)}, " +
                    "only ${formatBytes(device.freeStorageBytes)} free."
            )
        }

        val ram = device.totalRamBytes
        val level = when {
            ram <= 0L -> CompatLevel.UNKNOWN
            peak <= ram * 55 / 100 -> CompatLevel.RECOMMENDED
            peak <= ram * 80 / 100 -> CompatLevel.RUNNABLE
            peak <= ram -> CompatLevel.TIGHT
            else -> CompatLevel.TOO_LARGE
        }
        if (level == CompatLevel.TOO_LARGE) {
            reasons.add(
                "Estimated peak RAM exceeds this device's total RAM (${formatBytes(ram)}). " +
                    "Choose a smaller quantization (e.g. Q4_K_M) or a smaller model."
            )
        } else if (level == CompatLevel.TIGHT) {
            reasons.add("This model will use nearly all RAM; Android may kill it under memory pressure. Close other apps first.")
        } else if (level == CompatLevel.RECOMMENDED) {
            reasons.add("Comfortably fits in this device's RAM.")
        }
        if (device.cpuCores in 1..3) {
            reasons.add("Only ${device.cpuCores} CPU core(s) detected — generation will be slow.")
        }

        return CompatibilityResult(level, peak, neededStorage, storageOk, reasons)
    }

    private fun estimateKvBytes(model: ModelSizeInfo, weightsBytes: Long): Long {
        val layers = model.blockCount
        val kvHeads = model.headCountKv
        val keyLen = model.keyLength
        if (layers == null || kvHeads == null || keyLen == null) {
            return (weightsBytes * KV_FALLBACK_FRACTION).toLong()
        }
        val valueLen = model.valueLength ?: keyLen
        val ctx = minOf(model.contextLength ?: KV_CONTEXT_CAP, KV_CONTEXT_CAP).coerceAtLeast(256)
        val perToken = (keyLen + valueLen) * kvHeads * 4L
        return perToken * layers * ctx
    }

    fun formatBytes(bytes: Long): String {
        if (bytes < 1024) return "$bytes B"
        val units = arrayOf("KiB", "MiB", "GiB", "TiB")
        var value = bytes.toDouble()
        var unit = "B"
        for (u in units) {
            value /= 1024.0
            unit = u
            if (value < 1024.0) break
        }
        return String.format("%.1f %s", value, unit)
    }

    fun formatCount(count: Long): String = when {
        count >= 1_000_000_000 -> String.format("%.1fB", count / 1e9)
        count >= 1_000_000 -> String.format("%.1fM", count / 1e6)
        count >= 1_000 -> String.format("%.1fK", count / 1e3)
        else -> count.toString()
    }
}
