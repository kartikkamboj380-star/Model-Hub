package com.modelhub.app.ui.components

import android.provider.Settings
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.modelhub.app.core.compat.CompatLevel
import com.modelhub.app.core.compat.CompatibilityEngine
import com.modelhub.app.ui.theme.LocalFitColors

/**
 * THE signature element (brief §4.1/§5): the phone's memory drawn as a bar,
 * with the model's estimated peak memory filled in, in the verdict colour.
 * The thin marker is the "runs well" limit (45% of total RAM). Never relies
 * on colour alone — every variant carries a verdict word and a screen-reader
 * description ("Needs about X of Y. Runs well.").
 */
sealed interface FitVerdict {
    data object RunsWell : FitVerdict
    data object Tight : FitVerdict
    data object TooBig : FitVerdict
    data object Checking : FitVerdict

    fun label(): String = when (this) {
        RunsWell -> "Runs well"
        Tight -> "Tight"
        TooBig -> "Too big"
        Checking -> "Checking"
    }

    companion object {
        fun fromFraction(fraction: Float?): FitVerdict = when {
            fraction == null -> Checking
            fraction <= 0.45f -> RunsWell
            fraction <= 0.60f -> Tight
            else -> TooBig
        }

        fun fromLevel(level: CompatLevel?): FitVerdict = when (level) {
            CompatLevel.RECOMMENDED -> RunsWell
            CompatLevel.TIGHT -> Tight
            CompatLevel.TOO_LARGE -> TooBig
            null, CompatLevel.UNKNOWN -> Checking
        }
    }
}

@Composable
private fun runsWellFraction(): Float = 0.45f

/** System animations off (animator scale 0) → do not animate (brief §4.8). */
@Composable
private fun animationsEnabled(): Boolean {
    val context = LocalContext.current
    val scale = Settings.Global.getFloat(
        context.contentResolver,
        Settings.Global.ANIMATOR_DURATION_SCALE,
        1f,
    )
    return scale > 0f
}

@Composable
private fun verdictColors(verdict: FitVerdict): Pair<Color, Color> {
    val fit = LocalFitColors.current
    return when (verdict) {
        FitVerdict.RunsWell -> fit.goodContainer to fit.onGoodContainer
        FitVerdict.Tight -> fit.tightContainer to fit.onTightContainer
        FitVerdict.TooBig -> fit.noContainer to fit.onNoContainer
        FitVerdict.Checking -> MaterialTheme.colorScheme.surfaceVariant to MaterialTheme.colorScheme.onSurfaceVariant
    }
}

@Composable
private fun rememberAnimatedFraction(target: Float?): Float {
    var started by remember(target) { mutableStateOf(false) }
    LaunchedEffect(target) { started = true }
    val enabled = animationsEnabled()
    val animated by animateFloatAsState(
        targetValue = if (started) (target ?: 0f) else 0f,
        animationSpec = if (enabled) tween(400) else tween(0),
        label = "fitBarFill",
    )
    return if (target == null) 0f else animated
}

/**
 * Draws the bar. [fraction] null = unknown → dashed empty track.
 * The marker sits at [markerFraction] (the runs-well limit).
 */
@Composable
private fun FitBarTrack(
    fraction: Float?,
    markerFraction: Float,
    barHeight: Dp,
    modifier: Modifier = Modifier,
    animate: Boolean,
) {
    val fit = LocalFitColors.current
    val trackColor = MaterialTheme.colorScheme.surfaceVariant
    val (fillCandidate, _) = verdictColors(FitVerdict.fromFraction(fraction))
    // Fill uses the STRONG colour (readable on the track), not the container.
    val fillColor = when (FitVerdict.fromFraction(fraction)) {
        FitVerdict.RunsWell -> fit.good
        FitVerdict.Tight -> fit.tight
        FitVerdict.TooBig -> fit.no
        FitVerdict.Checking -> trackColor
    }
    val animated = if (animate && fraction != null) rememberAnimatedFraction(fraction) else (fraction ?: 0f)
    val markerColor = MaterialTheme.colorScheme.onSurfaceVariant

    // Screen-reader text is set by the callers (compact/full), which know
    // both the estimate and the phone's total memory.
    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(barHeight)
            .clip(RoundedCornerShape(barHeight / 2)),
    ) {
        // Track
        drawRoundRect(color = trackColor, cornerRadius = CornerRadius(size.height / 2))
        if (fraction == null) {
            // Dashed empty track for "unknown" (brief §5).
            val dash = PathEffect.dashPathEffect(floatArrayOf(size.height * 0.8f, size.height * 0.6f))
            drawRoundRect(
                color = markerColor.copy(alpha = 0.5f),
                cornerRadius = CornerRadius(size.height / 2),
                style = androidx.compose.ui.graphics.drawscope.Stroke(width = size.height * 0.18f, pathEffect = dash),
            )
        } else {
            val w = size.width * animated
            drawRoundRect(
                color = fillColor,
                topLeft = Offset.Zero,
                size = Size(w.coerceAtLeast(size.height), size.height),
                cornerRadius = CornerRadius(size.height / 2),
            )
            // "Runs well" marker: thin line at the limit.
            val mx = size.width * markerFraction
            drawLine(
                color = markerColor,
                start = Offset(mx, -2f),
                end = Offset(mx, size.height + 2f),
                strokeWidth = size.height * 0.12f,
                cap = StrokeCap.Butt,
                pathEffect = null,
            )
        }
    }
}

/** Compact variant for lists: 4dp bar + verdict word + icon (brief §5). */
@Composable
fun FitBarCompact(
    estimatedPeakBytes: Long?,
    deviceRamBytes: Long,
    modifier: Modifier = Modifier,
) {
    val fit = LocalFitColors.current
    val fraction = if (estimatedPeakBytes != null && deviceRamBytes > 0) {
        (estimatedPeakBytes.toFloat() / deviceRamBytes).coerceIn(0f, 1f)
    } else {
        null
    }
    val verdict = FitVerdict.fromFraction(fraction)
    val (container, onContainer) = verdictColors(verdict)
    val icon = when (verdict) {
        FitVerdict.RunsWell -> Icons.Rounded.Check
        FitVerdict.Checking -> null
        else -> Icons.Rounded.Warning
    }
    val text = when (verdict) {
        FitVerdict.Checking -> "Checking…"
        else -> verdict.label()
    }
    val a11y = if (fraction == null) "Checking if this model fits" else
        "Needs about ${CompatibilityEngine.formatBytes(estimatedPeakBytes ?: 0)} of " +
            "${CompatibilityEngine.formatBytes(deviceRamBytes)}. ${verdict.label()}."

    Row(
        modifier = modifier.semantics { contentDescription = a11y },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        FitBarTrack(
            fraction = fraction,
            markerFraction = runsWellFraction(),
            barHeight = 4.dp,
            modifier = Modifier.weight(1f),
            animate = false,
        )
        Row(
            modifier = Modifier
                .clip(MaterialTheme.shapes.extraSmall)
                .background(container)
                .padding(horizontal = 6.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (icon != null) {
                Icon(icon, contentDescription = null, tint = onContainer, modifier = Modifier.size(12.dp))
            }
            Text(text, style = MaterialTheme.typography.labelSmall, color = onContainer)
        }
    }
}

/**
 * Full variant for the model page / confirm sheet: 12dp bar, the plain
 * sentence "Needs about X of your Y", and the estimation link.
 */
@Composable
fun FitBarFull(
    estimatedPeakBytes: Long?,
    deviceRamBytes: Long,
    modifier: Modifier = Modifier,
    onHowEstimated: (() -> Unit)? = null,
) {
    val fraction = if (estimatedPeakBytes != null && deviceRamBytes > 0) {
        (estimatedPeakBytes.toFloat() / deviceRamBytes).coerceIn(0f, 1f)
    } else {
        null
    }
    val verdict = FitVerdict.fromFraction(fraction)
    val (_, onContainer) = verdictColors(verdict)

    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        FitBarTrack(
            fraction = fraction,
            markerFraction = runsWellFraction(),
            barHeight = 12.dp,
            animate = true,
        )
        Text(
            when (verdict) {
                FitVerdict.Checking -> "Checking what this model needs…"
                else -> {
                    val need = CompatibilityEngine.formatBytes(estimatedPeakBytes ?: 0)
                    val have = CompatibilityEngine.formatBytes(deviceRamBytes)
                    "${verdict.label()}. Needs about $need of your $have."
                }
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (onHowEstimated != null) {
            androidx.compose.material3.TextButton(
                onClick = onHowEstimated,
                contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 8.dp, vertical = 0.dp),
            ) {
                Text("How is this estimated?", style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}
