package dev.arrhub.jellyfin

import android.media.MediaCodecList
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Tells Jellyfin what this phone's player can handle, so it direct-plays what it can and transcodes the rest.
 * Codecs are checked against the phone's actual decoders.
 */
object DeviceProfile {
    private val decoders: Set<String> by lazy {
        runCatching {
            MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
                .filterNot { it.isEncoder }
                .flatMap { it.supportedTypes.map(String::lowercase) }
                .toSet()
        }.getOrDefault(emptySet())
    }

    private fun has(mime: String) = mime in decoders

    fun build(maxBitrate: Int?): JsonObject {
        val video = buildList {
            add("h264")
            if (has("video/hevc")) add("hevc")
            if (has("video/x-vnd.on2.vp9")) add("vp9")
            if (has("video/av01")) add("av1")
            if (has("video/x-vnd.on2.vp8")) add("vp8")
            if (has("video/mp4v-es")) add("mpeg4")
        }.joinToString(",")
        // AAC, MP3, Opus, FLAC and Vorbis are always available (platform or ExoPlayer's own decoders).
        val audio = buildList {
            addAll(listOf("aac", "mp3", "opus", "flac", "vorbis", "pcm_s16le", "pcm_s24le"))
            if (has("audio/ac3")) add("ac3")
            if (has("audio/eac3")) add("eac3")
            if (has("audio/vnd.dts")) add("dts")
            if (has("audio/true-hd")) add("truehd")
        }.joinToString(",")
        val transcodeAudio = if (has("audio/ac3")) "aac,ac3" else "aac"
        val bitrate = maxBitrate ?: 120_000_000

        return buildJsonObject {
            put("Name", "Plundarr")
            put("MaxStreamingBitrate", bitrate)
            put("MaxStaticBitrate", bitrate)
            put("MusicStreamingTranscodingBitrate", 384_000)
            put("DirectPlayProfiles", buildJsonArray {
                add(buildJsonObject {
                    put("Container", "mp4,m4v,mkv,webm,mov")
                    put("Type", "Video"); put("VideoCodec", video); put("AudioCodec", audio)
                })
                add(buildJsonObject { put("Container", "ts,mpegts"); put("Type", "Video"); put("VideoCodec", "h264,hevc"); put("AudioCodec", audio) })
            })
            put("TranscodingProfiles", buildJsonArray {
                add(buildJsonObject {
                    put("Container", "ts"); put("Type", "Video"); put("Protocol", "hls"); put("Context", "Streaming")
                    put("VideoCodec", if (has("video/hevc")) "h264,hevc" else "h264")
                    put("AudioCodec", transcodeAudio)
                    put("MaxAudioChannels", "6"); put("MinSegments", 1); put("BreakOnNonKeyFrames", true)
                })
            })
            put("ContainerProfiles", buildJsonArray { })
            put("CodecProfiles", buildJsonArray { })
            put("SubtitleProfiles", subtitleProfiles())
        }
    }

    /**
     * Text subtitles stay in the file or come as separate files: Plundarr draws them itself (so delay,
     * size and colour can be changed). Image subtitles (PGS, DVD, DVB) are burned in by Jellyfin when chosen.
     */
    private fun subtitleProfiles() = buildJsonArray {
        for (f in listOf("srt", "subrip", "ass", "ssa", "vtt", "webvtt", "mov_text", "ttml")) {
            add(buildJsonObject { put("Format", f); put("Method", "Embed") })
            add(buildJsonObject { put("Format", f); put("Method", "External") })
        }
        for (f in listOf("pgssub", "pgs", "dvdsub", "dvbsub", "vobsub")) {
            add(buildJsonObject { put("Format", f); put("Method", "Encode") })
        }
    }

    /** What a Chromecast (Default Media Receiver) plays: H.264/AAC in MP4, otherwise an HLS transcode. */
    fun buildCast(maxBitrate: Int?): JsonObject {
        val bitrate = (maxBitrate ?: 20_000_000).coerceAtMost(20_000_000)
        return buildJsonObject {
            put("Name", "Plundarr Cast")
            put("MaxStreamingBitrate", bitrate)
            put("MaxStaticBitrate", bitrate)
            put("DirectPlayProfiles", buildJsonArray {
                add(buildJsonObject { put("Container", "mp4,m4v"); put("Type", "Video"); put("VideoCodec", "h264"); put("AudioCodec", "aac,mp3") })
            })
            put("TranscodingProfiles", buildJsonArray {
                add(buildJsonObject {
                    put("Container", "ts"); put("Type", "Video"); put("Protocol", "hls"); put("Context", "Streaming")
                    put("VideoCodec", "h264"); put("AudioCodec", "aac"); put("MaxAudioChannels", "2")
                    put("MinSegments", 1); put("BreakOnNonKeyFrames", true)
                })
            })
            put("ContainerProfiles", buildJsonArray { })
            put("CodecProfiles", buildJsonArray { })
            // The cast receiver can't show our subtitles, so any chosen subtitle is burned in.
            put("SubtitleProfiles", buildJsonArray {
                for (f in listOf("srt", "subrip", "ass", "ssa", "vtt", "webvtt", "pgssub", "dvdsub", "dvbsub", "mov_text", "ttml")) {
                    add(buildJsonObject { put("Format", f); put("Method", "Encode") })
                }
            })
        }
    }
}
