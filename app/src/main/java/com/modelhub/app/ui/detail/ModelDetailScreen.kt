package com.modelhub.app.ui.detail

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.modelhub.app.core.compat.CompatibilityEngine
import com.modelhub.app.data.download.DownloadStatus
import com.modelhub.app.data.hf.HfFileInfo
import com.modelhub.app.di.AppContainer
import com.modelhub.app.ui.CompatChip
import com.modelhub.app.ui.ModelMonogram
import com.modelhub.app.ui.ErrorState
import com.modelhub.app.ui.LoadingState

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ModelDetailScreen(
    viewModel: ModelDetailViewModel,
    container: AppContainer,
    onBack: () -> Unit,
    onOpenChat: (String) -> Unit,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val records by viewModel.records.collectAsStateWithLifecycle()

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(state.detail?.id ?: state.modelId) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            when {
                state.isLoading -> LoadingState("Loading model details…")
                state.error != null -> ErrorState(state.error!!) { viewModel.load() }
                state.detail != null -> {
                    val detail = state.detail!!
                    val device = remember(detail.id) { container.deviceProfile() }
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState())
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        if (detail.gated) {
                            Card(
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(
                                    text = "This is a gated repository. You may need to accept the license on Hugging Face " +
                                        "and add an access token in Settings → Hugging Face token before downloading.",
                                    modifier = Modifier.padding(12.dp),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.error,
                                )
                            }
                        }

                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(14.dp),
                        ) {
                            ModelMonogram(detail.id, size = 60.dp)
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    detail.id.substringAfter('/'),
                                    style = MaterialTheme.typography.titleLarge,
                                    fontWeight = FontWeight.Bold,
                                )
                                Text(
                                    detail.id,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }

                        val meta = ArrayList<String>()
                        detail.license?.let { meta.add("License: $it") }
                        detail.ggufArchitecture?.let { meta.add("Architecture: $it") }
                        detail.ggufContextLength?.let { meta.add("Context: ${formatCount(it)} tokens") }
                        detail.pipelineTag?.let { meta.add("Task: $it") }
                        meta.add("Downloads: ${formatCount(detail.downloads)} · Likes: ${formatCount(detail.likes)}")
                        Text(
                            meta.joinToString("\n"),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )

                        state.actionError?.let { error ->
                            Card(modifier = Modifier.fillMaxWidth()) {
                                Text(
                                    error,
                                    modifier = Modifier.padding(12.dp),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.error,
                                )
                            }
                            TextButton(onClick = { viewModel.clearActionError() }) { Text("Dismiss") }
                        }

                        Text("Files", style = MaterialTheme.typography.titleLarge)
                        if (detail.ggufFiles.isEmpty()) {
                            Text(
                                "This repository has no .gguf files. Model Hub can only run GGUF models " +
                                    "(llama.cpp format). Browse the repository on Hugging Face for other formats.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        } else {
                            detail.ggufFiles.forEach { file ->
                                val record = records.firstOrNull {
                                    it.modelId == detail.id && it.filename == file.filename
                                }
                                val sizeInfo = CompatibilityEngine.sizeInfoFromFileSize(
                                    fileSizeBytes = file.sizeBytes,
                                    quantizationLabel = file.quantLabel,
                                )
                                val assessment = CompatibilityEngine.evaluate(device, sizeInfo)
                                FileRow(
                                    file = file,
                                    assessment = assessment,
                                    recordStatus = record?.status,
                                    progress = record?.progressFraction ?: 0f,
                                    localRelativePath = record?.localRelativePath,
                                    onDownload = { viewModel.download(file) },
                                    onChat = { record?.localRelativePath?.let(onOpenChat) },
                                )
                            }
                        }

                        Spacer(Modifier.height(24.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun FileRow(
    file: HfFileInfo,
    assessment: com.modelhub.app.core.compat.CompatibilityResult,
    recordStatus: DownloadStatus?,
    progress: Float,
    localRelativePath: String?,
    onDownload: () -> Unit,
    onChat: () -> Unit,
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(file.filename, style = MaterialTheme.typography.titleSmall)
                    Text(
                        buildString {
                            append(CompatibilityEngine.formatBytes(file.sizeBytes ?: 0L))
                            file.quantLabel?.let { append(" · $it") }
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                CompatChip(assessment.level, assessment.storageOk)
            }

            Text(
                assessment.message,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            when (recordStatus) {
                null, DownloadStatus.FAILED -> {
                    Button(onClick = onDownload, modifier = Modifier.fillMaxWidth()) {
                        Icon(Icons.Filled.Download, contentDescription = null)
                        Text(if (recordStatus == DownloadStatus.FAILED) "Retry download" else "Download")
                    }
                }
                DownloadStatus.COMPLETED -> {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Button(
                            onClick = onChat,
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(Icons.Filled.PlayArrow, contentDescription = null)
                            Text("Chat")
                        }
                        OutlinedButton(onClick = onDownload) {
                            Icon(Icons.Filled.Check, contentDescription = null)
                            Text("Downloaded")
                        }
                    }
                }
                else -> {
                    LinearProgressIndicator(
                        progress = { progress },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text(
                        "${(progress * 100).toInt()}% downloaded",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

private fun formatCount(value: Long): String {
    val grouped = StringBuilder()
    val digits = value.toString()
    for ((i, c) in digits.withIndex()) {
        if (i > 0 && (digits.length - i) % 3 == 0) grouped.append(',')
        grouped.append(c)
    }
    return grouped.toString()
}
