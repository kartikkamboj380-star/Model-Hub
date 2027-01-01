package com.modelhub.app.ui

import androidx.compose.foundation.Image
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AssistChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.foundation.layout.Row
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.modelhub.app.R
import com.modelhub.app.ModelHubApp
import com.modelhub.app.core.compat.CompatLevel
import com.modelhub.app.di.AppContainer

@Composable
fun appContainer(): AppContainer {
    val context = LocalContext.current
    return remember(context) { (context.applicationContext as ModelHubApp).container }
}

/**
 * The Model Hub logo (launcher vector mark) on a navy gradient tile.
 * Used in headers, empty states and the settings footer.
 */
@Composable
fun AppLogo(modifier: Modifier = Modifier, size: Dp = 44.dp) {
    Box(
        modifier = modifier
            .size(size)
            .clip(RoundedCornerShape(size * 0.28f))
            .background(
                Brush.linearGradient(
                    listOf(Color(0xFF122036), Color(0xFF0A1220))
                )
            ),
    ) {
        Image(
            painter = painterResource(R.drawable.ic_launcher_foreground),
            contentDescription = "Model Hub logo",
            modifier = Modifier.fillMaxSize(),
        )
    }
}

/**
 * Model avatar (brief section 4.7): a rounded square in one of six solid calm
 * tints chosen from the AUTHOR name, with the model's first letter. No
 * gradients. Kept the name [ModelMonogram] so every screen updates at once.
 */
private val AvatarTints: List<Pair<Long, Long>> = listOf(
    0xFFDCE7FF to 0xFF27408F, // calm blue
    0xFFDDF3E6 to 0xFF176A43, // calm green
    0xFFFFEBC7 to 0xFF7A4D00, // calm amber
    0xFFFBE3E1 to 0xFF8F2B24, // calm red
    0xFFE8E4FF to 0xFF4A3D9E, // calm violet
    0xFFDDF0F7 to 0xFF1F6076, // calm teal
)

@Composable
fun ModelMonogram(modelName: String, modifier: Modifier = Modifier, size: Dp = 44.dp) {
    val author = modelName.substringBefore('/').ifBlank { modelName }
    val (bg, fg) = androidx.compose.runtime.remember(modelName) {
        AvatarTints[(author.hashCode() and 0x7FFFFFFF) % AvatarTints.size]
    }
    Box(
        modifier = modifier
            .size(size)
            .clip(RoundedCornerShape(minOf(14.dp, size * 0.32f)))
            .background(Color(bg.toInt())),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = modelName.substringAfter('/').removePrefix("The").trim().firstOrNull()?.uppercase() ?: "M",
            color = Color(fg.toInt()),
            fontWeight = FontWeight.Bold,
            fontSize = (size.value * 0.42f).sp,
        )
    }
}

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun CompatChip(level: CompatLevel, storageOk: Boolean = true) {
    val (containerColor, label) = when {
        !storageOk -> MaterialTheme.colorScheme.errorContainer to "No storage space"
        level == CompatLevel.RECOMMENDED -> MaterialTheme.colorScheme.primaryContainer to "Runs well"
        level == CompatLevel.TIGHT -> MaterialTheme.colorScheme.tertiaryContainer to "Tight"
        level == CompatLevel.TOO_LARGE -> MaterialTheme.colorScheme.errorContainer to "Too big"
        else -> MaterialTheme.colorScheme.surfaceVariant to "Checking"
    }
    AssistChip(
        onClick = {},
        label = { Text(label) },
        leadingIcon = {
            Icon(
                imageVector = if (level == CompatLevel.RECOMMENDED) Icons.Filled.Check else Icons.Filled.Warning, // TODO: verdict-specific icons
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
            AppLogo(size = 64.dp)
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

// ---------- Premium building blocks shared by every screen ----------

/** Section title with an optional subtitle — consistent rhythm across screens. */
@Composable
fun SectionHeader(title: String, subtitle: String? = null, modifier: Modifier = Modifier) {
    Column(modifier = modifier.padding(horizontal = 20.dp, vertical = 10.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        if (subtitle != null) {
            Text(
                subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** Small rounded informational pill (format, size, quantization, license…). */
@Composable
fun InfoPill(text: String, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .clip(MaterialTheme.shapes.small)
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .padding(horizontal = 10.dp, vertical = 4.dp),
    ) {
        Text(
            text,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** The four honest support states as a coloured badge. */
@Composable
fun SupportBadge(level: com.modelhub.app.core.formats.SupportLevel, modifier: Modifier = Modifier) {
    val (container, content, label, icon) = when (level) {
        com.modelhub.app.core.formats.SupportLevel.SUPPORTED_LOCALLY ->
            Quadruple(MaterialTheme.colorScheme.primaryContainer, MaterialTheme.colorScheme.onPrimaryContainer, "Runs on this phone", Icons.Filled.Check)
        com.modelhub.app.core.formats.SupportLevel.SUPPORTED_VIA_CLOUD ->
            Quadruple(MaterialTheme.colorScheme.secondaryContainer, MaterialTheme.colorScheme.onSecondaryContainer, "Runs via your server", Icons.Filled.Cloud)
        com.modelhub.app.core.formats.SupportLevel.DOWNLOADABLE_NOT_RUNNABLE ->
            Quadruple(MaterialTheme.colorScheme.tertiaryContainer, MaterialTheme.colorScheme.onTertiaryContainer, "Downloadable, not runnable", Icons.Filled.Warning)
        com.modelhub.app.core.formats.SupportLevel.NOT_SUPPORTED ->
            Quadruple(MaterialTheme.colorScheme.errorContainer, MaterialTheme.colorScheme.onErrorContainer, "Not supported", Icons.Filled.Block)
    }
    Box(
        modifier = modifier
            .clip(MaterialTheme.shapes.small)
            .background(container)
            .padding(horizontal = 10.dp, vertical = 5.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(14.dp), tint = content)
            Text(label, style = MaterialTheme.typography.labelMedium, color = content, fontWeight = FontWeight.SemiBold)
        }
    }
}

private data class Quadruple<A, B, C, D>(val first: A, val second: B, val third: C, val fourth: D)

/** Rounded, subtly animated skeleton block used while real content loads. */
@Composable
fun SkeletonBlock(modifier: Modifier = Modifier) {
    val transition = rememberInfiniteTransition(label = "skeleton")
    val alpha by transition.animateFloat(
        initialValue = 0.35f,
        targetValue = 0.75f,
        animationSpec = infiniteRepeatable(tween(850, easing = LinearEasing), RepeatMode.Reverse),
        label = "skeletonAlpha",
    )
    Box(
        modifier = modifier
            .clip(MaterialTheme.shapes.medium)
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = alpha)),
    )
}

/** A skeleton list mimicking model cards. */
@Composable
fun SkeletonList(rows: Int = 4) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.padding(horizontal = 20.dp)) {
        repeat(rows) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                SkeletonBlock(modifier = Modifier.size(52.dp))
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SkeletonBlock(modifier = Modifier.fillMaxWidth(0.5f).height(16.dp))
                    SkeletonBlock(modifier = Modifier.fillMaxWidth(0.3f).height(12.dp))
                }
            }
        }
    }
}

/** Round-capped linear progress with a label — used by download cards. */
@Composable
fun PremiumProgress(fraction: Float, modifier: Modifier = Modifier) {
    LinearProgressIndicator(
        progress = { fraction.coerceIn(0f, 1f) },
        modifier = modifier.height(6.dp),
        strokeCap = androidx.compose.ui.graphics.StrokeCap.Round,
    )
}

/** Inline error card for action failures (no silent swallowing). */
@Composable
fun InlineError(message: String, modifier: Modifier = Modifier, onDismiss: (() -> Unit)? = null) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.medium)
            .background(MaterialTheme.colorScheme.errorContainer)
            .padding(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Icon(Icons.Filled.Warning, contentDescription = null, tint = MaterialTheme.colorScheme.onErrorContainer, modifier = Modifier.size(18.dp))
            Text(
                message,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onErrorContainer,
                modifier = Modifier.weight(1f),
            )
            if (onDismiss != null) {
                androidx.compose.material3.TextButton(onClick = onDismiss) {
                    Text("Dismiss", color = MaterialTheme.colorScheme.onErrorContainer)
                }
            }
        }
    }
}
