package com.modelhub.app.ui.library

import androidx.compose.foundation.clickable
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
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Download
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import com.modelhub.app.ui.CompatChip
import com.modelhub.app.ui.InfoPill
import com.modelhub.app.ui.ModelMonogram
import com.modelhub.app.ui.EmptyState
import com.modelhub.app.ui.ErrorState
import com.modelhub.app.ui.LoadingState

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryScreen(
    viewModel: LibraryViewModel,
    onOpenChat: (String) -> Unit,
    onBrowseModels: () -> Unit,
    onOpenDownloads: () -> Unit = {},
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    var pendingDelete by remember { mutableStateOf<LibraryModelUi?>(null) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("My models") },
                actions = {
                    IconButton(onClick = onOpenDownloads) {
                        Icon(Icons.Filled.Download, contentDescription = "Downloads")
                    }
                },
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 16.dp),
        ) {
            when {
                state.isLoading && state.models.isEmpty() -> LoadingState("Reading your library…")
                state.error != null && state.models.isEmpty() -> ErrorState(state.error!!) { viewModel.refresh() }
                state.models.isEmpty() -> EmptyState(
                    title = "No models downloaded yet",
                    message = "Download a GGUF model from Discover and it will appear here, ready to chat offline.",
                    actionLabel = "Browse models",
                    onAction = onBrowseModels,
                )
                else -> {
                    Text(
                        "${state.models.size} model(s) · ${CompatibilityEngine.formatBytes(state.totalBytes)} on this device",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 12.dp),
                    )
                    LazyColumn(
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        items(state.models, key = { it.scanned.relativePath }) { model ->
                            LibraryCard(
                                model = model,
                                onChat = { onOpenChat(model.scanned.relativePath) },
                                onDelete = { pendingDelete = model },
                            )
                        }
                        item { Spacer(Modifier.height(16.dp)) }
                    }
                }
            }
        }
    }

    pendingDelete?.let { model ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text("Delete this model?") },
            text = { Text("${model.displayName} (${CompatibilityEngine.formatBytes(model.scanned.sizeBytes)}) will be removed from this device.") },
            confirmButton = {
                TextButton(onClick = { pendingDelete = null }) { Text("Keep") }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        viewModel.delete(model)
                        pendingDelete = null
                    }
                ) { Text("Delete") }
            },
        )
    }
}

@Composable
private fun LibraryCard(
    model: LibraryModelUi,
    onChat: () -> Unit,
    onDelete: () -> Unit,
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                ModelMonogram(model.displayName, size = 48.dp)
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        model.displayName,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        model.subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                InfoPill("GGUF")
                model.scanned.header?.architecture?.let { InfoPill(it) }
                if (Regex("\\d{5}-of-\\d{5}").containsMatchIn(model.scanned.file.name)) {
                    InfoPill("Shard of multi-file weights")
                }
                model.compat?.let { result ->
                    CompatChip(result.level, result.storageOk)
                }
            }
            model.compat?.message?.let { message ->
                Text(
                    message,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(
                    onClick = onChat,
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(Icons.Filled.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                    Text("Chat")
                }
                OutlinedButton(onClick = onDelete) {
                    Icon(Icons.Filled.Delete, contentDescription = null, modifier = Modifier.size(18.dp))
                    Text("Delete")
                }
            }
        }
    }
}
