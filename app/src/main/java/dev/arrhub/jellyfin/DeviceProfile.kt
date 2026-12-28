package dev.arrhub.jellyfin

import android.media.MediaCodecInfo
import android.media.MediaCodecInfo.CodecProfileLevel
import android.media.MediaCodecList
import android.os.Build
import androidx.annotation.OptIn
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.decoder.ffmpeg.FfmpegLibrary
import kotlinx.serialization.json.JsonArray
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

    /** Dolby and DTS sound: most phones have no decoder for it, so Plundarr brings its own (FFmpeg). */
    @OptIn(UnstableApi::class)
    private fun hears(mime: String) = has(mime) || runCatching { FfmpegLibrary.isAvailable() && FfmpegLibrary.supportsFormat(mime) }.getOrDefault(false)

    fun build(maxBitrate: Int?): JsonObject {
        val video = buildList {
            add("h264")
            if (has("video/hevc")) add("hevc")
            // VP9 and AV1 only with a hardware decoder: the software ones drop frames on TV sticks.
            if (hasHardware("video/x-vnd.on2.vp9")) add("vp9")
            if (hasHardware("video/av01")) add("av1")
            if (has("video/x-vnd.on2.vp8")) add("vp8")
            if (has("video/mp4v-es")) add("mpeg4")
        }.joinToString(",")
        // AAC, MP3, Opus, FLAC and Vorbis are always available (platform or ExoPlayer's own decoders).
        val audio = buildList {
            addAll(listOf("aac", "mp3", "opus", "flac", "vorbis", "pcm_s16le", "pcm_s24le"))
            if (hears(MimeTypes.AUDIO_AC3)) add("ac3")
            if (hears(MimeTypes.AUDIO_E_AC3)) add("eac3")
            if (hears(MimeTypes.AUDIO_DTS)) add("dts")
            if (hears(MimeTypes.AUDIO_TRUEHD)) add("truehd")
        }.joinToString(",")
        // Sound that plays here is copied along when only the picture has to be converted.
        val transcodeAudio = listOfNotNull("aac", "ac3".takeIf { hears(MimeTypes.AUDIO_AC3) }, "eac3".takeIf { hears(MimeTypes.AUDIO_E_AC3) }).joinToString(",")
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
            put("CodecProfiles", codecProfiles())
            put("SubtitleProfiles", subtitleProfiles())
        }
    }

    private fun isHardware(info: MediaCodecInfo): Boolean =
        if (Build.VERSION.SDK_INT >= 29) info.isHardwareAccelerated
        else info.name.lowercase().let { !it.startsWith("omx.google.") && !it.startsWith("c2.android.") }

    private fun hasHardware(mime: String) = decoderFor(mime)?.let(::isHardware) == true

    /** Best decoder for a type: hardware first, since software decoders stutter on TV sticks. */
    private fun decoderFor(mime: String): MediaCodecInfo? = runCatching {
        val all = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
            .filter { !it.isEncoder && it.supportedTypes.any { t -> t.equals(mime, ignoreCase = true) } }
        all.firstOrNull { isHardware(it) } ?: all.firstOrNull()
    }.getOrNull()

    private fun profiles(info: MediaCodecInfo, mime: String): Set<Int> =
        runCatching { info.getCapabilitiesForType(mime).profileLevels.map { it.profile }.toSet() }.getOrDefault(emptySet())

    private fun cond(condition: String, property: String, value: String) = buildJsonObject {
        put("Condition", condition); put("Property", property); put("Value", value); put("IsRequired", false)
    }

    /**
     * Limits from the device's own decoders, so Jellyfin converts what the hardware can't play smoothly:
     * 10-bit H.264 (common in anime, almost no hardware decodes it), 10-bit HEVC on decoders without Main 10,
     * and anything larger than the decoder's maximum size.
     */
    private fun codecProfiles(): JsonArray = buildJsonArray {
        fun sizeConds(info: MediaCodecInfo?, mime: String) = buildList {
            val caps = info?.let { runCatching { it.getCapabilitiesForType(mime).videoCapabilities }.getOrNull() } ?: return@buildList
            add(cond("LessThanEqual", "Width", caps.supportedWidths.upper.toString()))
            add(cond("LessThanEqual", "Height", caps.supportedHeights.upper.toString()))
        }
        val avc = decoderFor("video/avc")
        add(buildJsonObject {
            put("Type", "Video"); put("Codec", "h264")
            put("Conditions", buildJsonArray {
                if (avc == null || CodecProfileLevel.AVCProfileHigh10 !in profiles(avc, "video/avc")) {
                    add(cond("EqualsAny", "VideoProfile", "high|main|baseline|constrained baseline|constrained high"))
                    add(cond("LessThanEqual", "VideoBitDepth", "8"))
                }
                sizeConds(avc, "video/avc").forEach(::add)
            })
        })
        if (has("video/hevc")) {
            val hevc = decoderFor("video/hevc")
            val main10 = hevc != null && CodecProfileLevel.HEVCProfileMain10 in profiles(hevc, "video/hevc")
            add(buildJsonObject {
                put("Type", "Video"); put("Codec", "hevc")
                put("Conditions", buildJsonArray {
                    if (!main10) {
                        add(cond("EqualsAny", "VideoProfile", "main"))
                        add(cond("LessThanEqual", "VideoBitDepth", "8"))
                    }
                    sizeConds(hevc, "video/hevc").forEach(::add)
                })
            })
        }
        for ((codec, mime) in listOf("vp9" to "video/x-vnd.on2.vp9", "av1" to "video/av01")) {
            if (!hasHardware(mime)) continue
            val info = decoderFor(mime)
            add(buildJsonObject {
                put("Type", "Video"); put("Codec", codec)
                put("Conditions", buildJsonArray { sizeConds(info, mime).forEach(::add) })
            })
        }
    }

    /**
     * Text subtitles stay in the file or come as separate files: Plundarr draws them itself (so delay,
     * size and colour can be changed). Blu-ray picture subtitles (PGS) are drawn by Plundarr too. The older image
     * ones (DVD, DVB) are burned in by Jellyfin when chosen.
     */
    private fun subtitleProfiles() = buildJsonArray {
        for (f in listOf("srt", "subrip", "ass", "ssa", "vtt", "webvtt", "mov_text", "ttml")) {
            add(buildJsonObject { put("Format", f); put("Method", "Embed") })
            add(buildJsonObject { put("Format", f); put("Method", "External") })
        }
        for (f in listOf("pgssub", "pgs")) add(buildJsonObject { put("Format", f); put("Method", "External") })
        for (f in listOf("dvdsub", "dvbsub", "vobsub")) {
            add(buildJsonObject { put("Format", f); put("Method", "Encode") })
        }
    }

    /**
     * What a Chromecast (Default Media Receiver) plays. With [hevc] (Chromecast with Google TV, Google TV
     * Streamer, most TVs), HEVC films are only repackaged, not re-encoded: the video is copied into fMP4 HLS, so
     * a seek is ready in a second or two instead of waiting for the server to re-encode up to that point.
     * Without it (older Chromecasts) everything becomes H.264.
     */
    fun buildCast(maxBitrate: Int?, hevc: Boolean = true): JsonObject {
        val bitrate = (maxBitrate ?: 20_000_000).coerceAtMost(20_000_000)
        val video = if (hevc) "h264,hevc" else "h264"
        return buildJsonObject {
            put("Name", "Plundarr Cast")
            put("MaxStreamingBitrate", bitrate)
            put("MaxStaticBitrate", bitrate)
            put("DirectPlayProfiles", buildJsonArray {
                add(buildJsonObject { put("Container", "mp4,m4v"); put("Type", "Video"); put("VideoCodec", video); put("AudioCodec", "aac,mp3") })
            })
            put("TranscodingProfiles", buildJsonArray {
                add(buildJsonObject {
                    // fMP4 segments: the receiver reads HEVC in them natively (its TS reader only knows H.264).
                    put("Container", if (hevc) "mp4" else "ts"); put("Type", "Video"); put("Protocol", "hls"); put("Context", "Streaming")
                    put("VideoCodec", if (hevc) "hevc,h264" else "h264"); put("AudioCodec", "aac"); put("MaxAudioChannels", "2")
                    put("MinSegments", 1); put("BreakOnNonKeyFrames", true)
                })
            })
            put("ContainerProfiles", buildJsonArray { })
            put("CodecProfiles", buildJsonArray {
                if (hevc) add(buildJsonObject {
                    // SDR only: HDR on a 1080p SDR TV looks washed out, so Jellyfin tone-maps those instead.
                    put("Type", "Video"); put("Codec", "hevc")
                    put("Conditions", buildJsonArray {
                        add(cond("EqualsAny", "VideoRangeType", "SDR"))
                        add(cond("LessThanEqual", "VideoLevel", "153"))
                        add(cond("LessThanEqual", "Width", "3840"))
                    })
                })
            })
            // Text subtitles go to the TV as a WebVTT track it draws itself (CastSubtitleConverter); burning them
            // in drifts out of sync when Jellyfin restarts its conversion mid-film. Picture subtitles still burn in.
            put("SubtitleProfiles", buildJsonArray {
                for (f in listOf("srt", "subrip", "ass", "ssa", "vtt", "webvtt", "mov_text", "ttml")) {
                    add(buildJsonObject { put("Format", f); put("Method", "External") })
                }
                for (f in listOf("pgssub", "dvdsub", "dvbsub")) {
                    add(buildJsonObject { put("Format", f); put("Method", "Encode") })
                }
            })
        }
    }
}
