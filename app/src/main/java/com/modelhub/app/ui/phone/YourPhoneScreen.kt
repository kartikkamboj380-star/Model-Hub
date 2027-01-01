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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.modelhub.app.R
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
    Scaffold(topBar = { TopAppBar(title = { Text(stringResource(R.string.your_phone_title)) }) }) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            if (device == null) {
                Text(stringResource(R.string.your_phone_reading), style = typography.body)
            } else {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(device.deviceName, style = typography.title)
                        InfoRow(stringResource(R.string.your_phone_ram), CompatibilityEngine.formatBytes(device.totalRamBytes))
                        InfoRow(stringResource(R.string.your_phone_free_storage), CompatibilityEngine.formatBytes(device.freeStorageBytes))
                        InfoRow(stringResource(R.string.your_phone_models_used), modelsUsedBytes?.let { CompatibilityEngine.formatBytes(it) } ?: "—")
                        InfoRow(stringResource(R.string.your_phone_cpu_cores), device.cpuCores.toString())
                        InfoRow(stringResource(R.string.your_phone_android), "API ${device.androidVersion}")
                        if (device.abis.isNotEmpty()) {
                            InfoRow(stringResource(R.string.your_phone_abi), device.abis.joinToString(", "))
                        }
                    }
                }
                Text(
                    stringResource(R.string.your_phone_explainer),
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
