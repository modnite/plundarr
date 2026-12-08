package dev.arrhub.jellyfin

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.view.ContextThemeWrapper
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cast
import androidx.compose.material.icons.filled.CastConnected
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.mediarouter.app.MediaRouteChooserDialog
import androidx.mediarouter.app.MediaRouteControllerDialog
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
 * Cast button that opens the device picker (or, while casting, the cast controls).
 *
 * Plundarr draws its own button instead of Google's MediaRouteButton: that one hides or stops
 * responding when the app runs on an external display (Samsung DeX, desktop mode), because it ties
 * itself to the phone screen's window. Opening the dialogs from the player's own activity works on any display.
 */
@Composable
fun CastButton(modifier: Modifier = Modifier, connected: Boolean = false) {
    val ctx = LocalContext.current
    IconButton(onClick = { openCastPicker(ctx) }, modifier = modifier) {
        Icon(
            if (connected) Icons.Filled.CastConnected else Icons.Filled.Cast,
            contentDescription = if (connected) "Casting" else "Cast",
            tint = androidx.compose.ui.graphics.Color.White,
        )
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

/** Shows the cast device list, or the controls for the device already in use. */
fun openCastPicker(context: Context) {
    val activity = context.findActivity() ?: return
    val selector = castContextOrNull(activity)?.mergedSelector ?: return
    val themed = ContextThemeWrapper(activity, androidx.appcompat.R.style.Theme_AppCompat)
    val route = MediaRouter.getInstance(activity).selectedRoute
    runCatching {
        if (route.isDefault || !route.matchesSelector(selector)) {
            MediaRouteChooserDialog(themed).apply { routeSelector = selector }.show()
        } else {
            MediaRouteControllerDialog(themed).show()
        }
    }
}
