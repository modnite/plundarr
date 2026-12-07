package dev.arrhub.ui

import android.content.Context
import androidx.compose.ui.graphics.Color
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class ThemeMode(val label: String) { SYSTEM("Auto"), LIGHT("Light"), DARK("Dark"), AMOLED("AMOLED") }

/** Accent choices. DYNAMIC follows the wallpaper on Android 12+ (falls back to Gold before that). */
enum class Accent(val label: String, val seed: Color) {
    GOLD("Gold", Color(0xFFFFC230)),
    SKY("Sky", Color(0xFF35C5F4)),
    VIOLET("Violet", Color(0xFF9B5CF6)),
    JELLY("Jelly", Color(0xFF00A4DC)),
    EMERALD("Emerald", Color(0xFF2ECC8F)),
    CORAL("Coral", Color(0xFFFF7A59)),
    ROSE("Rose", Color(0xFFF2557A)),
    DYNAMIC("Wallpaper", Color(0xFF8E8E9A)),
}

data class Appearance(val mode: ThemeMode = ThemeMode.SYSTEM, val accent: Accent = Accent.GOLD)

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
            mode = runCatching { ThemeMode.valueOf(p.getString("mode", null)!!) }.getOrDefault(ThemeMode.SYSTEM),
            accent = runCatching { Accent.valueOf(p.getString("accent", null)!!) }.getOrDefault(Accent.GOLD),
        )
    }

    fun set(a: Appearance) {
        state.value = a
        ctx?.getSharedPreferences(FILE, Context.MODE_PRIVATE)?.edit()
            ?.putString("mode", a.mode.name)?.putString("accent", a.accent.name)?.apply()
    }
}
