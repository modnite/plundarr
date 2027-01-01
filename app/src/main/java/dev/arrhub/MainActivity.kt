package dev.arrhub

import dev.arrhub.tv.isTv
import android.app.SearchManager
import android.content.Intent
import android.graphics.Color
import android.view.KeyEvent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.DisposableEffect
import dev.arrhub.tv.PendingSearch
import dev.arrhub.tv.SearchRequest
import dev.arrhub.ui.AppRoot
import dev.arrhub.ui.ArrTheme
import dev.arrhub.ui.LocalIsDark
import dev.arrhub.ui.ThemePrefs

/** Whether a first page has been drawn; until then the opening screen stays. */
object Opening { @Volatile var done = false }

class MainActivity : ComponentActivity() {
    override fun attachBaseContext(newBase: android.content.Context) {
        super.attachBaseContext(newBase)
        dev.arrhub.ui.TextSize.apply(this, newBase)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AppGraph.init(this)
        dev.arrhub.api.LastSeen.readEarly()
        ThemePrefs.init(this)
        dev.arrhub.notify.Notifier.createChannels(this)
        dev.arrhub.notify.Notifier.schedule(this)
        handleSearchIntent(intent)
        dev.arrhub.update.UpdateNotice.showIfUpdated(applicationContext)
        enableEdgeToEdge()
        // The Compose page paints its own background edge to edge (TvApp's Surface, AppRoot's root box on
        // phones), so the window's background would only be painted over: one full-screen fill less per frame
        // for a slow GPU, on TVs and weaker phones alike.
        window.setBackgroundDrawable(null)
        setContent {
            ArrTheme {
                // Status/navigation bar icons follow the app's own light/dark choice, not just the system's.
                val dark = LocalIsDark.current
                DisposableEffect(dark) {
                    val style = if (dark) SystemBarStyle.dark(Color.TRANSPARENT)
                    else SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
                    enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
                    onDispose { }
                }
                dev.arrhub.tv.TvProviders {
                    // One APK: TVs get the TV-first interface, phones and tablets the touch one.
                    if (dev.arrhub.tv.LocalIsTv.current) dev.arrhub.tv.ui.TvApp(AppGraph.credentialStore)
                    else AppRoot(AppGraph.credentialStore)
                }
            }
        }
        untrim = SemanticsTrim.install(this)
        keepOpening()
    }

    /** The parrot stays up until the first page is there, so that no empty one comes in between. Two seconds at most. */
    private fun keepOpening() {
        val until = android.os.SystemClock.uptimeMillis() + 2000
        val page = window.decorView
        page.viewTreeObserver.addOnPreDrawListener(object : android.view.ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                val done = Opening.done || android.os.SystemClock.uptimeMillis() > until
                if (done) page.viewTreeObserver.removeOnPreDrawListener(this) else page.postInvalidateDelayed(8)
                return done
            }
        })
    }

    override fun onStart() {
        super.onStart()
        lifecycleScope.launch { dev.arrhub.auth.SafeAddress.check { lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED) } }
        lifecycleScope.launch { dev.arrhub.auth.OwnKey.check() }
    }

    private var untrim: () -> Unit = {}

    override fun onResume() {
        super.onResume()
        SemanticsTrim.reapply(this)
    }

    override fun onDestroy() {
        untrim()
        super.onDestroy()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleSearchIntent(intent)
    }

    /** "Search Plundarr for …" from the system/Assistant, or a voice search handed to the app. */
    private fun handleSearchIntent(intent: Intent?) {
        // "Plundarr X is out" notification: go straight to Settings, where the update is.
        if (intent?.getBooleanExtra(dev.arrhub.notify.Notifier.EXTRA_OPEN_SETTINGS, false) == true) {
            intent.removeExtra(dev.arrhub.notify.Notifier.EXTRA_OPEN_SETTINGS)
            dev.arrhub.ui.PendingSettings.open.value = true
        }
        // Download notification: open the Downloads page.
        if (intent?.action == dev.arrhub.jellyfin.DownloadNotices.ACTION_OPEN_DOWNLOADS) {
            intent.action = null
            dev.arrhub.ui.PendingSettings.downloads.value = true
        }
        if (intent?.action != Intent.ACTION_SEARCH && intent?.action != "com.google.android.gms.actions.SEARCH_ACTION") return
        val q = intent.getStringExtra(SearchManager.QUERY)?.trim().orEmpty()
        PendingSearch.post(if (q.isNotEmpty()) SearchRequest.Query(q) else SearchRequest.Listen)
    }

    /** The remote's search button (and a keyboard's) opens the Add tab and starts listening. */
    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_SEARCH) {
            PendingSearch.post(SearchRequest.Listen)
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onSearchRequested(): Boolean {
        PendingSearch.post(SearchRequest.Listen)
        return true
    }
}
