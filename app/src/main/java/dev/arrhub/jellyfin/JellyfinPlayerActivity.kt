package dev.arrhub.jellyfin

import android.app.PendingIntent
import android.app.PictureInPictureParams
import android.app.RemoteAction
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Bundle
import android.util.Rational
import android.view.WindowManager
import androidx.activity.compose.setContent
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import dev.arrhub.AppGraph
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.collectLatest

/**
 * Full-screen Jellyfin player: Plundarr's own controls (subtitles, delay, audio, speed), picture-in-picture,
 * Chromecast and Jellyfin SyncPlay. The work happens in [PlayerController]; this class handles the window.
 */
class JellyfinPlayerActivity : AppCompatActivity() {

    companion object {
        private const val EXTRA_ITEM = "item"
        private const val EXTRA_START = "start"
        private const val ACTION_PIP = "dev.arrhub.jellyfin.PIP_CONTROL"
        private const val EXTRA_CMD = "cmd"
        private const val CMD_BACK = 1
        private const val CMD_TOGGLE = 2
        private const val CMD_FORWARD = 3

        /** Intent that resumes [itemId] in Plundarr's player (used by "Ready to watch" notifications). */
        fun intent(context: Context, itemId: String): Intent =
            Intent(context, JellyfinPlayerActivity::class.java).putExtra(EXTRA_ITEM, itemId)

        /** [startTicks] null = resume from Jellyfin's saved position; 0 = from the beginning. */
        fun start(context: Context, itemId: String, startTicks: Long? = null) {
            context.startActivity(Intent(context, JellyfinPlayerActivity::class.java).apply {
                putExtra(EXTRA_ITEM, itemId)
                startTicks?.let { putExtra(EXTRA_START, it) }
                if (context !is android.app.Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            })
        }
    }

    private lateinit var controller: PlayerController
    private var inPip by mutableStateOf(false)
    /** Android TV / Google TV: driven by a remote, and picture-in-picture is off (most TVs don't support it). */
    private val isTv by lazy { packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK) }
    private val pipSupported by lazy { !isTv && packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE) }

    private val pipReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.getIntExtra(EXTRA_CMD, 0)) {
                CMD_BACK -> controller.seekBy(-10_000)
                CMD_TOGGLE -> controller.togglePlay()
                CMD_FORWARD -> controller.seekBy(30_000)
            }
        }
    }

    /** True in Samsung DeX, Android desktop windowing, or when shown on an external display. */
    private fun onDesktop(): Boolean {
        val external = runCatching {
            (if (Build.VERSION.SDK_INT >= 30) display else @Suppress("DEPRECATION") windowManager.defaultDisplay)
                ?.displayId != android.view.Display.DEFAULT_DISPLAY
        }.getOrDefault(false)
        return external || dev.arrhub.ui.isDesktopMode(this)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AppGraph.init(this)
        controller = PlayerController(this)
        // Landscape on the phone's own screen. In Samsung DeX, desktop mode or on another display the
        // window is left free, so it can be resized and maximised like any desktop app.
        if (!isTv && !onDesktop()) requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        hideSystemBars()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        ContextCompat.registerReceiver(this, pipReceiver, IntentFilter(ACTION_PIP), ContextCompat.RECEIVER_NOT_EXPORTED)

        setContent {
            MaterialTheme(colorScheme = darkColorScheme(primary = JellyfinAccent)) {
                // TV: same clear focus ring as the rest of the app (menus, chips, radio rows).
                dev.arrhub.tv.TvProviders {
                    PlayerScreen(controller, inPip = inPip, onBack = { finish() }, onPip = { enterPip() }, isTv = isTv, pipSupported = pipSupported)
                }
            }
        }
        // Keep the picture-in-picture buttons (and auto-enter) in step with play/pause.
        lifecycleScope.launch { snapshotFlow { controller.isPlaying }.collect { updatePipParams() } }
        // Keep the screen (phone or TV) awake while a video plays, and for 10 minutes after pausing or while
        // it buffers, so it never sleeps mid-episode. The window flag works whatever view is on screen.
        lifecycleScope.launch {
            snapshotFlow { controller.isPlaying }.collectLatest { playing ->
                window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                if (!playing) {
                    kotlinx.coroutines.delay(10 * 60_000L)
                    window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                }
            }
        }

        openFrom(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        controller.stopReport()
        openFrom(intent)
    }

    private fun openFrom(intent: Intent) {
        val itemId = intent.getStringExtra(EXTRA_ITEM) ?: return finish()
        val startTicks = if (intent.hasExtra(EXTRA_START)) intent.getLongExtra(EXTRA_START, 0) else null
        controller.start(itemId, startTicks)
    }

    private fun hideSystemBars() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemBars()
    }

    // ---- Picture-in-picture ----

    private fun pipParams(): PictureInPictureParams {
        val size = controller.exo?.videoSize
        val ratio = if (size != null && size.width > 0 && size.height > 0) {
            val r = size.width.toFloat() * size.pixelWidthHeightRatio / size.height
            // Android only accepts ratios between 1:2.39 and 2.39:1.
            Rational((r.coerceIn(0.42f, 2.38f) * 1000).toInt(), 1000)
        } else Rational(16, 9)
        fun action(cmd: Int, icon: Int, title: String) = RemoteAction(
            Icon.createWithResource(this, icon), title, title,
            PendingIntent.getBroadcast(
                this, cmd, Intent(ACTION_PIP).setPackage(packageName).putExtra(EXTRA_CMD, cmd),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            ),
        )
        val playing = controller.isPlaying
        return PictureInPictureParams.Builder()
            .setAspectRatio(ratio)
            .setActions(listOf(
                action(CMD_BACK, android.R.drawable.ic_media_rew, "Back 10 seconds"),
                if (playing) action(CMD_TOGGLE, android.R.drawable.ic_media_pause, "Pause")
                else action(CMD_TOGGLE, android.R.drawable.ic_media_play, "Play"),
                action(CMD_FORWARD, android.R.drawable.ic_media_ff, "Forward 30 seconds"),
            ))
            .apply {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    // Swiping home while a video plays drops it into a small window, like other video apps.
                    setAutoEnterEnabled(playing && !controller.casting)
                    setSeamlessResizeEnabled(true)
                }
            }
            .build()
    }

    private fun updatePipParams() {
        if (!::controller.isInitialized || !pipSupported) return
        runCatching { setPictureInPictureParams(pipParams()) }
    }

    private fun enterPip() {
        if (controller.casting || !pipSupported) return
        runCatching { enterPictureInPictureMode(pipParams()) }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        // Before Android 12 there's no auto-enter, so do it by hand when leaving mid-video.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S && pipSupported && controller.isPlaying && !controller.casting) enterPip()
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        inPip = isInPictureInPictureMode
        // The small window was swiped away: the activity is stopped, so close the player.
        if (!isInPictureInPictureMode && !lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) finish()
    }

    override fun onStop() {
        super.onStop()
        // Keep playing on the TV when casting; otherwise pause when the player isn't visible.
        if (!controller.casting && !isInPictureInPictureMode) {
            controller.pause()
            controller.reportPausedNow()
        }
    }

    override fun onDestroy() {
        runCatching { unregisterReceiver(pipReceiver) }
        controller.release()
        super.onDestroy()
    }
}
