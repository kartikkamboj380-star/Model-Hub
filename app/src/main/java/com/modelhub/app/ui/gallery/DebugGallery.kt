package com.modelhub.app.ui.gallery

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.modelhub.app.core.compat.CompatLevel
import com.modelhub.app.ui.CompatChip
import com.modelhub.app.ui.ModelMonogram
import com.modelhub.app.ui.components.FitBarCompact
import com.modelhub.app.ui.components.FitBarFull
import com.modelhub.app.ui.theme.LocalFitColors
import com.modelhub.app.ui.theme.LocalTextColors
import com.modelhub.app.ui.theme.LocalTypography
import com.modelhub.app.ui.theme.Spacing

/**
 * Component gallery (brief §5): every named element on one screen, so the
 * design system stays visible and consistent. Hidden route for the owner/
 * developer; not part of normal navigation.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DebugGalleryScreen(onBack: () -> Unit) {
    val typography = LocalTypography.current
    val textColors = LocalTextColors.current
    val fit = LocalFitColors.current
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Component gallery") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(Spacing.lg.dp),
        ) {
            Section("FitBar — full (12dp)") {
                FitBarFull(
                    estimatedPeakBytes = 1_500_000_000L,
                    deviceRamBytes = 8_000_000_000L,
                    onHowEstimated = null,
                )
                FitBarFull(estimatedPeakBytes = 4_000_000_000L, deviceRamBytes = 8_000_000_000L)
                FitBarFull(estimatedPeakBytes = 6_500_000_000L, deviceRamBytes = 8_000_000_000L)
                FitBarFull(estimatedPeakBytes = null, deviceRamBytes = 8_000_000_000L)
            }
            Section("FitBar — compact (4dp)") {
                FitBarCompact(estimatedPeakBytes = 1_500_000_000L, deviceRamBytes = 8_000_000_000L)
                FitBarCompact(estimatedPeakBytes = 4_000_000_000L, deviceRamBytes = 8_000_000_000L)
                FitBarCompact(estimatedPeakBytes = 6_500_000_000L, deviceRamBytes = 8_000_000_000L)
                FitBarCompact(estimatedPeakBytes = null, deviceRamBytes = 8_000_000_000L)
            }
            Section("Compat chips") {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CompatChip(CompatLevel.RECOMMENDED)
                    CompatChip(CompatLevel.TIGHT)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CompatChip(CompatLevel.TOO_LARGE)
                    CompatChip(CompatLevel.UNKNOWN)
                }
            }
            Section("Fit colours (never decoration)") {
                ColorSwatch("good", fit.good, fit.goodContainer)
                ColorSwatch("tight", fit.tight, fit.tightContainer)
                ColorSwatch("no", fit.no, fit.noContainer)
            }
            Section("Monograms (flat, keyed by author)") {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ModelMonogram("Qwen/Qwen2.5-0.5B")
                    ModelMonogram("TinyLlama/TinyLlama-1.1B")
                    ModelMonogram("bert-base")
                }
            }
            Section("Type scale") {
                Text("Display 32 Bricolage", style = typography.display)
                Text("Headline 26", style = typography.headline)
                Text("Title 20", style = typography.title)
                Text("Item 17", style = typography.item)
                Text("Body 16 Atkinson", style = typography.body)
                Text("Small 14", style = typography.small)
                Text("Caption 12", style = typography.caption)
                Text("Mono 14 JetBrains", style = typography.mono)
            }
            Section("Text tokens") {
                Text("Primary", color = textColors.primary)
                Text("Secondary", color = textColors.secondary)
            }
            Section("Buttons & chips") {
                Button(onClick = {}) { Text("Primary") }
                OutlinedButton(onClick = {}) { Text("Secondary") }
                AssistChip(onClick = {}, label = { Text("Assist chip") })
            }
            Section("Cards & shapes") {
                Card { Text("Card (20dp)", modifier = Modifier.padding(14.dp)) }
                Spacer(
                    Modifier
                        .size(24.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primary),
                )
            }
        }
    }
}

@Composable
private fun Section(title: String, content: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
        content()
    }
}

@Composable
private fun ColorSwatch(label: String, color: Color, container: Color) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Spacer(Modifier.size(20.dp).clip(CircleShape).background(color))
        Spacer(Modifier.size(20.dp).clip(CircleShape).background(container))
        Text(label, style = MaterialTheme.typography.bodySmall)
    }
}
