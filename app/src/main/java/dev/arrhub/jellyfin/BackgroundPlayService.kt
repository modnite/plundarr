package dev.arrhub.jellyfin

import android.content.Intent
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService

/**
 * Phone background play (Settings > Jellyfin > Background play). The player screen owns the ExoPlayer and its
 * [MediaSession]; this service only publishes that session, so Android shows the media notification and keeps
 * the app running (as a media foreground service) while the sound plays with the screen off or another app open.
 */
@OptIn(UnstableApi::class)
class BackgroundPlayService : MediaSessionService() {

    override fun onCreate() {
        super.onCreate()
        val session = BackgroundPlayback.session
        if (session == null) stopSelf() else addSession(session)
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = BackgroundPlayback.session

    /** Swiping Plundarr away from recents stops the sound too. */
    override fun onTaskRemoved(rootIntent: Intent?) {
        BackgroundPlayback.session?.player?.pause()
        stopSelf()
    }
}

/** The one live player session, shared between the player screen and [BackgroundPlayService]. */
internal object BackgroundPlayback {
    @Volatile var session: MediaSession? = null
}
