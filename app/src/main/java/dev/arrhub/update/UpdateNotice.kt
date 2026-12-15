package dev.arrhub.update

import android.content.Context
import android.widget.Toast

/**
 * A brief "Plundarr updated to X" popup the first time the app opens after an update was installed
 * (from Settings > Updates or a downloaded APK). A fresh install stays quiet.
 */
object UpdateNotice {
    private const val PREFS = "update_notice"
    private const val SEEN = "seen_update_time"

    fun showIfUpdated(context: Context) {
        val info = runCatching { context.packageManager.getPackageInfo(context.packageName, 0) }.getOrNull() ?: return
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (prefs.getLong(SEEN, -1L) == info.lastUpdateTime) return
        prefs.edit().putLong(SEEN, info.lastUpdateTime).apply()
        if (info.lastUpdateTime > info.firstInstallTime) {
            Toast.makeText(context, "Plundarr updated to ${info.versionName}", Toast.LENGTH_LONG).show()
        }
    }
}
