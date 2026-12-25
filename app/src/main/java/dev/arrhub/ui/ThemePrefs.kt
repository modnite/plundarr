package dev.arrhub.ui

import android.content.Context
import androidx.compose.ui.graphics.Color
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class ThemeMode(val label: String) { SYSTEM("Auto"), LIGHT("Light"), DARK("Dark"), AMOLED("AMOLED") }

/**
 * Accent choices. CUSTOM is "Your choice": any colour, picked with the hue and shade bars in Settings.
 * DYNAMIC follows the wallpaper on Android 12+ (falls back to White before that); it is now a switch inside
 * the "Your choice" sheet, so the old stored value keeps working.
 */
enum class Accent(val label: String, val seed: Color) {
    WHITE("White", Color.White),
    GOLD("Gold", Color(0xFFFFC230)),
    SKY("Sky", Color(0xFF35C5F4)),
    VIOLET("Violet", Color(0xFF9B5CF6)),
    JELLY("Jelly", Color(0xFF00A4DC)),
    EMERALD("Emerald", Color(0xFF2ECC8F)),
    CORAL("Coral", Color(0xFFFF7A59)),
    ROSE("Rose", Color(0xFFF2557A)),
    DYNAMIC("Wallpaper", Color(0xFF8E8E9A)),
    CUSTOM("Your own", Color(0xFF8E8E9A)),
}

/**
 * The "Your choice" colour from its two bars: [hue] in degrees, [shade] 0 (pale) .. 0.5 (full colour) .. 1 (deep).
 */
fun customAccent(hue: Float, shade: Float): Color {
    val base = Color.hsv(((hue % 360f) + 360f) % 360f, 0.82f, 1f)
    val s = shade.coerceIn(0f, 1f)
    return if (s <= 0.5f) androidx.compose.ui.graphics.lerp(Color.White, base, 0.25f + 0.75f * (s / 0.5f))
    else androidx.compose.ui.graphics.lerp(base, Color.Black, 0.7f * ((s - 0.5f) / 0.5f))
}

data class Appearance(
    val mode: ThemeMode = ThemeMode.AMOLED,
    val accent: Accent = Accent.WHITE,
    val customHue: Float = 200f,
    val customShade: Float = 0.5f,
) {
    /** The colour the theme is built from (the wallpaper's own colour is looked up by the theme). */
    val seed: Color get() = when (accent) {
        Accent.CUSTOM -> customAccent(customHue, customShade)
        Accent.DYNAMIC -> Accent.WHITE.seed
        else -> accent.seed
    }
}

/** Appearance settings, kept on this phone only (not part of backups). */
object ThemePrefs {
    private const val FILE = "plundarr_appearance"
    private val state = MutableStateFlow(Appearance())
    val appearance: StateFlow<Appearance> = state.asStateFlow()
    private var ctx: Context? = null

    fun init(context: Context) {
        val app = context.applicationContext
        ctx = app
        val p = app.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        state.value = Appearance(
            mode = runCatching { ThemeMode.valueOf(p.getString("mode", null)!!) }.getOrDefault(ThemeMode.AMOLED),
            accent = runCatching { Accent.valueOf(p.getString("accent", null)!!) }.getOrDefault(Accent.WHITE),
            customHue = p.getFloat("customHue", 200f),
            customShade = p.getFloat("customShade", 0.5f),
        )
    }

    fun set(a: Appearance) {
        state.value = a
        ctx?.getSharedPreferences(FILE, Context.MODE_PRIVATE)?.edit()
            ?.putString("mode", a.mode.name)?.putString("accent", a.accent.name)
            ?.putFloat("customHue", a.customHue)?.putFloat("customShade", a.customShade)?.apply()
    }
}

/** "Text size" in Settings: Normal, Large or Extra large, on top of the phone's own font size. */
enum class TextSize(val label: String, val scale: Float) {
    NORMAL("Normal", 1f), LARGE("Large", 1.15f), EXTRA("Extra large", 1.3f);

    companion object {
        private const val KEY = "textSize"
        private fun prefs(ctx: Context) = ctx.getSharedPreferences("plundarr_appearance", Context.MODE_PRIVATE)
        fun load(ctx: Context): TextSize = entries.getOrElse(prefs(ctx).getInt(KEY, 0)) { NORMAL }

        /** Saves it and draws the screen again in the new size. */
        fun set(activity: android.app.Activity, size: TextSize) {
            prefs(activity).edit().putInt(KEY, size.ordinal).commit()
            activity.recreate()
        }

        /** Call from attachBaseContext: every window of the activity, sheets included, then uses the size. */
        fun apply(activity: android.view.ContextThemeWrapper, base: Context) {
            val size = load(base)
            if (size == NORMAL) return
            val system = base.resources.configuration.fontScale.takeIf { it > 0f } ?: 1f
            activity.applyOverrideConfiguration(android.content.res.Configuration().apply { fontScale = (system * size.scale).coerceAtMost(maxOf(system, 1.7f)) })
        }
    }
}
