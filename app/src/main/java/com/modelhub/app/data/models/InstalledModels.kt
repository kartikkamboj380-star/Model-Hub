package com.modelhub.app.data.models

import com.modelhub.app.core.gguf.GgufHeaderInfo
import com.modelhub.app.core.gguf.GgufParser
import java.io.File

/** A .gguf file found in the models directory, with its parsed header (if readable). */
data class ScannedModel(
    val file: File,
    val sizeBytes: Long,
    val header: GgufHeaderInfo?,
    /** Relative path inside the models dir (matches DownloadRecord.localRelativePath). */
    val relativePath: String,
)

/** Scans the models directory and parses GGUF headers (metadata only, no weights read). */
object InstalledModelScanner {

    fun scan(modelsDir: File): List<ScannedModel> {
        if (!modelsDir.exists()) return emptyList()
        val base = modelsDir.canonicalPath
        return modelsDir.walkTopDown()
            .filter { it.isFile && it.name.endsWith(".gguf", ignoreCase = true) }
            .map { file ->
                val header = runCatching { GgufParser.parseFile(file).headerInfo() }.getOrNull()
                ScannedModel(
                    file = file,
                    sizeBytes = file.length(),
                    header = header,
                    relativePath = file.canonicalPath.removePrefix("$base/"),
                )
            }
            .sortedByDescending { it.sizeBytes }
            .toList()
    }

    fun totalSizeBytes(models: List<ScannedModel>): Long = models.sumOf { it.sizeBytes }
}
