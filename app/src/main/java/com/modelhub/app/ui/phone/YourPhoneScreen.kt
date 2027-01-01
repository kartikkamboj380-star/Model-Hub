package com.modelhub.app.ui.phone

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.modelhub.app.core.compat.CompatibilityEngine
import com.modelhub.app.core.compat.DeviceProfile
import com.modelhub.app.ui.theme.LocalTypography

/**
 * "Your phone" (brief §7.14): what this app knows about the device, in plain
 * words. All values come from the real device; nothing is guessed.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun YourPhoneScreen(device: DeviceProfile?, modelsUsedBytes: Long?) {
    val typography = LocalTypography.current
    Scaffold(topBar = { TopAppBar(title = { Text("Your phone") }) }) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            if (device == null) {
                Text("Reading device info…", style = typography.body)
            } else {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(device.deviceName, style = typography.title)
                        InfoRow("Memory (RAM)", CompatibilityEngine.formatBytes(device.totalRamBytes))
                        InfoRow("Free storage", CompatibilityEngine.formatBytes(device.freeStorageBytes))
                        InfoRow("Models on this phone", modelsUsedBytes?.let { CompatibilityEngine.formatBytes(it) } ?: "—")
                        InfoRow("Processor cores", device.cpuCores.toString())
                        InfoRow("Android version", "API ${device.androidVersion}")
                        if (device.abis.isNotEmpty()) {
                            InfoRow("Chip architecture", device.abis.joinToString(", "))
                        }
                    }
                }
                Text(
                    "The fit bar on every model uses the memory and storage numbers above. " +
                        "The estimate is plain arithmetic: the model file size plus a little working room, " +
                        "compared to this phone's memory.",
                    style = typography.body,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun InfoRow(label: String, value: String) {
    Row(modifier = Modifier.fillMaxWidth()) {
        Text(
            label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        Text(value, style = MaterialTheme.typography.bodyMedium)
    }
}
