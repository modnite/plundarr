package dev.arrhub.jellyfin

import android.content.Context
import android.graphics.Color
import android.view.ContextThemeWrapper
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import androidx.mediarouter.app.MediaRouteButton
import com.google.android.gms.cast.CastMediaControlIntent
import com.google.android.gms.cast.framework.CastButtonFactory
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

/** Google's standard cast button; opens the device picker. Hidden when casting isn't available. */
@Composable
fun CastButton(modifier: Modifier = Modifier) {
    AndroidView(
        modifier = modifier,
        factory = { ctx ->
            // MediaRouteButton needs an AppCompat theme; the dark one gives a white icon for the video overlay.
            MediaRouteButton(ContextThemeWrapper(ctx, androidx.appcompat.R.style.Theme_AppCompat)).also { button ->
                runCatching { CastButtonFactory.setUpMediaRouteButton(ctx.applicationContext, button) }
                button.setBackgroundColor(Color.TRANSPARENT)
            }
        },
    )
}
