package dev.arrhub.jellyfin

import android.graphics.Color
import androidx.media3.cast.DefaultMediaItemConverter
import androidx.media3.cast.MediaItemConverter
import androidx.media3.common.MediaItem
import com.google.android.gms.cast.MediaInfo
import com.google.android.gms.cast.MediaQueueItem
import com.google.android.gms.cast.MediaTrack
import com.google.android.gms.cast.TextTrackStyle
import com.google.android.gms.cast.framework.CastContext

/**
 * Sends text subtitles to the cast device as a WebVTT track the TV draws itself, instead of having Jellyfin
 * burn them into the picture. Burned-in subtitles drift out of sync after Jellyfin restarts its conversion
 * mid-film (resuming, seeking), and burning them in forces a conversion in the first place.
 */
class CastSubtitleConverter : MediaItemConverter {
    private val base = DefaultMediaItemConverter()

    override fun toMediaItem(mediaQueueItem: MediaQueueItem): MediaItem = base.toMediaItem(mediaQueueItem)

    override fun toMediaQueueItem(mediaItem: MediaItem): MediaQueueItem {
        val queueItem = base.toMediaQueueItem(mediaItem)
        val subs = mediaItem.localConfiguration?.subtitleConfigurations.orEmpty()
        val info = queueItem.media
        if (subs.isEmpty() || info == null) return queueItem
        val tracks = subs.mapIndexed { i, s ->
            MediaTrack.Builder(i + 1L, MediaTrack.TYPE_TEXT)
                .setSubtype(MediaTrack.SUBTYPE_SUBTITLES)
                .setContentId(s.uri.toString())
                .setContentType("text/vtt")
                .apply { s.language?.let { setLanguage(it) }; s.label?.let { setName(it) } }
                .build()
        }
        val style = castSubtitleStyle()
        val media = MediaInfo.Builder(info.contentId)
            .setStreamType(info.streamType)
            .setContentType(info.contentType)
            .setMetadata(info.metadata)
            .setStreamDuration(info.streamDuration)
            .setCustomData(info.customData)
            .apply { info.contentUrl?.let { setContentUrl(it) } }
            .setMediaTracks(tracks)
            .setTextTrackStyle(style)
            .build()
        return MediaQueueItem.Builder(media)
            .setAutoplay(queueItem.autoplay)
            .setStartTime(queueItem.startTime)
            .apply { queueItem.customData?.let { setCustomData(it) } }
            .setActiveTrackIds(longArrayOf(1L))
            .build()
    }
}

/** White sans-serif text with a dark outline and no box, like Plundarr's own subtitles. */
fun castSubtitleStyle(): TextTrackStyle = TextTrackStyle().apply {
    foregroundColor = Color.WHITE
    backgroundColor = 0x00000000
    windowType = TextTrackStyle.WINDOW_TYPE_NONE
    edgeType = TextTrackStyle.EDGE_TYPE_OUTLINE
    edgeColor = Color.BLACK
    fontGenericFamily = TextTrackStyle.FONT_FAMILY_SANS_SERIF
    setFontFamily("Roboto")
    fontScale = 1.0f
}

/** The default receiver ignores the style sent with the media, so set it on the session too. */
fun applyCastSubtitleStyle(ctx: CastContext?) {
    runCatching { ctx?.sessionManager?.currentCastSession?.remoteMediaClient?.setTextTrackStyle(castSubtitleStyle()) }
}
