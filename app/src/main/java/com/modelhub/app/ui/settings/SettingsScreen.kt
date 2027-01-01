package com.modelhub.app.ui.settings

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
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.modelhub.app.core.compat.CompatibilityEngine
import com.modelhub.app.ui.AppLogo
import com.modelhub.app.data.storage.ContextChoice
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(viewModel: SettingsViewModel) {
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val device = viewModel.device
    var confirmDeleteAll by remember { mutableStateOf(false) }
    var systemPromptDraft by remember(settings.systemPrompt) { mutableStateOf(settings.systemPrompt) }

    LaunchedEffect(Unit) { viewModel.refreshDevice() }
    LaunchedEffect(viewModel.notice) {
        if (viewModel.notice != null) {
            kotlinx.coroutines.delay(4_000)
            viewModel.clearNotice()
        }
    }

    Scaffold(
        topBar = { TopAppBar(title = { Text("Settings") }) }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            viewModel.notice?.let { notice ->
                Card(modifier = Modifier.fillMaxWidth()) {
                    Text(notice, modifier = Modifier.padding(12.dp), style = MaterialTheme.typography.bodyMedium)
                }
            }

            SectionTitle("This device")
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (device != null) {
                        Text(device.deviceName, style = MaterialTheme.typography.titleMedium)
                        Text("RAM: ${CompatibilityEngine.formatBytes(device.totalRamBytes)}")
                        Text("Free storage: ${CompatibilityEngine.formatBytes(device.freeStorageBytes)}")
                        Text("CPU cores: ${device.cpuCores}")
                        Text("Android API: ${device.androidVersion}")
                        if (device.abis.isNotEmpty()) {
                            Text("ABIs: ${device.abis.joinToString(", ")}")
                        }
                    } else {
                        Text("Loading device info…")
                    }
                }
            }

            SectionTitle("Hugging Face token")
            Text(
                "Optional. Needed only for gated repositories. Create a token at huggingface.co/settings/tokens " +
                    "(read access is enough). It is stored encrypted on this device and sent only to huggingface.co.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                if (viewModel.hasToken) "A token is saved." else "No token saved.",
                style = MaterialTheme.typography.bodyMedium,
            )
            OutlinedTextField(
                value = viewModel.tokenInput,
                onValueChange = viewModel::onTokenInputChange,
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Access token") },
                placeholder = { Text("hf_…") },
                singleLine = true,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { viewModel.saveToken() }) { Text("Save token") }
                OutlinedButton(onClick = { viewModel.clearToken() }) { Text("Remove token") }
            }

            SectionTitle("Cloud server (optional)")
            Text(
                "Model Hub runs models on this phone. If you also run an OpenAI-compatible server " +
                    "(llama.cpp server, LM Studio, vLLM, OpenAI, …), you can chat with models served there. " +
                    "The base URL and API key are stored encrypted and sent only to that server — " +
                    "remember that when using cloud chat, your messages leave this phone.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (viewModel.cloudEndpoint != null) {
                Text(
                    "Configured: ${viewModel.cloudEndpoint!!.baseUrl}" +
                        (viewModel.cloudEndpoint!!.model?.let { " (default model: $it)" } ?: ""),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            OutlinedTextField(
                value = viewModel.cloudUrlInput,
                onValueChange = { viewModel.cloudUrlInput = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Base URL (including /v1)") },
                placeholder = { Text("http://192.168.1.10:8080/v1") },
                singleLine = true,
            )
            OutlinedTextField(
                value = viewModel.cloudKeyInput,
                onValueChange = { viewModel.cloudKeyInput = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("API key (if required)") },
                placeholder = { Text("sk-…") },
                singleLine = true,
            )
            OutlinedTextField(
                value = viewModel.cloudModelInput,
                onValueChange = { viewModel.cloudModelInput = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Default model id on the server (optional)") },
                singleLine = true,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { viewModel.saveCloudEndpoint() }) { Text("Save server") }
                OutlinedButton(onClick = { viewModel.clearCloudEndpoint() }) { Text("Remove server") }
            }

            SectionTitle("Generation")
            Text(
                "These apply to new chats. Lower temperature = more deterministic; 0 = greedy.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            LabeledSlider(
                label = "Temperature",
                valueText = "%.2f".format(settings.temperature),
                value = settings.temperature,
                valueRange = 0f..2f,
                onValueChange = { viewModel.setTemperature(it) },
            )
            LabeledSlider(
                label = "Top P (nucleus)",
                valueText = "%.2f".format(settings.topP),
                value = settings.topP,
                valueRange = 0.1f..1f,
                onValueChange = { viewModel.setTopP(it) },
            )
            LabeledSlider(
                label = "Top K",
                valueText = settings.topK.toString(),
                value = settings.topK.toFloat(),
                valueRange = 1f..200f,
                onValueChange = { viewModel.setTopK(it.roundToInt()) },
            )
            LabeledSlider(
                label = "Max new tokens per reply",
                valueText = settings.maxNewTokens.toString(),
                value = settings.maxNewTokens.toFloat(),
                valueRange = 32f..1024f,
                onValueChange = { viewModel.setMaxNewTokens(it.roundToInt()) },
            )

            SectionTitle("Context window")
            Text(
                "How much conversation the model remembers at once. Bigger is not always better on phones " +
                    "(more RAM, slower). Auto picks a safe size for this device.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            ContextChoice.entries.forEach { choice ->
                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    androidx.compose.material3.RadioButton(
                        selected = settings.contextChoice == choice,
                        onClick = { viewModel.setContextChoice(choice) },
                    )
                    Text(choice.label)
                }
            }

            SectionTitle("System prompt")
            Text(
                "Optional instructions prepended to every chat (e.g. \"You are a concise assistant.\"). Leave empty for the model's default behavior.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedTextField(
                value = systemPromptDraft,
                onValueChange = { systemPromptDraft = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("System prompt") },
                minLines = 2,
            )
            Button(onClick = { viewModel.setSystemPrompt(systemPromptDraft) }) { Text("Save system prompt") }

            SectionTitle("Storage")
            Text(
                "Removes every downloaded model file and clears the download list. Your chats and settings are kept.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedButton(onClick = { confirmDeleteAll = true }) {
                Icon(Icons.Filled.Delete, contentDescription = null)
                Text("Delete all models")
            }

            Card(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.padding(16.dp),
                    verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    AppLogo(size = 52.dp)
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text("Model Hub", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        Text(
                            "Version 1.0.0 · GGUF models run entirely on-device",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            Text(
                "Model Hub runs GGUF models locally with llama.cpp-compatible semantics. " +
                    "You are responsible for each model's license. Check the license on the model page before use.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(24.dp))
        }
    }

    if (confirmDeleteAll) {
        AlertDialog(
            onDismissRequest = { confirmDeleteAll = false },
            title = { Text("Delete all models?") },
            text = { Text("This permanently removes every downloaded model file. This cannot be undone.") },
            confirmButton = {
                TextButton(onClick = { confirmDeleteAll = false }) { Text("Keep models") }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        confirmDeleteAll = false
                        viewModel.deleteAllModels()
                    }
                ) { Text("Delete all") }
            },
        )
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text.uppercase(),
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = 1.2.sp,
    )
}

@Composable
private fun LabeledSlider(
    label: String,
    valueText: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    onValueChange: (Float) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(modifier = Modifier.fillMaxWidth()) {
            Text(label, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
            Text(valueText, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.primary)
        }
        Slider(
            value = value.coerceIn(valueRange.start, valueRange.endInclusive),
            onValueChange = onValueChange,
            valueRange = valueRange,
        )
    }
}
