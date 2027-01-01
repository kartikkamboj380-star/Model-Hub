package com.modelhub.app.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val Teal = Color(0xFF0F766E)
private val TealLight = Color(0xFF2DD4BF)
private val SlateDark = Color(0xFF0B1220)
private val SlateSurfaceDark = Color(0xFF131C2E)
private val SlateLight = Color(0xFFF8FAFC)

private val DarkScheme = darkColorScheme(
    primary = TealLight,
    onPrimary = Color(0xFF04211D),
    secondary = Color(0xFF7DD3FC),
    background = SlateDark,
    onBackground = Color(0xFFE2E8F0),
    surface = SlateSurfaceDark,
    onSurface = Color(0xFFE2E8F0),
    surfaceVariant = Color(0xFF1E293B),
    onSurfaceVariant = Color(0xFF94A3B8),
    error = Color(0xFFF87171),
)

private val LightScheme = lightColorScheme(
    primary = Teal,
    onPrimary = Color.White,
    secondary = Color(0xFF0369A1),
    background = SlateLight,
    onBackground = Color(0xFF0F172A),
    surface = Color.White,
    onSurface = Color(0xFF0F172A),
    surfaceVariant = Color(0xFFE2E8F0),
    onSurfaceVariant = Color(0xFF475569),
    error = Color(0xFFDC2626),
)

@Composable
fun ModelHubTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = if (darkTheme) DarkScheme else LightScheme,
        content = content,
    )
}
