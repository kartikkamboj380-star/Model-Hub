package com.modelhub.app.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.modelhub.app.R
import com.modelhub.app.data.storage.ThemeMode

// ---------------------------------------------------------------------------
// Colour tokens (brief §4.4). Defined once here; screens never hard-code.
// Fit colours mean fit/status ONLY — never decoration — and never follow
// Material You dynamic colour.
// ---------------------------------------------------------------------------

private val LightBackground = Color(0xFFF6F7FB)
private val LightSurface = Color(0xFFFFFFFF)
private val LightSurfaceAlt = Color(0xFFECEEF6)
private val LightOutline = Color(0xFFD6D9E6)
private val LightTextPrimary = Color(0xFF14172B)
private val LightTextSecondary = Color(0xFF565B73)
private val LightLapis = Color(0xFF2B45D9)
private val LightOnLapis = Color(0xFFFFFFFF)
private val LightLapisContainer = Color(0xFFE3E7FF)
private val LightOnLapisContainer = Color(0xFF14227A)

private val DarkBackground = Color(0xFF0F111C)
private val DarkSurface = Color(0xFF171A28)
private val DarkSurfaceAlt = Color(0xFF21253A)
private val DarkOutline = Color(0xFF343950)
private val DarkTextPrimary = Color(0xFFECEEF8)
private val DarkTextSecondary = Color(0xFFA9AEC6)
private val DarkLapis = Color(0xFFA3B1FF)
private val DarkOnLapis = Color(0xFF0C1766)
private val DarkLapisContainer = Color(0xFF2A3690)
private val DarkOnLapisContainer = Color(0xFFE0E4FF)

/** Fit/status colours with their light/dark variants (brief §4.4). */
class FitColors(
    val good: Color,
    val onGood: Color,
    val goodContainer: Color,
    val onGoodContainer: Color,
    val tight: Color,
    val onTight: Color,
    val tightContainer: Color,
    val onTightContainer: Color,
    val no: Color,
    val onNo: Color,
    val noContainer: Color,
    val onNoContainer: Color,
)

private val FitColorsLight = FitColors(
    good = Color(0xFF17794A), onGood = Color(0xFFFFFFFF),
    goodContainer = Color(0xFFDDF3E6), onGoodContainer = Color(0xFF0F3D24),
    tight = Color(0xFF8F5600), onTight = Color(0xFFFFFFFF),
    tightContainer = Color(0xFFFFEBC7), onTightContainer = Color(0xFF4A2D00),
    no = Color(0xFFB3261E), onNo = Color(0xFFFFFFFF),
    noContainer = Color(0xFFFBE3E1), onNoContainer = Color(0xFF4A1613),
)

private val FitColorsDark = FitColors(
    good = Color(0xFF74D8A3), onGood = Color(0xFF0B2A19),
    goodContainer = Color(0xFF123B27), onGoodContainer = Color(0xFFB8EFD0),
    tight = Color(0xFFF2BE5C), onTight = Color(0xFF2E2000),
    tightContainer = Color(0xFF43310A), onTightContainer = Color(0xFFFFDFA6),
    no = Color(0xFFFF9087), onNo = Color(0xFF330B08),
    noContainer = Color(0xFF4A1B18), onNoContainer = Color(0xFFFFCFC9),
)

val LocalFitColors = staticCompositionLocalOf { FitColorsLight }
val LocalTextColors = staticCompositionLocalOf { TextColors() }

/** Text tokens so screens never reach into colorScheme for grey levels. */
class TextColors(
    val primary: Color = Color.Unspecified,
    val secondary: Color = Color.Unspecified,
)

// ---------------------------------------------------------------------------
// Typography (brief §4.5). Titles: Bricolage Grotesque 600-700. Body: Atkinson
// Hyperlegible Next. Code: JetBrains Mono. Variable fonts via FontVariation.
// ---------------------------------------------------------------------------

@OptIn(ExperimentalTextApi::class)
private fun variableFont(resId: Int, weight: Int): Font =
    Font(
        resId = resId,
        weight = FontWeight(weight),
        variationSettings = FontVariation.Settings(FontVariation.weight(weight)),
    )

@OptIn(ExperimentalTextApi::class)
private val Bricolage = FontFamily(
    variableFont(R.font.bricolage_grotesque_variable, 600),
    variableFont(R.font.bricolage_grotesque_variable, 700),
)

@OptIn(ExperimentalTextApi::class)
val AtkinsonNext = FontFamily(
    variableFont(R.font.atkinson_hyperlegible_next_variable, 400),
    variableFont(R.font.atkinson_hyperlegible_next_variable, 500),
    variableFont(R.font.atkinson_hyperlegible_next_variable, 600),
    variableFont(R.font.atkinson_hyperlegible_next_variable, 700),
)

@OptIn(ExperimentalTextApi::class)
val JetBrainsMono = FontFamily(
    variableFont(R.font.jetbrains_mono_variable, 400),
)

/** The app's type scale (brief §4.5; size/lineHeight in sp). */
data class ModelHubTypography(
    val display: TextStyle = TextStyle(fontSize = 32.sp, lineHeight = 38.sp, fontWeight = FontWeight(700), fontFamily = Bricolage),
    val headline: TextStyle = TextStyle(fontSize = 26.sp, lineHeight = 32.sp, fontWeight = FontWeight(700), fontFamily = Bricolage),
    val title: TextStyle = TextStyle(fontSize = 20.sp, lineHeight = 26.sp, fontWeight = FontWeight(600), fontFamily = Bricolage),
    val item: TextStyle = TextStyle(fontSize = 17.sp, lineHeight = 24.sp, fontWeight = FontWeight(600), fontFamily = AtkinsonNext),
    val body: TextStyle = TextStyle(fontSize = 16.sp, lineHeight = 25.sp, fontWeight = FontWeight(400), fontFamily = AtkinsonNext),
    val small: TextStyle = TextStyle(fontSize = 14.sp, lineHeight = 21.sp, fontWeight = FontWeight(400), fontFamily = AtkinsonNext),
    val button: TextStyle = TextStyle(fontSize = 14.sp, lineHeight = 18.sp, fontWeight = FontWeight(600), fontFamily = AtkinsonNext),
    val caption: TextStyle = TextStyle(fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight(500), fontFamily = AtkinsonNext),
    val mono: TextStyle = TextStyle(fontSize = 14.sp, lineHeight = 21.sp, fontWeight = FontWeight(400), fontFamily = JetBrainsMono),
)

val LocalTypography = staticCompositionLocalOf { ModelHubTypography() }

// ---------------------------------------------------------------------------
// Shapes (brief §4.6): buttons fully rounded; tags 8; inputs 16; cards 20;
// sheets/dialogs 28. Spacing scale: 4/8/12/16/20/24/32/48 (as constants below).
// ---------------------------------------------------------------------------

object Spacing {
    const val xs = 4
    const val sm = 8
    const val md = 12
    const val lg = 16
    const val xl = 20
    const val xxl = 24
    const val xxxl = 32
    const val huge = 48
}

private val ModelHubShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),   // tags
    small = RoundedCornerShape(8.dp),
    medium = RoundedCornerShape(16.dp),      // inputs
    large = RoundedCornerShape(20.dp),       // cards, chat bubbles
    extraLarge = RoundedCornerShape(28.dp),  // sheets, dialogs
)

private val LightScheme = lightColorScheme(
    primary = LightLapis,
    onPrimary = LightOnLapis,
    primaryContainer = LightLapisContainer,
    onPrimaryContainer = LightOnLapisContainer,
    secondary = LightTextPrimary,
    onSecondary = LightBackground,
    secondaryContainer = LightSurfaceAlt,
    onSecondaryContainer = LightTextPrimary,
    background = LightBackground,
    onBackground = LightTextPrimary,
    surface = LightSurface,
    onSurface = LightTextPrimary,
    surfaceVariant = LightSurfaceAlt,
    onSurfaceVariant = LightTextSecondary,
    outline = LightOutline,
    outlineVariant = LightOutline,
    error = Color(0xFFB3261E),
    errorContainer = Color(0xFFFBE3E1),
    onErrorContainer = Color(0xFF4A1613),
)

private val DarkScheme = darkColorScheme(
    primary = DarkLapis,
    onPrimary = DarkOnLapis,
    primaryContainer = DarkLapisContainer,
    onPrimaryContainer = DarkOnLapisContainer,
    secondary = DarkTextPrimary,
    onSecondary = DarkBackground,
    secondaryContainer = DarkSurfaceAlt,
    onSecondaryContainer = DarkTextPrimary,
    background = DarkBackground,
    onBackground = DarkTextPrimary,
    surface = DarkSurface,
    onSurface = DarkTextPrimary,
    surfaceVariant = DarkSurfaceAlt,
    onSurfaceVariant = DarkTextSecondary,
    outline = DarkOutline,
    outlineVariant = DarkOutline,
    error = Color(0xFFFF9087),
    errorContainer = Color(0xFF4A1B18),
    onErrorContainer = Color(0xFFFFCFC9),
)

@Composable
fun ModelHubTheme(
    themeMode: ThemeMode = ThemeMode.SYSTEM,
    matchWallpaper: Boolean = false,
    content: @Composable () -> Unit,
) {
    val darkTheme = when (themeMode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    }
    val context = LocalContext.current
    val dynamic = matchWallpaper && Build.VERSION.SDK_INT >= 31
    val scheme = if (dynamic) {
        if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
    } else {
        if (darkTheme) DarkScheme else LightScheme
    }
    val fit = if (darkTheme) FitColorsDark else FitColorsLight
    val text = if (darkTheme) TextColors(DarkTextPrimary, DarkTextSecondary) else TextColors(LightTextPrimary, LightTextSecondary)

    androidx.compose.runtime.CompositionLocalProvider(
        LocalFitColors provides fit,
        LocalTextColors provides text,
        LocalTypography provides ModelHubTypography(),
    ) {
        MaterialTheme(
            colorScheme = scheme,
            shapes = ModelHubShapes,
            typography = androidx.compose.material3.Typography(
                displayLarge = ModelHubTypography().display,
                headlineMedium = ModelHubTypography().headline,
                titleLarge = ModelHubTypography().title,
                titleMedium = ModelHubTypography().item,
                bodyLarge = ModelHubTypography().body,
                bodyMedium = ModelHubTypography().body,
                bodySmall = ModelHubTypography().small,
                labelLarge = ModelHubTypography().button,
                labelMedium = ModelHubTypography().caption,
                labelSmall = ModelHubTypography().caption,
            ),
            content = content,
        )
    }
}
