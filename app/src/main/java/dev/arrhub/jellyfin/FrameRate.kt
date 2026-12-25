package dev.arrhub.jellyfin

import android.app.Activity
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Display
import dev.arrhub.tv.isTv
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Runs the TV at a refresh rate the video divides into. Films are 24 frames a second; on a screen refreshing 60 times
 * a second every other frame stays up longer, so movement looks uneven. TVs only: phones adapt by themselves.
 */
internal object FrameRate {
    private const val TAG = "PlundarrFps"
    /** 23.976 on a 24 Hz screen is off by 0.1%, one repeated frame every 40 seconds. Anything further off shows. */
    private const val TOLERANCE = 0.002f

    /** How far [refresh] is from the nearest whole multiple of [fps], as a fraction. */
    fun error(refresh: Float, fps: Float): Float {
        val times = (refresh / fps).roundToInt()
        return if (times < 1) 1f else abs(refresh / (fps * times) - 1f)
    }

    /** The rate to use for [fps], or null when the screen should stay as it is: already even, or nothing suits. */
    fun pick(fps: Float, current: Float, available: List<Float>): Float? {
        if (fps !in 10f..121f || error(current, fps) <= TOLERANCE) return null
        // The closest match; of equally good ones the fastest, so the menus stay smooth.
        return available.filter { error(it, fps) <= TOLERANCE }
            .minWithOrNull(compareBy<Float> { (error(it, fps) * 2_000).roundToInt() }.thenByDescending { it })
    }

    private fun screen(activity: Activity): Display? =
        if (Build.VERSION.SDK_INT >= 30) activity.display
        else @Suppress("DEPRECATION") activity.windowManager.defaultDisplay

    /**
     * Switches the TV for a video of [fps] and waits until the picture is back (the screen goes black for a moment).
     * Returns at once when nothing has to change. The TV goes back to its own rate when the player closes.
     */
    suspend fun match(activity: Activity, fps: Float?) {
        if (fps == null || !activity.isTv()) return
        val manager = activity.getSystemService(DisplayManager::class.java) ?: return
        // "Match content frame rate" turned off in the TV's settings.
        if (Build.VERSION.SDK_INT >= 31 && manager.matchContentFrameRateUserPreference == DisplayManager.MATCH_CONTENT_FRAMERATE_NEVER) return
        val display = screen(activity) ?: return
        val now = display.mode
        val same = display.supportedModes.filter { it.physicalWidth == now.physicalWidth && it.physicalHeight == now.physicalHeight }
        val rate = pick(fps, now.refreshRate, same.map { it.refreshRate }) ?: return
        val target = same.first { it.refreshRate == rate }
        Log.i(TAG, "video $fps fps: screen from ${now.refreshRate} to $rate Hz")
        activity.window.attributes = activity.window.attributes.apply { preferredDisplayModeId = target.modeId }
        val changed = withTimeoutOrNull(2_500) {
            suspendCancellableCoroutine { waiting ->
                val listener = object : DisplayManager.DisplayListener {
                    override fun onDisplayAdded(id: Int) {}
                    override fun onDisplayRemoved(id: Int) {}
                    override fun onDisplayChanged(id: Int) {
                        if (id == display.displayId && display.mode.modeId == target.modeId && waiting.isActive) {
                            manager.unregisterDisplayListener(this)
                            waiting.resume(true)
                        }
                    }
                }
                manager.registerDisplayListener(listener, Handler(Looper.getMainLooper()))
                waiting.invokeOnCancellation { manager.unregisterDisplayListener(listener) }
            }
        } ?: false
        // The TV itself needs a moment more to show a picture again.
        if (changed) delay(1_000) else Log.i(TAG, "the screen stayed at ${display.mode.refreshRate} Hz")
    }

    /** The screen's current and possible refresh rates, for the playback report. */
    fun describe(activity: Activity): String {
        val display = screen(activity) ?: return "unknown"
        val now = display.mode
        val rates = display.supportedModes.filter { it.physicalWidth == now.physicalWidth && it.physicalHeight == now.physicalHeight }
            .map { it.refreshRate }.distinct().sorted()
        // The TV's own "Match content frame rate" setting: 0 never, 1 only without a black screen, 2 always.
        val setting = if (Build.VERSION.SDK_INT >= 31) activity.getSystemService(DisplayManager::class.java)?.matchContentFrameRateUserPreference else null
        return "${now.physicalWidth}x${now.physicalHeight} at ${now.refreshRate} Hz (can do ${rates.joinToString()}; match setting $setting)"
    }
}
