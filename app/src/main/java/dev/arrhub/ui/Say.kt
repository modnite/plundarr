package dev.arrhub.ui

import android.app.ActivityManager
import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.util.TypedValue
import android.view.Gravity
import android.widget.TextView
import android.widget.Toast
import dev.arrhub.R

/**
 * A short message over whatever is open, a dialog included. Android draws its own messages as a pill with the app's
 * icon; this one is a flat card with Plundarr's corners and letters. A message that comes while another app is in
 * front stays Android's own, the only kind it lets through then.
 */
@Suppress("DEPRECATION")
internal fun say(context: Context, text: String) {
    val app = context.applicationContext
    val me = ActivityManager.RunningAppProcessInfo().also { ActivityManager.getMyMemoryState(it) }
    if (me.importance > ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE) { Toast.makeText(app, text, Toast.LENGTH_LONG).show(); return }
    val res = app.resources
    fun dp(n: Int) = (n * res.displayMetrics.density).toInt()
    val light = when (ThemePrefs.appearance.value.mode.name) {
        "LIGHT" -> true
        "DARK", "AMOLED" -> false
        else -> res.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK != Configuration.UI_MODE_NIGHT_YES
    }
    val tv = res.configuration.uiMode and Configuration.UI_MODE_TYPE_MASK == Configuration.UI_MODE_TYPE_TELEVISION
    val card = TextView(app).apply {
        this.text = text
        setTextColor(if (light) Color.WHITE else Color.rgb(0x0B, 0x0B, 0x10))
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        if (Build.VERSION.SDK_INT >= 26) typeface = res.getFont(R.font.albert_600)
        setPadding(dp(16), dp(12), dp(16), dp(12))
        maxWidth = dp(420)
        background = GradientDrawable().apply { cornerRadius = dp(12).toFloat(); setColor(if (light) Color.rgb(0x14, 0x14, 0x1A) else Color.rgb(0xF5, 0xF5, 0xF5)) }
    }
    Toast(app).apply {
        duration = Toast.LENGTH_LONG
        view = card
        // Clear of the tabs along the bottom of a phone.
        setGravity(Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL, 0, dp(if (tv) 14 else 84))
    }.show()
}
