package com.modelhub.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.modelhub.app.ModelHubApp
import com.modelhub.app.core.compat.CompatLevel
import com.modelhub.app.di.AppContainer

@Composable
fun appContainer(): AppContainer {
    val context = LocalContext.current
    return remember(context) { (context.applicationContext as ModelHubApp).container }
}

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun CompatChip(level: CompatLevel, storageOk: Boolean = true) {
    val (containerColor, label) = when {
        !storageOk -> MaterialTheme.colorScheme.errorContainer to "No storage space"
        level == CompatLevel.RECOMMENDED -> MaterialTheme.colorScheme.primaryContainer to "Recommended"
        level == CompatLevel.RUNNABLE -> MaterialTheme.colorScheme.secondaryContainer to "Should run"
        level == CompatLevel.TIGHT -> MaterialTheme.colorScheme.tertiaryContainer to "Tight fit"
        level == CompatLevel.TOO_LARGE -> MaterialTheme.colorScheme.errorContainer to "Won't fit"
        else -> MaterialTheme.colorScheme.surfaceVariant to "Unknown fit"
    }
    AssistChip(
        onClick = {},
        label = { Text(label) },
        leadingIcon = {
            Icon(
                imageVector = if (level == CompatLevel.RECOMMENDED) Icons.Filled.Check else Icons.Filled.Warning,
                contentDescription = null,
                modifier = Modifier.size(14.dp),
            )
        },
        colors = AssistChipDefaults.assistChipColors(containerColor = containerColor),
    )
}

@Composable
fun LoadingState(message: String = "Loading…") {
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            CircularProgressIndicator()
            Text(message, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
fun ErrorState(message: String, onRetry: (() -> Unit)? = null) {
    Box(modifier = Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(
                Icons.Filled.Warning,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.error,
                modifier = Modifier.size(40.dp),
            )
            Text(message, style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center)
            if (onRetry != null) {
                Button(onClick = onRetry) { Text("Try again") }
            }
        }
    }
}

@Composable
fun EmptyState(
    title: String,
    message: String,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
) {
    Box(modifier = Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(title, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
            Text(
                message,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            if (actionLabel != null && onAction != null) {
                Button(onClick = onAction) { Text(actionLabel) }
            }
        }
    }
}

fun formatCompactCount(count: Long): String = when {
    count >= 1_000_000_000 -> String.format("%.1fB", count / 1e9)
    count >= 1_000_000 -> String.format("%.1fM", count / 1e6)
    count >= 1_000 -> String.format("%.1fK", count / 1e3)
    else -> count.toString()
}
