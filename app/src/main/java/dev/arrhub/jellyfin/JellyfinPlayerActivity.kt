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
import androidx.media3.session.MediaSession
import dev.arrhub.tv.isTv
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
        /** The player on screen (or in the small window), so starting another one closes it. */
        private var current: java.lang.ref.WeakReference<JellyfinPlayerActivity>? = null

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
    /** This device's player options (phone extras: background play, full brightness, swipe gestures). */
    private var prefs by mutableStateOf<JellyfinConfig?>(null)
    /** Brightness set by swiping in this session (0..1); null = full brightness or the system level. */
    private var swipedBrightness by mutableStateOf<Float?>(null)
    private var session: MediaSession? = null
    private val backgroundPlay: Boolean get() = !isTv && prefs?.backgroundPlay == true
    /** Android TV / Google TV: driven by a remote, and picture-in-picture is off (most TVs don't support it). */
    private val isTv by lazy { isTv() }
    private val pipSupported by lazy { !isTv && packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE) }

    private val pipReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.getIntExtra(EXTRA_CMD, 0)) {
                CMD_BACK -> controller.skipBack()
                CMD_TOGGLE -> controller.togglePlay()
                CMD_FORWARD -> controller.skipForward()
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

    override fun attachBaseContext(newBase: android.content.Context) {
        super.attachBaseContext(newBase)
        dev.arrhub.ui.TextSize.apply(this, newBase)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AppGraph.init(this)
        // One player at a time: a player left in the small picture-in-picture window (or playing in the
        // background) closes when you start another title, instead of both playing and saving progress.
        current?.get()?.takeIf { it !== this && !it.isFinishing }?.finish()
        current = java.lang.ref.WeakReference(this)
        // Started straight from a notification or cast session the main screen may not have run yet.
        dev.arrhub.ui.ThemePrefs.init(this)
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
            // Coloured parts (seek bar, selected pills, toggles, bubbles) follow the accent picked in Appearance.
            dev.arrhub.ui.PlayerTheme {
                // TV: same clear focus ring as the rest of the app (menus, chips, radio rows).
                dev.arrhub.tv.TvProviders {
                    val p = prefs
                    PlayerScreen(
                        controller, inPip = inPip, onBack = { finish() }, onPip = { enterPip() }, isTv = isTv, pipSupported = pipSupported,
                        phone = if (isTv || p == null) null else PhoneExtras(
                            fullBrightness = p.fullBrightness && swipedBrightness == null,
                            onToggleBrightness = ::toggleFullBrightness,
                            swipeBrightnessVolume = p.swipeBrightnessVolume, swipeSeek = p.swipeSeek,
                            brightness = { currentBrightness() }, onBrightness = { swipedBrightness = it },
                        ),
                    )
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

        lifecycleScope.launch { AppGraph.jellyfinStore.config.collect { controller.autoSkip = it?.autoSkip == true } }
        // Phone extras follow Settings > Jellyfin live (and the player's own brightness button).
        if (!isTv) lifecycleScope.launch { AppGraph.jellyfinStore.config.collect { prefs = it } }
        // Window brightness: a swiped level wins, then full brightness, else the system's own. Never in the small window.
        lifecycleScope.launch {
            snapshotFlow { Triple(prefs?.fullBrightness == true && !isTv, swipedBrightness, inPip) }.collect { (full, swiped, pip) ->
                window.attributes = window.attributes.apply {
                    screenBrightness = when {
                        pip -> WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
                        swiped != null -> swiped.coerceIn(0.01f, 1f)
                        full -> WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_FULL
                        else -> WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
                    }
                }
            }
        }
        // Background play: a media session (notification, lock screen and headset controls) for as long as it is on.
        if (!isTv) lifecycleScope.launch {
            snapshotFlow { controller.exo to backgroundPlay }.collect { (exo, on) -> updateSession(exo, on) }
        }

        openFrom(intent)
    }

    private fun currentBrightness(): Float {
        swipedBrightness?.let { return it }
        if (prefs?.fullBrightness == true) return 1f
        // The system level, roughly (0..255 on most phones).
        val sys = runCatching { android.provider.Settings.System.getInt(contentResolver, android.provider.Settings.System.SCREEN_BRIGHTNESS) }.getOrNull()
        return ((sys ?: 128) / 255f).coerceIn(0.01f, 1f)
    }

    private fun toggleFullBrightness() {
        val p = prefs ?: return
        val turnOn = !(p.fullBrightness && swipedBrightness == null)
        swipedBrightness = null
        prefs = p.copy(fullBrightness = turnOn)
        controller.toast = if (turnOn) "Full brightness on" else "Full brightness off"
        lifecycleScope.launch {
            AppGraph.jellyfinStore.current()?.let { AppGraph.jellyfinStore.save(it.copy(fullBrightness = turnOn)) }
        }
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    private fun updateSession(exo: androidx.media3.exoplayer.ExoPlayer?, on: Boolean) {
        if (on && exo != null) {
            if (session?.player === exo) return
            releaseSession()
            // Keeps the CPU and Wi-Fi awake while the sound plays with the screen off.
            exo.setWakeMode(androidx.media3.common.C.WAKE_MODE_NETWORK)
            val open = PendingIntent.getActivity(
                this, 0, Intent(this, JellyfinPlayerActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            // The picture in the notification comes from the same server, which may have a home certificate only Plundarr's own client knows.
            val pictures = androidx.media3.datasource.DataSourceBitmapLoader.Builder(this)
                .setDataSourceFactory(androidx.media3.datasource.okhttp.OkHttpDataSource.Factory(dev.arrhub.api.ArrHttp.client)).build()
            session = MediaSession.Builder(this, exo).setId("plundarr-player").setSessionActivity(open)
                .setBitmapLoader(androidx.media3.session.CacheBitmapLoader(pictures)).build().also {
                BackgroundPlayback.session = it
            }
            runCatching { startService(Intent(this, BackgroundPlayService::class.java)) }
        } else {
            exo?.setWakeMode(androidx.media3.common.C.WAKE_MODE_NONE)
            releaseSession()
        }
    }

    private fun releaseSession() {
        val s = session ?: return
        session = null
        if (BackgroundPlayback.session === s) BackgroundPlayback.session = null
        runCatching { stopService(Intent(this, BackgroundPlayService::class.java)) }
        s.release()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // The media notification only brings the player back to the front.
        if (!intent.hasExtra(EXTRA_ITEM)) return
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

    override fun onStart() {
        super.onStart()
        setVideoInBackground(false)
        // Back in front: a subtitle that failed to load while away (no network, phone asleep) is fetched again.
        if (::controller.isInitialized) controller.ensureSubtitles(force = true)
    }

    override fun onStop() {
        super.onStop()
        // Keep playing on the TV when casting, and on the phone with background play on; otherwise pause
        // when the player isn't visible.
        if (controller.casting || isInPictureInPictureMode) return
        if (backgroundPlay && session != null) {
            setVideoInBackground(true)
        } else {
            controller.pause()
            controller.reportPausedNow()
        }
    }

    /** With nothing on screen, stop decoding the picture (saves battery); it comes back on return. */
    private var videoOff = false
    private fun setVideoInBackground(off: Boolean) {
        val exo = controller.exo ?: return
        if (off == videoOff) return
        videoOff = off
        exo.trackSelectionParameters = exo.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(androidx.media3.common.C.TRACK_TYPE_VIDEO, off).build()
    }

    override fun onDestroy() {
        runCatching { unregisterReceiver(pipReceiver) }
        releaseSession()
        controller.release()
        super.onDestroy()
    }
}
