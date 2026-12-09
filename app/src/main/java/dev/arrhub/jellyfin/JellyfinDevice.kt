package dev.arrhub.jellyfin

import android.annotation.SuppressLint
import android.content.Context
import java.util.UUID

/**
 * The DeviceId this install sends to Jellyfin. Made once per install and kept in its own small prefs file,
 * outside the Jellyfin config, so it never travels in backups, QR sync, cloud backup or device transfer.
 *
 * Jellyfin cancels every other sign-in that uses the same DeviceId whenever someone signs in with it. Older
 * builds copied the id between phone and TV, so each sign-in signed the other device out. Builds before this
 * one sent [JellyfinConfig.deviceId]; that value is now only read from old data, never sent.
 */
object JellyfinDevice {
    private const val PREFS = "plundarr_device"
    private const val KEY = "jellyfin_device_id"

    @Volatile private var cached: String? = null

    fun init(context: Context) {
        if (cached == null) load(context.applicationContext)
    }

    /** This install's id. Falls back to the running app if [init] wasn't called yet. */
    val id: String
        get() = cached ?: load(appContext() ?: error("JellyfinDevice used before init"))

    @Synchronized
    private fun load(context: Context): String {
        cached?.let { return it }
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val id = prefs.getString(KEY, null) ?: ("plundarr-" + UUID.randomUUID().toString()).also {
            prefs.edit().putString(KEY, it).commit()
        }
        cached = id
        return id
    }

    @SuppressLint("PrivateApi")
    private fun appContext(): Context? = runCatching {
        Class.forName("android.app.ActivityThread").getMethod("currentApplication").invoke(null) as? Context
    }.getOrNull()
}
