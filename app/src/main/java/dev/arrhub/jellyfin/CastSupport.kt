package dev.arrhub.jellyfin

import android.content.Context
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cast
import androidx.compose.material.icons.filled.CastConnected
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.mediarouter.media.MediaRouter
import com.google.android.gms.cast.CastMediaControlIntent
import com.google.android.gms.cast.framework.CastContext
import com.google.android.gms.cast.framework.CastOptions
import com.google.android.gms.cast.framework.OptionsProvider
import com.google.android.gms.cast.framework.SessionProvider

/**
 * Chromecast setup. Uses Google's Default Media Receiver, which plays the stream Jellyfin prepares
 * for it (H.264/AAC, transcoded when needed). Declared in the manifest.
 */
class CastOptionsProvider : OptionsProvider {
    override fun getCastOptions(context: Context): CastOptions =
        CastOptions.Builder()
            .setReceiverApplicationId(CastMediaControlIntent.DEFAULT_MEDIA_RECEIVER_APPLICATION_ID)
            .setStopReceiverApplicationWhenEndingSession(true)
            .build()

    override fun getAdditionalSessionProviders(context: Context): List<SessionProvider>? = null
}

/** The cast context, or null on phones without Google Play services. */
fun castContextOrNull(context: Context): CastContext? =
    runCatching { CastContext.getSharedInstance(context.applicationContext) }.getOrNull()

/**
 * Cast button. Plundarr draws its own button and device list (the player's Cast panel) instead of Google's
 * MediaRouteButton and its stock dialogs: those look like plain Android, and the button hides or stops
 * responding on an external display (Samsung DeX, desktop mode).
 */
@Composable
fun CastButton(modifier: Modifier = Modifier, connected: Boolean = false, onClick: () -> Unit) {
    IconButton(onClick = onClick, modifier = modifier) {
        Icon(
            if (connected) dev.arrhub.ui.Glyph.Cast else dev.arrhub.ui.Glyph.Cast,
            contentDescription = if (connected) "Casting" else "Cast",
            tint = if (connected) playerAccent else androidx.compose.ui.graphics.Color.White,
        )
    }
}

/** Name of the Chromecast in use, or null when not casting. */
@Composable
fun castDeviceName(casting: Boolean): String? {
    val ctx = LocalContext.current
    return remember(casting) { runCatching { MediaRouter.getInstance(ctx).selectedRoute.takeIf { !it.isDefault }?.name }.getOrNull() }
}

/** Ends casting; the video goes on here. */
internal fun stopCasting(ctx: android.content.Context) = androidx.mediarouter.media.MediaRouter.getInstance(ctx).unselect(androidx.mediarouter.media.MediaRouter.UNSELECT_REASON_STOPPED)
