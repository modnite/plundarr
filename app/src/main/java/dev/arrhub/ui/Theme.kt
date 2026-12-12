package dev.arrhub.ui

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.arrhub.auth.ArrService

/** Brand accents so it's obvious which server you're looking at. */
fun ArrService.accent(): Color = when (this) {
    ArrService.RADARR -> Color(0xFFFFC230)
    ArrService.SONARR -> Color(0xFF35C5F4)
    ArrService.PROWLARR -> Color(0xFFFF8A3D)
}

fun ArrService.label(): String = when (this) {
    ArrService.RADARR -> "Movies"
    ArrService.SONARR -> "Shows"
    ArrService.PROWLARR -> "Indexers"
}

/** True when the current theme is dark (dark or AMOLED, or system dark). */
val LocalIsDark = staticCompositionLocalOf { true }

private fun onColorFor(c: Color) = if (c.luminance() > 0.45f) Color(0xFF15120A) else Color.White

/** Builds a full scheme from one accent colour: neutral surfaces with a faint tint of the accent. */
private fun schemeFrom(seed: Color, mode: ThemeMode, dark: Boolean): ColorScheme {
    fun tint(base: Color, amount: Float) = lerp(base, seed, amount)
    return if (dark) {
        val amoled = mode == ThemeMode.AMOLED
        val bg = if (amoled) Color.Black else tint(Color(0xFF0B0B10), 0.02f)
        val step = if (amoled) 0.018f else 0.03f
        fun s(i: Int) = if (amoled) lerp(Color.Black, tint(Color(0xFF1C1D22), 0.05f), i * 0.25f) else tint(lerp(bg, Color(0xFF2C2C38), i * 0.22f), step)
        val primary = lerp(seed, Color.White, 0.08f)
        darkColorScheme(
            primary = primary, onPrimary = onColorFor(primary),
            primaryContainer = seed.copy(alpha = 0.24f).compositeOver(s(1)), onPrimaryContainer = lerp(seed, Color.White, 0.7f),
            secondary = lerp(seed, Color(0xFFB8BAC6), 0.55f), onSecondary = Color(0xFF15161B),
            secondaryContainer = seed.copy(alpha = 0.16f).compositeOver(s(2)), onSecondaryContainer = lerp(seed, Color.White, 0.78f),
            tertiary = Color(0xFFB794F6), onTertiary = Color(0xFF1E1233),
            background = bg, onBackground = Color(0xFFECECF1),
            surface = bg, onSurface = Color(0xFFECECF1),
            surfaceVariant = s(2), onSurfaceVariant = Color(0xFFA9ABB8),
            surfaceTint = seed,
            surfaceContainerLowest = if (amoled) Color.Black else lerp(bg, Color.Black, 0.4f),
            surfaceContainerLow = s(1), surfaceContainer = s(1).let { lerp(it, s(2), 0.5f) },
            surfaceContainerHigh = s(2), surfaceContainerHighest = s(3),
            surfaceBright = s(4), surfaceDim = bg,
            outline = Color(0xFF5C5E6A), outlineVariant = if (amoled) Color(0xFF26272D) else Color(0xFF34363F),
            inverseSurface = Color(0xFFECECF1), inverseOnSurface = Color(0xFF15161B), inversePrimary = lerp(seed, Color.Black, 0.4f),
        )
    } else {
        val bg = tint(Color(0xFFF7F7FA), 0.03f)
        fun s(i: Int) = tint(lerp(bg, Color(0xFFDDDEE6), i * 0.22f), 0.04f)
        val primary = if (seed.luminance() > 0.5f) lerp(seed, Color.Black, 0.38f) else seed
        lightColorScheme(
            primary = primary, onPrimary = onColorFor(primary),
            primaryContainer = seed.copy(alpha = 0.28f).compositeOver(Color.White), onPrimaryContainer = lerp(seed, Color.Black, 0.72f),
            secondary = lerp(seed, Color(0xFF55576A), 0.6f), onSecondary = Color.White,
            secondaryContainer = seed.copy(alpha = 0.16f).compositeOver(bg), onSecondaryContainer = lerp(seed, Color.Black, 0.75f),
            tertiary = Color(0xFF7C4DDB), onTertiary = Color.White,
            background = bg, onBackground = Color(0xFF16171C),
            surface = bg, onSurface = Color(0xFF16171C),
            surfaceVariant = s(2), onSurfaceVariant = Color(0xFF55576A),
            surfaceTint = seed,
            surfaceContainerLowest = Color.White, surfaceContainerLow = s(1),
            surfaceContainer = lerp(s(1), s(2), 0.5f), surfaceContainerHigh = s(2), surfaceContainerHighest = s(3),
            surfaceBright = Color.White, surfaceDim = s(3),
            outline = Color(0xFF8A8C9A), outlineVariant = Color(0xFFD3D4DC),
        )
    }
}

private val PlundarrShapes = Shapes(
    extraSmall = RoundedCornerShape(10.dp),   // text fields, menus
    small = RoundedCornerShape(14.dp),        // chips
    medium = RoundedCornerShape(14.dp),       // cards
    large = RoundedCornerShape(24.dp),        // sheets
    extraLarge = RoundedCornerShape(30.dp),   // dialogs
)

private fun typography(): Typography {
    val t = Typography()
    // Streaming-app type: heavy titles, plain body text.
    return t.copy(
        displaySmall = t.displaySmall.copy(fontWeight = FontWeight.ExtraBold, letterSpacing = (-0.5).sp),
        headlineLarge = t.headlineLarge.copy(fontWeight = FontWeight.ExtraBold, letterSpacing = (-0.4).sp),
        headlineMedium = t.headlineMedium.copy(fontWeight = FontWeight.ExtraBold, letterSpacing = (-0.3).sp),
        headlineSmall = t.headlineSmall.copy(fontWeight = FontWeight.ExtraBold, letterSpacing = (-0.2).sp),
        titleLarge = t.titleLarge.copy(fontWeight = FontWeight.Bold, letterSpacing = (-0.2).sp),
        titleMedium = t.titleMedium.copy(fontWeight = FontWeight.Bold),
        titleSmall = t.titleSmall.copy(fontWeight = FontWeight.SemiBold),
        labelLarge = t.labelLarge.copy(fontWeight = FontWeight.SemiBold),
        labelMedium = t.labelMedium.copy(fontWeight = FontWeight.SemiBold),
    )
}

/**
 * The video player's colours: always dark, with the accent picked in Appearance (or the wallpaper's)
 * as primary, so the seek bar, selected pills, toggles and bubbles follow the accent picker.
 */
@Composable
fun playerColorScheme(): ColorScheme {
    val appearance by ThemePrefs.appearance.collectAsState()
    val ctx = LocalContext.current
    val primary = if (appearance.accent == Accent.DYNAMIC && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        dynamicDarkColorScheme(ctx).primary
    } else {
        val seed = if (appearance.accent == Accent.DYNAMIC) Accent.GOLD.seed else appearance.accent.seed
        lerp(seed, Color.White, 0.08f)
    }
    return darkColorScheme(primary = primary, onPrimary = onColorFor(primary))
}

@Composable
fun ArrTheme(content: @Composable () -> Unit) {
    val appearance by ThemePrefs.appearance.collectAsState()
    val systemDark = isSystemInDarkTheme()
    val dark = when (appearance.mode) {
        ThemeMode.SYSTEM -> systemDark
        ThemeMode.LIGHT -> false
        ThemeMode.DARK, ThemeMode.AMOLED -> true
    }
    val ctx = LocalContext.current
    val scheme = if (appearance.accent == Accent.DYNAMIC && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        val d = if (dark) dynamicDarkColorScheme(ctx) else dynamicLightColorScheme(ctx)
        // Keep the wallpaper's accent, but use our own surfaces so AMOLED stays pure black.
        schemeFrom(d.primary, appearance.mode, dark).copy(primary = d.primary, onPrimary = d.onPrimary)
    } else {
        val seed = if (appearance.accent == Accent.DYNAMIC) Accent.GOLD.seed else appearance.accent.seed
        schemeFrom(seed, appearance.mode, dark)
    }
    CompositionLocalProvider(LocalIsDark provides dark) {
        MaterialTheme(colorScheme = scheme, shapes = PlundarrShapes, typography = typography(), content = content)
    }
}
