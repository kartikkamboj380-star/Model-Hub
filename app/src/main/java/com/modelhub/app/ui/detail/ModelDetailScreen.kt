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
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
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
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.modelhub.app.core.compat.CompatibilityEngine
import com.modelhub.app.ui.components.FitBarFull
import com.modelhub.app.core.formats.FileRole
import com.modelhub.app.core.formats.ModelPlan
import com.modelhub.app.core.formats.SupportLevel
import com.modelhub.app.data.download.DownloadRecord
import com.modelhub.app.data.download.DownloadStatus
import com.modelhub.app.data.download.GroupProgress
import com.modelhub.app.data.hf.HfFileInfo
import com.modelhub.app.di.AppContainer
import com.modelhub.app.ui.InlineError
import com.modelhub.app.ui.InfoPill
import com.modelhub.app.ui.ModelMonogram
import com.modelhub.app.ui.PremiumProgress
import com.modelhub.app.ui.ErrorState
import com.modelhub.app.ui.LoadingState
import com.modelhub.app.ui.SupportBadge

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ModelDetailScreen(
    viewModel: ModelDetailViewModel,
    container: AppContainer,
    onBack: () -> Unit,
    onOpenChat: (String) -> Unit,
    onOpenCloudChat: (String) -> Unit,
    onOpenSettings: () -> Unit,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val records by viewModel.records.collectAsStateWithLifecycle()

    var confirmNonRunnable by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(state.detail?.id?.substringAfter('/') ?: state.modelId) },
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
                state.detail != null && state.plan != null -> {
                    val detail = state.detail!!
                    val plan = state.plan!!
                    val groupState = records
                        .filter { it.modelId == detail.id && it.groupId != null }
                        .let { GroupProgress.aggregate(it) }

                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState())
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        // ---- Hero ----
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(14.dp),
                        ) {
                            ModelMonogram(detail.id, size = 60.dp)
                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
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

                        SupportBadge(plan.support)

                        // ---- Info pills ----
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            InfoPill(plan.format.label)
                            plan.quantLabel?.let { InfoPill(it) }
                            detail.license?.let { InfoPill("License: $it") }
                        }
                        Text(
                            buildList {
                                detail.pipelineTag?.let { add("Task: $it") }
                                detail.ggufArchitecture?.let { add("Architecture: $it") }
                                detail.ggufContextLength?.let { add("Context: ${formatCount(it)} tokens") }
                                add("${formatCount(detail.downloads)} downloads · ${formatCount(detail.likes)} likes")
                                detail.lastModified?.let { add("Updated: ${it.take(10)}") }
                            }.joinToString("  ·  "),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )

                        if (detail.gated) {
                            Card(modifier = Modifier.fillMaxWidth()) {
                                Text(
                                    text = "This is a gated repository. You may need to accept the license on Hugging Face " +
                                        "and add an access token in Settings → Hugging Face token before downloading.",
                                    modifier = Modifier.padding(12.dp),
                                    style = MaterialTheme.typography.bodyMedium,
                                )
                            }
                        }

                        // ---- Why: the plan's honest reasons ----
                        Card(modifier = Modifier.fillMaxWidth()) {
                            Column(
                                modifier = Modifier.padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Text("Why this verdict", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                                plan.reasons.forEach {
                                    Text(
                                        "•  $it",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }

                        // ---- Device fit (GGUF only, real estimate) ----
                        state.compat?.let { assessment ->
                            Card(modifier = Modifier.fillMaxWidth()) {
                                Column(
                                    modifier = Modifier.padding(14.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    FitBarFull(
                                        estimatedPeakBytes = assessment.estimatedPeakBytes,
                                        deviceRamBytes = state.device?.totalRamBytes ?: 0L,
                                    )
                                    Text(
                                        assessment.message,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    state.device?.let { device ->
                                        Text(
                                            "Your phone: ${device.deviceName} · " +
                                                "${CompatibilityEngine.formatBytes(device.totalRamBytes)} RAM · " +
                                                "${CompatibilityEngine.formatBytes(device.freeStorageBytes)} free",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                            }
                        }

                        state.actionError?.let { error ->
                            InlineError(error, onDismiss = { viewModel.clearActionError() })
                        }

                        // ---- Primary action panel ----
                        when (groupState?.status) {
                            DownloadStatus.QUEUED, DownloadStatus.RUNNING -> {
                                DownloadProgressCard(
                                    groupState = groupState,
                                    records = records.filter { it.modelId == detail.id && it.groupId != null },
                                    onPause = { viewModel.pauseModelDownload() },
                                )
                            }
                            DownloadStatus.PAUSED -> {
                                DownloadProgressCard(
                                    groupState = groupState,
                                    records = records.filter { it.modelId == detail.id && it.groupId != null },
                                    onPause = null,
                                    onResume = { viewModel.resumeModelDownload() },
                                )
                            }
                            DownloadStatus.FAILED -> {
                                DownloadProgressCard(
                                    groupState = groupState,
                                    records = records.filter { it.modelId == detail.id && it.groupId != null },
                                    onPause = null,
                                    onResume = null,
                                    onRetry = { viewModel.resumeModelDownload() },
                                )
                            }
                            DownloadStatus.COMPLETED -> Unit
                            null -> {
                                // Brief §10/§11: supported versions download directly
                                // (with a confirm when they barely fit); versions the
                                // engine cannot run get NO download button at all.
                                when (plan.support) {
                                    SupportLevel.SUPPORTED_LOCALLY -> {
                                        val tooBig = state.compat?.level == com.modelhub.app.core.compat.CompatLevel.TOO_LARGE
                                        Button(
                                            onClick = {
                                                confirmNonRunnable = true
                                            },
                                            modifier = Modifier.fillMaxWidth(),
                                        ) {
                                            Icon(Icons.Filled.Download, contentDescription = null)
                                            Text(
                                                if (tooBig) {
                                                    "Download anyway · ~${CompatibilityEngine.formatBytes(plan.requiredBytes)} (won't fit well)"
                                                } else {
                                                    "Download model · ~${CompatibilityEngine.formatBytes(plan.requiredBytes)}"
                                                }
                                            )
                                        }
                                    }
                                    else -> {
                                        Card(modifier = Modifier.fillMaxWidth()) {
                                            Column(
                                                modifier = Modifier.padding(14.dp),
                                                verticalArrangement = Arrangement.spacedBy(6.dp),
                                            ) {
                                                Text(
                                                    "This model isn't supported",
                                                    style = MaterialTheme.typography.titleSmall,
                                                    fontWeight = FontWeight.SemiBold,
                                                    color = MaterialTheme.colorScheme.error,
                                                )
                                                plan.reasons.forEach {
                                                    Text(
                                                        "•  $it",
                                                        style = MaterialTheme.typography.bodySmall,
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    )
                                                }
                                                TextButton(onClick = onBack) { Text("Find a supported model") }
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        // ---- Downloaded: run it / manage it ----
                        if (groupState?.status == DownloadStatus.COMPLETED) {
                            val chatPath = viewModel.chatPath()
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                if (chatPath != null) {
                                    Button(onClick = { onOpenChat(chatPath) }, modifier = Modifier.weight(1f)) {
                                        Icon(Icons.Filled.PlayArrow, contentDescription = null)
                                        Text("Chat")
                                    }
                                }
                                OutlinedButton(onClick = { viewModel.deleteModelDownload() }) {
                                    Icon(Icons.Filled.Delete, contentDescription = null)
                                    Text("Delete")
                                }
                            }
                        }

                        // ---- Cloud route (real, user-configured server) ----
                        if (plan.cloudCapable && plan.support != SupportLevel.SUPPORTED_LOCALLY) {
                            val endpoint = state.endpoint
                            Card(modifier = Modifier.fillMaxWidth()) {
                                Column(
                                    modifier = Modifier.padding(14.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                        Icon(Icons.Filled.Cloud, contentDescription = null, tint = MaterialTheme.colorScheme.secondary)
                                        Column {
                                            Text("Use via your own server", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                                            Text(
                                                if (endpoint != null) {
                                                    "Runs on ${endpoint.baseUrl} — your messages leave this phone."
                                                } else {
                                                    "Configure an OpenAI-compatible server in Settings to chat with this model in the cloud."
                                                },
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                    }
                                    if (endpoint != null) {
                                        Button(onClick = { onOpenCloudChat(detail.id) }, modifier = Modifier.fillMaxWidth()) {
                                            Icon(Icons.Filled.PlayArrow, contentDescription = null)
                                            Text("Chat via server")
                                        }
                                    } else {
                                        OutlinedButton(onClick = onOpenSettings, modifier = Modifier.fillMaxWidth()) {
                                            Text("Set up a server in Settings")
                                        }
                                    }
                                }
                            }
                        }

                        // ---- What will be downloaded ----
                        Card(modifier = Modifier.fillMaxWidth()) {
                            Column(
                                modifier = Modifier.padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(
                                    "What will be downloaded",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Text(
                                    "${plan.plannedFiles.count { it.required }} required file(s) · " +
                                        "~${CompatibilityEngine.formatBytes(plan.requiredBytes)} total" +
                                        (if (plan.isSharded) " · ${plan.shardCount} shards" else ""),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                plan.plannedFiles.forEach { pf ->
                                    val record = records.firstOrNull {
                                        it.modelId == detail.id && it.filename == pf.filename
                                    }
                                    PlannedFileRow(pf, record)
                                }
                                if (plan.otherFiles.isNotEmpty()) {
                                    Text(
                                        "The repository also contains ${plan.otherFiles.size} other file(s) (docs, duplicates) that this app does not need.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }

                        // ---- Variants (single-file GGUF repos) ----
                        if (!plan.isSharded && detail.ggufFiles.size > 1) {
                            Text("All GGUF variants", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                            detail.ggufFiles.forEach { file ->
                                val record = records.firstOrNull {
                                    it.modelId == detail.id && it.filename == file.filename
                                }
                                VariantRow(
                                    file = file,
                                    recordStatus = record?.status,
                                    progress = record?.progressFraction ?: 0f,
                                    onDownload = { viewModel.download(file) },
                                )
                            }
                        }

                        Spacer(Modifier.height(24.dp))
                    }
                }
            }
        }
    }

    if (confirmNonRunnable) {
        DownloadConfirmSheet(
            state = state,
            onConfirm = {
                confirmNonRunnable = false
                viewModel.downloadPlan()
            },
            onDismiss = { confirmNonRunnable = false },
        )
    }
}

/**
 * Download confirm sheet (brief §7.9): one plain sentence + the FIT BAR.
 * Shown for every download, not just tight fits.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DownloadConfirmSheet(
    state: ModelDetailUiState,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val compat = state.compat
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("Download this model?", style = MaterialTheme.typography.titleLarge)
            val need = compat?.estimatedPeakBytes?.let { CompatibilityEngine.formatBytes(it) }
            val have = state.device?.let { CompatibilityEngine.formatBytes(it.totalRamBytes) }
            Text(
                if (need != null && have != null) {
                    "This downloads about ${CompatibilityEngine.formatBytes(state.plan?.requiredBytes ?: 0L)} to this phone and needs about $need of your $have to run."
                } else {
                    "This downloads about ${CompatibilityEngine.formatBytes(state.plan?.requiredBytes ?: 0L)} to this phone."
                },
                style = MaterialTheme.typography.bodyLarge,
            )
            FitBarFull(
                estimatedPeakBytes = compat?.estimatedPeakBytes,
                deviceRamBytes = state.device?.totalRamBytes ?: 0L,
            )
            if (compat?.level == com.modelhub.app.core.compat.CompatLevel.TOO_LARGE) {
                Text(
                    "This model is too big for this phone. It may be slow or fail to load. Consider a smaller quantization.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            if (compat != null && !compat.storageOk) {
                Text(
                    "Not enough free storage for this download right now.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                Button(onClick = onConfirm, modifier = Modifier.weight(1f)) { Text("Download") }
                OutlinedButton(onClick = onDismiss, modifier = Modifier.weight(1f)) { Text("Cancel") }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun DownloadProgressCard(
    groupState: GroupProgress.GroupState,
    records: List<DownloadRecord>,
    onPause: (() -> Unit)? = null,
    onResume: (() -> Unit)? = null,
    onRetry: (() -> Unit)? = null,
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    when (groupState.status) {
                        DownloadStatus.RUNNING -> "Downloading… ${groupState.filesCompleted}/${groupState.filesTotal} files"
                        DownloadStatus.QUEUED -> "Queued · ${groupState.filesTotal} files"
                        DownloadStatus.PAUSED -> "Paused · ${groupState.filesCompleted}/${groupState.filesTotal} files"
                        DownloadStatus.FAILED -> "Download failed"
                        else -> ""
                    },
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                )
                if (onPause != null) IconButton(onClick = onPause) { Icon(Icons.Filled.Pause, contentDescription = "Pause") }
                if (onResume != null) IconButton(onClick = onResume) { Icon(Icons.Filled.PlayArrow, contentDescription = "Resume") }
                if (onRetry != null) IconButton(onClick = onRetry) { Icon(Icons.Filled.Refresh, contentDescription = "Retry") }
            }
            PremiumProgress(groupState.fraction, modifier = Modifier.fillMaxWidth())
            Text(
                "${CompatibilityEngine.formatBytes(groupState.downloadedBytes)} of ${CompatibilityEngine.formatBytes(groupState.totalBytes)}" +
                    (if (groupState.status == DownloadStatus.RUNNING && groupState.totalBytes > 0) " · ${(groupState.fraction * 100).toInt()}%" else ""),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            groupState.errorMessage?.let {
                InlineError(it)
            }
            records.filter { it.isActive }.take(3).forEach { rec ->
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        rec.filename.substringAfterLast('/'),
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f),
                        maxLines = 1,
                    )
                    PremiumProgress(rec.progressFraction, modifier = Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun PlannedFileRow(pf: com.modelhub.app.core.formats.PlannedFile, record: DownloadRecord?) {
    Column {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                pf.filename.substringAfterLast('/'),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f),
                maxLines = 1,
            )
            InfoPill(
                when (pf.role) {
                    FileRole.WEIGHTS -> if (pf.required) "Required" else "Optional"
                    FileRole.TOKENIZER -> "Tokenizer"
                    FileRole.CONFIG -> "Config"
                    FileRole.PROJECTOR -> "Vision"
                    FileRole.INDEX -> "Index"
                    FileRole.OTHER -> "Extra"
                }
            )
            Text(
                CompatibilityEngine.formatBytes(pf.sizeBytes ?: 0L),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (record != null && record.status != DownloadStatus.COMPLETED) {
            PremiumProgress(record.progressFraction, modifier = Modifier.fillMaxWidth().padding(top = 4.dp))
        }
    }
    HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.25f))
}

@Composable
private fun VariantRow(
    file: HfFileInfo,
    recordStatus: DownloadStatus?,
    progress: Float,
    onDownload: () -> Unit,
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
                    Text(file.filename.substringAfterLast('/'), style = MaterialTheme.typography.titleSmall)
                    Text(
                        buildString {
                            append(CompatibilityEngine.formatBytes(file.sizeBytes ?: 0L))
                            file.quantLabel?.let { append(" · $it") }
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                when (recordStatus) {
                    DownloadStatus.COMPLETED -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        Icon(Icons.Filled.CheckCircle, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.height(18.dp))
                        Text("Downloaded", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                    }
                    DownloadStatus.QUEUED, DownloadStatus.RUNNING, DownloadStatus.PAUSED -> Text(
                        recordStatus.name.lowercase().replaceFirstChar { it.uppercase() },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    else -> if (com.modelhub.app.core.gguf.QuantSupport.isSupported(file.quantLabel)) {
                        OutlinedButton(onClick = onDownload) {
                            Text(if (recordStatus == DownloadStatus.FAILED) "Retry" else "Download")
                        }
                    } else {
                        Text(
                            "Not supported (${file.quantLabel})",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            }
            if (recordStatus != null && recordStatus != DownloadStatus.COMPLETED &&
                recordStatus != DownloadStatus.FAILED
            ) {
                PremiumProgress(progress, modifier = Modifier.fillMaxWidth())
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
