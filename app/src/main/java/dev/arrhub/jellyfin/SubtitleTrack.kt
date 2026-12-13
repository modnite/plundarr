package dev.arrhub.jellyfin

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.text.Cue
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.text.CuesWithTiming
import androidx.media3.extractor.text.SubtitleParser
import androidx.media3.extractor.text.webvtt.WebvttParser
import dev.arrhub.api.ArrHttp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request

/**
 * A text subtitle track that Plundarr draws itself instead of leaving it to the player,
 * so it can be shifted earlier or later (subtitle delay) and restyled.
 */
@OptIn(UnstableApi::class)
class SubtitleTrack private constructor(private val cues: List<CuesWithTiming>) {

    /** Cues to show at [timeUs] (already adjusted for delay). */
    fun cuesAt(timeUs: Long): List<Cue> {
        if (cues.isEmpty()) return emptyList()
        val out = ArrayList<Cue>()
        for (c in cues) {
            if (c.startTimeUs > timeUs) break
            val end = if (c.durationUs == C.TIME_UNSET) c.endTimeUs else c.startTimeUs + c.durationUs
            if (end == C.TIME_UNSET || timeUs < end) out.addAll(c.cues)
        }
        return out
    }

    companion object {
        /** A WebVTT file saved with a download. */
        suspend fun loadFile(file: java.io.File): SubtitleTrack = withContext(Dispatchers.IO) { parse(file.readBytes()) }

        private fun parse(bytes: ByteArray): SubtitleTrack {
            val list = ArrayList<CuesWithTiming>()
            WebvttParser().parse(bytes, SubtitleParser.OutputOptions.allCues()) { list.add(it) }
            return SubtitleTrack(list.sortedBy { it.startTimeUs })
        }

        /** Jellyfin converts the track on the fly, and the first time it may read the whole film to pull it out. */
        private val client by lazy { ArrHttp.client.newBuilder().readTimeout(120, java.util.concurrent.TimeUnit.SECONDS).build() }

        /** Downloads a WebVTT file from Jellyfin (with the auth header) and parses it. */
        suspend fun load(url: String, authorization: String): SubtitleTrack = withContext(Dispatchers.IO) {
            val request = Request.Builder().url(url).header("Authorization", authorization).build()
            val bytes = client.newCall(request).execute().use { resp ->
                if (!resp.isSuccessful) throw JellyfinException("Couldn't load subtitles (HTTP ${resp.code}).", resp.code)
                resp.body?.bytes() ?: ByteArray(0)
            }
            val list = ArrayList<CuesWithTiming>()
            WebvttParser().parse(bytes, SubtitleParser.OutputOptions.allCues()) { list.add(it) }
            SubtitleTrack(list.sortedBy { it.startTimeUs })
        }
    }
}
