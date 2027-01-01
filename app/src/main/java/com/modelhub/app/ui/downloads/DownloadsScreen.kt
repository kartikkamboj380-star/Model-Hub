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
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.modelhub.app.core.compat.CompatibilityEngine
import com.modelhub.app.data.download.DownloadRecord
import com.modelhub.app.data.download.DownloadStatus
import com.modelhub.app.ui.EmptyState
import com.modelhub.app.ui.InlineError
import com.modelhub.app.ui.ModelMonogram
import com.modelhub.app.ui.PremiumProgress

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DownloadsScreen(
    viewModel: DownloadsViewModel,
    onBrowseModels: () -> Unit,
    onOpenChat: (String) -> Unit,
) {
    val records by viewModel.records.collectAsStateWithLifecycle()
    val groups = viewModel.groups(records)
    var pendingDeleteGroupId by remember { mutableStateOf<String?>(null) }
    var pendingDeleteTitle by remember { mutableStateOf("") }

    Scaffold(
        topBar = { TopAppBar(title = { Text("Downloads") }) }
    ) { padding ->
        if (groups.isEmpty()) {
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
                items(groups, key = { it.groupId ?: it.modelId + "-" + it.records.first().id }) { group ->
                    DownloadGroupCard(
                        group = group,
                        onPause = { viewModel.pauseGroup(group.groupId) },
                        onResume = { viewModel.resumeGroup(group.groupId) },
                        onDelete = {
                            pendingDeleteGroupId = group.groupId
                            pendingDeleteTitle = group.displayName
                        },
                        onChat = { path -> onOpenChat(path) },
                    )
                }
                item { Spacer(Modifier.height(16.dp)) }
            }
        }
    }

    if (pendingDeleteGroupId != null) {
        AlertDialog(
            onDismissRequest = { pendingDeleteGroupId = null },
            title = { Text("Delete this download?") },
            text = { Text("$pendingDeleteTitle and its files/partial data will be removed from this device.") },
            confirmButton = {
                TextButton(onClick = { pendingDeleteGroupId = null }) { Text("Keep") }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        viewModel.deleteGroup(pendingDeleteGroupId)
                        pendingDeleteGroupId = null
                    }
                ) { Text("Delete") }
            },
        )
    }
}

@Composable
private fun DownloadGroupCard(
    group: com.modelhub.app.ui.downloads.DownloadGroupUi,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onDelete: () -> Unit,
    onChat: (String) -> Unit,
) {
    val state = group.state
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                ModelMonogram(group.modelId, size = 44.dp)
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        group.displayName,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        when (state.status) {
                            DownloadStatus.RUNNING -> "Downloading · ${state.filesCompleted}/${state.filesTotal} files"
                            DownloadStatus.QUEUED -> "Queued · ${state.filesTotal} files"
                            DownloadStatus.PAUSED -> "Paused · ${state.filesCompleted}/${state.filesTotal} files"
                            DownloadStatus.FAILED -> "Failed"
                            DownloadStatus.COMPLETED ->
                                if (state.filesTotal > 1) "Completed · ${state.filesTotal} files" else "Completed"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = when (state.status) {
                            DownloadStatus.FAILED -> MaterialTheme.colorScheme.error
                            DownloadStatus.COMPLETED -> MaterialTheme.colorScheme.primary
                            else -> MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    )
                }
                when (state.status) {
                    DownloadStatus.RUNNING, DownloadStatus.QUEUED -> IconButton(onClick = onPause) {
                        Icon(Icons.Filled.Pause, contentDescription = "Pause")
                    }
                    DownloadStatus.PAUSED -> IconButton(onClick = onResume) {
                        Icon(Icons.Filled.PlayArrow, contentDescription = "Resume")
                    }
                    DownloadStatus.FAILED -> IconButton(onClick = onResume) {
                        Icon(Icons.Filled.Refresh, contentDescription = "Retry")
                    }
                    DownloadStatus.COMPLETED -> IconButton(onClick = onDelete) {
                        Icon(Icons.Filled.Delete, contentDescription = "Delete")
                    }
                }
            }

            PremiumProgress(state.fraction, modifier = Modifier.fillMaxWidth())
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    CompatibilityEngine.formatBytes(state.downloadedBytes) +
                        (if (state.totalBytes > 0) " of ${CompatibilityEngine.formatBytes(state.totalBytes)}" else ""),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                if (state.totalBytes > 0) {
                    Text(
                        "${(state.fraction * 100).toInt()}%",
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }

            state.errorMessage?.let { InlineError(it) }

            // Files: show non-completed ones with per-file progress; chat opens the primary single-file GGUF.
            val primaryCompleted = group.records.firstOrNull { it.status == DownloadStatus.COMPLETED && it.filename.endsWith(".gguf", true) && !it.filename.contains("mmproj", true) }
            val active = group.records.filter { it.status != DownloadStatus.COMPLETED }
            if (active.isNotEmpty()) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.2f))
                active.take(4).forEach { record ->
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                record.filename.substringAfterLast('/'),
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.weight(1f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                when (record.status) {
                                    DownloadStatus.FAILED -> "Failed"
                                    DownloadStatus.PAUSED -> "Paused"
                                    DownloadStatus.QUEUED -> "Queued"
                                    DownloadStatus.RUNNING ->
                                        CompatibilityEngine.formatBytes(record.downloadedBytes) + " / " +
                                            CompatibilityEngine.formatBytes(record.totalBytes)
                                    else -> ""
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        PremiumProgress(record.progressFraction, modifier = Modifier.fillMaxWidth())
                    }
                }
                if (active.size > 4) {
                    Text(
                        "…and ${active.size - 4} more file(s)",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else if (primaryCompleted != null) {
                Button(onClick = { onChat(primaryCompleted.localRelativePath) }, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Filled.PlayArrow, contentDescription = null)
                    Text("Open in chat")
                }
            }
        }
    }
}
