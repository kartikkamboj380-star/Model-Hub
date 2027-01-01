package com.modelhub.app.ui.downloads

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.modelhub.app.core.compat.CompatibilityEngine
import com.modelhub.app.data.download.DownloadRecord
import com.modelhub.app.data.download.DownloadStatus
import com.modelhub.app.ui.EmptyState

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DownloadsScreen(
    viewModel: DownloadsViewModel,
    onBrowseModels: () -> Unit,
    onOpenChat: (String) -> Unit,
) {
    val records by viewModel.records.collectAsStateWithLifecycle()
    var pendingDelete by remember { mutableStateOf<DownloadRecord?>(null) }

    Scaffold(
        topBar = { TopAppBar(title = { Text("Downloads") }) }
    ) { padding ->
        if (records.isEmpty()) {
            EmptyState(
                title = "No downloads yet",
                message = "Models you download will show up here with resumable progress. You can pause, resume, or delete them at any time.",
                actionLabel = "Browse models",
                onAction = onBrowseModels,
            )
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                item { Spacer(Modifier.height(4.dp)) }
                items(records, key = { it.id }) { record ->
                    DownloadCard(
                        record = record,
                        onPause = { viewModel.pause(record.id) },
                        onResume = { viewModel.resume(record.id) },
                        onDelete = { pendingDelete = record },
                        onChat = { onOpenChat(record.localRelativePath) },
                    )
                }
                item { Spacer(Modifier.height(16.dp)) }
            }
        }
    }

    pendingDelete?.let { record ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text("Delete this download?") },
            text = { Text("${record.filename} and any partial data will be removed from this device.") },
            confirmButton = {
                TextButton(onClick = { pendingDelete = null }) { Text("Keep") }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        viewModel.delete(record.id)
                        pendingDelete = null
                    }
                ) { Text("Delete") }
            },
        )
    }
}

@Composable
private fun DownloadCard(
    record: DownloadRecord,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onDelete: () -> Unit,
    onChat: () -> Unit,
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        record.filename,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        record.modelId,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                IconButton(onClick = onDelete) {
                    Icon(Icons.Filled.Delete, contentDescription = "Delete download")
                }
            }

            val downloadedText = CompatibilityEngine.formatBytes(record.downloadedBytes)
            val totalText = if (record.totalBytes > 0) CompatibilityEngine.formatBytes(record.totalBytes) else "unknown size"
            val percent = (record.progressFraction * 100).toInt()

            when (record.status) {
                DownloadStatus.QUEUED -> {
                    Text("Queued — waiting to start…", style = MaterialTheme.typography.bodyMedium)
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
                DownloadStatus.RUNNING -> {
                    LinearProgressIndicator(
                        progress = { record.progressFraction },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text(
                        "$percent% · $downloadedText of $totalText",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                DownloadStatus.PAUSED -> {
                    Text(
                        "Paused · $downloadedText of $totalText downloaded",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    LinearProgressIndicator(
                        progress = { record.progressFraction },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                DownloadStatus.FAILED -> {
                    Text(
                        record.errorMessage ?: "Download failed",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                    )
                    Text(
                        "$downloadedText of $totalText downloaded (partial data kept for resume)",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                DownloadStatus.COMPLETED -> {
                    Text(
                        "Completed · ${CompatibilityEngine.formatBytes(record.totalBytes.coerceAtLeast(record.downloadedBytes))}",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                when (record.status) {
                    DownloadStatus.RUNNING, DownloadStatus.QUEUED -> {
                        OutlinedButton(onClick = onPause, modifier = Modifier.weight(1f)) {
                            Icon(Icons.Filled.Pause, contentDescription = null, modifier = Modifier.size(18.dp))
                            Text("Pause")
                        }
                    }
                    DownloadStatus.PAUSED -> {
                        Button(onClick = onResume, modifier = Modifier.weight(1f)) {
                            Icon(Icons.Filled.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                            Text("Resume")
                        }
                    }
                    DownloadStatus.FAILED -> {
                        Button(onClick = onResume, modifier = Modifier.weight(1f)) {
                            Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                            Text("Retry")
                        }
                    }
                    DownloadStatus.COMPLETED -> {
                        Button(onClick = onChat, modifier = Modifier.weight(1f)) {
                            Icon(Icons.Filled.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                            Text("Chat")
                        }
                    }
                }
            }
        }
    }
}
