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

internal fun onColorFor(c: Color) = if (c.luminance() > 0.45f) Color(0xFF15120A) else Color.White

/**
 * Mixes [t] of [a] into [b] channel by channel in plain sRGB, exactly like the mockups' mix(). Compose's
 * lerp() mixes in Oklab, which came out greyer and muddier than the approved mockups.
 */
fun mix(a: Color, b: Color, t: Float): Color = Color(
    red = a.red * t + b.red * (1 - t),
    green = a.green * t + b.green * (1 - t),
    blue = a.blue * t + b.blue * (1 - t),
    alpha = 1f,
)

/** Inter, the mockups' typeface (SIL Open Font License 1.1), in the four weights they use. */
val Inter = androidx.compose.ui.text.font.FontFamily(
    androidx.compose.ui.text.font.Font(dev.arrhub.R.font.inter_400, FontWeight.Normal),
    androidx.compose.ui.text.font.Font(dev.arrhub.R.font.inter_500, FontWeight.Medium),
    androidx.compose.ui.text.font.Font(dev.arrhub.R.font.inter_600, FontWeight.SemiBold),
    androidx.compose.ui.text.font.Font(dev.arrhub.R.font.inter_700, FontWeight.Bold),
)

/**
 * Builds a full scheme from one accent colour (the minimalist redesign, 2026-12): the accent tints every
 * ground. Dark = 7% accent in #0B0B10, Light = 8% accent in #F7F7F9; surfaces, hairlines and chips are
 * mixed the same way. AMOLED keeps a pure black ground. Flat colours only.
 */
private fun schemeFrom(accent: Color, mode: ThemeMode, dark: Boolean): ColorScheme {
    // White has no hue to tint with: mixing it in would only make every ground lighter, so plain grey takes its
    // place there. On the light theme, where white can't be seen, the accent becomes near black.
    val white = accent == Color.White
    val seed = if (white && dark) Color(0xFF6E6E6E) else if (white) Color(0xFF85858C) else accent
    return if (dark) {
        val amoled = mode == ThemeMode.AMOLED
        val bg = if (amoled) Color.Black else mix(seed, Color(0xFF0B0B10), 0.07f)
        val soft = if (amoled) mix(seed, Color(0xFF0E0E12), 0.10f) else mix(seed, Color(0xFF16161D), 0.14f)
        val chip = if (amoled) mix(seed, Color(0xFF1A1A20), 0.16f) else mix(seed, Color(0xFF22222B), 0.22f)
        val high = if (amoled) mix(seed, Color(0xFF22222A), 0.16f) else mix(seed, Color(0xFF2A2A34), 0.22f)
        val line = if (amoled) mix(seed, Color(0xFF24242C), 0.14f) else mix(seed, Color(0xFF2A2A36), 0.18f)
        val primary = if (white) Color(0xFFF5F5F5) else seed
        val tinted = darkColorScheme(
            primary = primary, onPrimary = onColorFor(primary),
            primaryContainer = seed.copy(alpha = 0.24f).compositeOver(soft), onPrimaryContainer = lerp(primary, Color.White, 0.7f),
            secondary = lerp(seed, Color(0xFFB8BAC6), 0.55f), onSecondary = Color(0xFF15161B),
            secondaryContainer = chip, onSecondaryContainer = Color(0xFFF4F4F6),
            tertiary = Color(0xFFB794F6), onTertiary = Color(0xFF1E1233),
            background = bg, onBackground = Color(0xFFF4F4F6),
            surface = bg, onSurface = Color(0xFFF4F4F6),
            surfaceVariant = chip, onSurfaceVariant = Color(0xFFA3A6B4),
            surfaceTint = if (white) primary else seed,
            surfaceContainerLowest = if (amoled) Color.Black else lerp(bg, Color.Black, 0.4f),
            surfaceContainerLow = soft, surfaceContainer = soft,
            surfaceContainerHigh = chip, surfaceContainerHighest = high,
            surfaceBright = high, surfaceDim = bg,
            outline = mix(seed, Color(0xFF4A4C58), 0.14f), outlineVariant = line,
            inverseSurface = Color(0xFFF4F4F6), inverseOnSurface = Color(0xFF0B0B10), inversePrimary = lerp(seed, Color.Black, 0.4f),
        )
        // Black and white: plain greys with no blue in them.
        if (!white) tinted else {
            val card = if (amoled) Color(0xFF1C1C1C) else Color(0xFF202020)
            val button = if (amoled) Color(0xFF262626) else Color(0xFF2C2C2C)
            val raised = if (amoled) Color(0xFF303030) else Color(0xFF363636)
            tinted.copy(
                primaryContainer = Color(0xFF383838), onPrimaryContainer = Color(0xFFF5F5F5),
                secondary = Color(0xFFA3A3A3), secondaryContainer = button, onSecondaryContainer = Color(0xFFF5F5F5),
                background = if (amoled) Color.Black else Color(0xFF121212), surface = if (amoled) Color.Black else Color(0xFF121212), surfaceDim = if (amoled) Color.Black else Color(0xFF121212),
                onBackground = Color(0xFFF5F5F5), onSurface = Color(0xFFF5F5F5), onSurfaceVariant = Color(0xFFA3A3A3),
                surfaceVariant = button, surfaceContainerLowest = if (amoled) Color.Black else Color(0xFF0C0C0C),
                surfaceContainerLow = card, surfaceContainer = card, surfaceContainerHigh = button, surfaceContainerHighest = raised, surfaceBright = raised,
                outline = Color(0xFF4A4A4A), outlineVariant = Color(0xFF303030), inverseSurface = Color(0xFFF5F5F5), inverseOnSurface = Color(0xFF111111),
            )
        }
    } else {
        val bg = mix(seed, Color(0xFFF7F7F9), 0.08f)
        val soft = mix(seed, Color(0xFFECECF1), 0.14f)
        val high = mix(seed, Color(0xFFE2E2E9), 0.14f)
        val highest = mix(seed, Color(0xFFD8D8E0), 0.14f)
        val line = mix(seed, Color(0xFFD0D0DA), 0.2f)
        // Accent text on a light ground: the accent darkened so it reads (the mockups' "acc").
        val primary = if (white) Color(0xFF14141A) else mix(seed, Color(0xFF14141A), 0.45f)
        lightColorScheme(
            primary = primary, onPrimary = onColorFor(primary),
            primaryContainer = seed.copy(alpha = 0.24f).compositeOver(Color.White), onPrimaryContainer = lerp(seed, Color.Black, 0.72f),
            secondary = lerp(seed, Color(0xFF55576A), 0.6f), onSecondary = Color.White,
            secondaryContainer = Color.White, onSecondaryContainer = Color(0xFF14141A),
            tertiary = Color(0xFF7C4DDB), onTertiary = Color.White,
            background = bg, onBackground = Color(0xFF14141A),
            surface = bg, onSurface = Color(0xFF14141A),
            surfaceVariant = high, onSurfaceVariant = Color(0xFF5A5E6B),
            surfaceTint = if (white) primary else seed,
            surfaceContainerLowest = Color.White, surfaceContainerLow = soft,
            surfaceContainer = soft, surfaceContainerHigh = high, surfaceContainerHighest = highest,
            surfaceBright = Color.White, surfaceDim = highest,
            outline = mix(seed, Color(0xFFA8AAB6), 0.14f), outlineVariant = line,
            inverseSurface = Color(0xFF14141A), inverseOnSurface = Color.White,
        )
    }
}

/** The raw accent (the badge and search-field colour of the mockups), also on the light theme. */
val LocalAccent = staticCompositionLocalOf { Color(0xFFFFC230) }

/** Overview and body copy: between full-strength text and the muted grey (the mockups' "sub"). */
val ColorScheme.subText: Color get() = if (onSurface.luminance() > 0.5f) Color(0xFFC9CBD6) else Color(0xFF3A3D48)

private val PlundarrShapes = Shapes(
    extraSmall = RoundedCornerShape(10.dp),   // text fields, menus
    small = RoundedCornerShape(14.dp),        // chips
    medium = RoundedCornerShape(14.dp),       // cards
    large = RoundedCornerShape(24.dp),        // sheets
    extraLarge = RoundedCornerShape(30.dp),   // dialogs
)

private fun typography(): Typography {
    val t = Typography()
    fun androidx.compose.ui.text.TextStyle.inter(size: Int, weight: FontWeight, spacing: Float = 0f, line: Float = 1.3f) =
        copy(fontFamily = Inter, fontSize = size.sp, fontWeight = weight, letterSpacing = (size * spacing).sp, lineHeight = (size * line).sp)
    // The mockups' type scale (Inter): 32 bold page titles, 24 bold screen titles, 16 medium rows,
    // 15 semibold item titles, 14 body, 13 chips and small labels, 12 captions.
    return t.copy(
        displayLarge = t.displayLarge.inter(40, FontWeight.Bold, -0.02f, 1.15f),
        displayMedium = t.displayMedium.inter(36, FontWeight.Bold, -0.02f, 1.15f),
        displaySmall = t.displaySmall.inter(32, FontWeight.Bold, -0.02f, 1.15f),
        headlineLarge = t.headlineLarge.inter(30, FontWeight.Bold, -0.02f, 1.2f),
        headlineMedium = t.headlineMedium.inter(28, FontWeight.Bold, -0.015f, 1.2f),
        headlineSmall = t.headlineSmall.inter(24, FontWeight.Bold, -0.01f, 1.25f),
        titleLarge = t.titleLarge.inter(20, FontWeight.Bold, -0.01f, 1.25f),
        titleMedium = t.titleMedium.inter(16, FontWeight.SemiBold),
        titleSmall = t.titleSmall.inter(15, FontWeight.SemiBold),
        bodyLarge = t.bodyLarge.inter(16, FontWeight.Normal, 0f, 1.45f),
        bodyMedium = t.bodyMedium.inter(14, FontWeight.Normal, 0f, 1.45f),
        bodySmall = t.bodySmall.inter(13, FontWeight.Normal, 0f, 1.4f),
        labelLarge = t.labelLarge.inter(14, FontWeight.SemiBold),
        labelMedium = t.labelMedium.inter(13, FontWeight.Medium),
        labelSmall = t.labelSmall.inter(12, FontWeight.Medium),
    )
}

/**
 * The video player's theme: always dark, with the accent picked in Appearance (or the wallpaper's), so the
 * seek bar, ticks, switches and the side panel match the rest of the app.
 */
@Composable
fun PlayerTheme(content: @Composable () -> Unit) {
    val appearance by ThemePrefs.appearance.collectAsState()
    val ctx = LocalContext.current
    val seed = if (appearance.accent == Accent.DYNAMIC && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) dynamicDarkColorScheme(ctx).primary else appearance.seed
    val scheme = schemeFrom(seed, if (appearance.mode == ThemeMode.AMOLED) ThemeMode.AMOLED else ThemeMode.DARK, true)
    CompositionLocalProvider(LocalIsDark provides true, LocalAccent provides scheme.surfaceTint) {
        MaterialTheme(colorScheme = scheme, shapes = PlundarrShapes, typography = typography(), content = content)
    }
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
        val seed = appearance.seed
        schemeFrom(seed, appearance.mode, dark)
    }
    val accent = scheme.surfaceTint
    CompositionLocalProvider(LocalIsDark provides dark, LocalAccent provides accent) {
        MaterialTheme(colorScheme = scheme, shapes = PlundarrShapes, typography = typography(), content = content)
    }
}
