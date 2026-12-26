package dev.arrhub.auth

import android.content.Context
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull

/**
 * App settings that go in backups: appearance (theme, accent), library layout, and which
 * notifications are on. Stored per SharedPreferences file, only the keys listed here, so
 * bookkeeping (what's already been notified, etc.) never travels between devices.
 */
object AppSettings {
    /** Prefs file to the keys (or key prefixes ending in '*') that are backed up. */
    private val FILES = mapOf(
        "plundarr_appearance" to listOf("mode", "accent", "customHue", "customShade", "textSize"),
        "look" to listOf("manage"),
        "library_layout" to listOf("view", "size_*", "look_*"),
        "notifications" to listOf("master", "on_*"),
        // Without this a copied server at a home name would be refused by the new device.
        dev.arrhub.api.ServerTrust.PREFS to listOf("ca:*", "tv:*"),
    )

    private fun wanted(file: String, key: String) =
        FILES[file].orEmpty().any { if (it.endsWith("*")) key.startsWith(it.dropLast(1)) else key == it }

    /** Current settings, as file -> key -> value. Empty files are left out. */
    fun snapshot(context: Context): Map<String, Map<String, JsonElement>> =
        FILES.keys.associateWith { file ->
            context.getSharedPreferences(file, Context.MODE_PRIVATE).all
                .filterKeys { wanted(file, it) }
                .mapNotNull { (k, v) ->
                    when (v) {
                        is String -> k to JsonPrimitive(v)
                        is Boolean -> k to JsonPrimitive(v)
                        is Int -> k to JsonPrimitive(v)
                        is Long -> k to JsonPrimitive(v)
                        is Float -> k to JsonPrimitive(v)
                        else -> null
                    }
                }.toMap()
        }.filterValues { it.isNotEmpty() }

    /** Writes backed-up settings over the current ones. Unknown files or keys are ignored. */
    fun apply(context: Context, settings: Map<String, Map<String, JsonElement>>) {
        settings.forEach { (file, values) ->
            if (file !in FILES) return@forEach
            val edit = context.getSharedPreferences(file, Context.MODE_PRIVATE).edit()
            values.forEach { (k, v) ->
                if (!wanted(file, k)) return@forEach
                val p = v as? JsonPrimitive ?: return@forEach
                when {
                    // The colour of "Your choice": always fractions, also when they arrive as "200".
                    k == "customHue" || k == "customShade" -> p.floatOrNull?.let { edit.putFloat(k, it) }
                    p.isString -> edit.putString(k, p.content)
                    p.booleanOrNull != null -> edit.putBoolean(k, p.booleanOrNull!!)
                    p.intOrNull != null -> edit.putInt(k, p.intOrNull!!)
                    p.longOrNull != null -> edit.putLong(k, p.longOrNull!!)
                }
            }
            edit.commit()
        }
        // Pick up the restored theme straight away, and match background checks to the restored switches.
        dev.arrhub.ui.ThemePrefs.init(context)
        dev.arrhub.ui.ManageButtons.reload(context)
        dev.arrhub.api.ServerTrust.load(context)
        runCatching { dev.arrhub.notify.Notifier.schedule(context) }
    }
}
