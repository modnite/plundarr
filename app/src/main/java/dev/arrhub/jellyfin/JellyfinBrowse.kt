package dev.arrhub.jellyfin

import dev.arrhub.api.bool
import dev.arrhub.api.double
import dev.arrhub.api.int
import dev.arrhub.api.long
import dev.arrhub.api.obj
import dev.arrhub.api.objects
import dev.arrhub.api.str
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

// Item lookups and playback calls for the optional in-app player.
// Uses the Jellyfin 10.9+ routes (/UserViews, /UserItems/Resume, /Items?userId=...).

data class JfUser(val id: String, val name: String)

data class JfItem(
    val id: String,
    val name: String,
    val type: String,
    val seriesId: String?,
    val seriesName: String?,
    val seasonId: String?,
    val season: Int?,
    val episode: Int?,
    val year: Int?,
    val overview: String?,
    val runTimeTicks: Long?,
    val positionTicks: Long,
    val played: Boolean,
    val unplayed: Int?,
    val rating: Double?,
    val officialRating: String?,
    val hasPrimary: Boolean,
    /** When this user last played it (epoch milliseconds), or 0. */
    val lastPlayed: Long = 0L,
) {
    val isSeries get() = type == "Series"
    val isEpisode get() = type == "Episode"
    val isPlayable get() = type == "Movie" || type == "Episode" || type == "Video" || type == "MusicVideo"
    /** Stopped partway through. Jellyfin keeps "played" on while you rewatch something, so that doesn't rule it out. */
    val canResume get() = positionTicks > 0
    val progress: Float? get() = runTimeTicks?.takeIf { it > 0 && positionTicks > 0 }?.let { (positionTicks.toFloat() / it).coerceIn(0f, 1f) }
    val episodeLabel: String?
        get() = if (season != null && episode != null) "S%02dE%02d".format(season, episode) else episode?.let { "E$it" }
}

private const val FIELDS = "Overview,PrimaryImageAspectRatio,MediaSourceCount"

private fun JsonElement.items(): List<JfItem> =
    ((this as? JsonObject)?.get("Items") ?: this).objects().mapNotNull(::parseItem)

/** Jellyfin's dates ("2026-12-20T21:04:05.1234567Z") as epoch milliseconds, or 0. */
private fun parseTime(s: String): Long = runCatching { java.time.OffsetDateTime.parse(s).toInstant().toEpochMilli() }
    .recoverCatching { java.time.LocalDateTime.parse(s).toInstant(java.time.ZoneOffset.UTC).toEpochMilli() }
    .getOrDefault(0L)

internal fun parseItem(o: JsonObject): JfItem? {
    val id = o.str("Id") ?: return null
    val ud = o.obj("UserData")
    return JfItem(
        id = id,
        name = o.str("Name") ?: "Untitled",
        type = o.str("Type").orEmpty(),
        seriesId = o.str("SeriesId"),
        seriesName = o.str("SeriesName"),
        seasonId = o.str("SeasonId"),
        season = o.int("ParentIndexNumber"),
        episode = o.int("IndexNumber"),
        year = o.int("ProductionYear"),
        overview = o.str("Overview"),
        runTimeTicks = o.long("RunTimeTicks"),
        positionTicks = ud?.long("PlaybackPositionTicks") ?: 0L,
        played = ud?.bool("Played") == true,
        unplayed = ud?.int("UnplayedItemCount"),
        rating = o.double("CommunityRating"),
        officialRating = o.str("OfficialRating"),
        hasPrimary = o.obj("ImageTags")?.containsKey("Primary") == true,
        lastPlayed = ud?.str("LastPlayedDate")?.let(::parseTime) ?: 0L,
    )
}

suspend fun JellyfinClient.users(): List<JfUser> =
    get("Users").objects().mapNotNull { u -> u.str("Id")?.let { JfUser(it, u.str("Name") ?: "User") } }

suspend fun JellyfinClient.item(userId: String, id: String): JfItem =
    (get("Items/$id", mapOf("userId" to userId)) as? JsonObject)?.let(::parseItem)
        ?: throw JellyfinException("Couldn't load that item.")

suspend fun JellyfinClient.seasons(userId: String, seriesId: String): List<JfItem> =
    get("Shows/$seriesId/Seasons", mapOf("userId" to userId, "Fields" to FIELDS)).items()

suspend fun JellyfinClient.episodes(userId: String, seriesId: String, seasonId: String?): List<JfItem> =
    get("Shows/$seriesId/Episodes", buildMap {
        put("userId", userId); put("Fields", FIELDS)
        seasonId?.let { put("seasonId", it) }
    }).items()

/**
 * The episode after [episodeId] in the same series, carrying on into the next season, or null at the end.
 * Episodes without a file are passed over, and so are specials unless a special is what's playing.
 */
suspend fun JellyfinClient.nextEpisode(userId: String, seriesId: String, episodeId: String): JfItem? {
    val list = get("Shows/$seriesId/Episodes", mapOf("userId" to userId, "startItemId" to episodeId, "isMissing" to "false", "Limit" to "30", "Fields" to FIELDS)).items()
    val special = list.firstOrNull { it.id == episodeId }?.season == 0
    return list.firstOrNull { it.id != episodeId && (special || it.season != 0) }
}

/** Starts [itemId] on another Jellyfin player (TV etc.). */
suspend fun JellyfinClient.playOnSession(sessionId: String, itemId: String, startTicks: Long) {
    post("Sessions/$sessionId/Playing", null, buildMap {
        put("playCommand", "PlayNow"); put("itemIds", itemId)
        if (startTicks > 0) put("startPositionTicks", startTicks.toString())
        config.userId?.let { put("controllingUserId", it) }
    })
}

// ---- Playback ----

/** One audio or subtitle stream of the file, as Jellyfin numbers it. */
data class JfMediaStream(
    val index: Int,
    val title: String,
    val language: String?,
    val codec: String?,
    /** Subtitles only: text (we render it, with delay and styling) vs image (see [drawn]). */
    val isText: Boolean,
    val isExternal: Boolean,
    val isDefault: Boolean,
    val isForced: Boolean = false,
    val isHearingImpaired: Boolean = false,
    /** The track's own name from the file (e.g. "Commentary"), if it has one. */
    val name: String? = null,
    /** External files only: where the file is on the server. Indexes shift when a file is added; this doesn't. */
    val path: String? = null,
) {
    /** Blu-ray picture subtitles, which Plundarr draws itself (see [PictureTrack]). */
    val isBluray: Boolean get() = !isText && codec?.lowercase() in setOf("pgssub", "hdmv_pgs_subtitle", "pgs", "sup")
    /** Plundarr draws it over the video. The rest (DVD, DVB) is burned in by Jellyfin, which has to convert the video for it. */
    val drawn: Boolean get() = isText || isBluray
    /** Subtitles that may have signs, moving text and letters of their own (see [StyledTrack]). */
    val mayBeStyled: Boolean get() = isText && codec?.lowercase() in setOf("ass", "ssa")
}

data class JfPlayback(
    val itemId: String,
    val mediaSourceId: String,
    val playSessionId: String?,
    /** Absolute URL to give the player. */
    val url: String,
    val isHls: Boolean,
    /** DirectPlay, DirectStream or Transcode, as Jellyfin expects in progress reports. */
    val playMethod: String,
    val audioStreams: List<JfMediaStream>,
    val subtitleStreams: List<JfMediaStream>,
    val audioIndex: Int?,
    /** -1 or null = subtitles off. */
    val subtitleIndex: Int?,
    /** Why Jellyfin is converting (e.g. SubtitleCodecNotSupported, ContainerBitrateExceedsLimit); empty for direct play. */
    val transcodeReasons: List<String> = emptyList(),
    /** The video's file name without folders (e.g. Dune.2021.1080p.BluRay.x264-GROUP.mkv), for matching subtitles. */
    val fileName: String? = null,
    /** The file's size in bytes, when Jellyfin knows it. */
    val sizeBytes: Long? = null,
    /** Frames per second of the video, when Jellyfin knows it. */
    val frameRate: Float? = null,
    /** Fonts inside the file, for its styled subtitles. */
    val fonts: List<JfFont> = emptyList(),
)

/**
 * Asks Jellyfin how to play [itemId]. Direct play when the device can decode the file, otherwise
 * Jellyfin's HLS transcode. [forceTranscode] is the fallback when direct play fails on the phone.
 * [audioIndex]/[subtitleIndex] pick streams; an image subtitle index makes Jellyfin burn it in.
 * [withToken] puts the token in the URL, for Chromecast, which can't send headers.
 */
suspend fun JellyfinClient.playbackInfo(
    userId: String,
    itemId: String,
    profile: JsonObject,
    forceTranscode: Boolean = false,
    audioIndex: Int? = null,
    subtitleIndex: Int? = null,
    withToken: Boolean = false,
    /** Overrides the quality setting (downloads of a smaller copy). */
    maxBitrateOverride: Int? = null,
    /** The version of the file [audioIndex] and [subtitleIndex] belong to, when it is known. */
    mediaSourceId: String? = null,
): JfPlayback {
    val maxBitrate = maxBitrateOverride ?: config.maxBitrate ?: 120_000_000
    val body = buildJsonObject {
        put("UserId", userId)
        put("MaxStreamingBitrate", maxBitrate)
        put("StartTimeTicks", 0)
        put("AutoOpenLiveStream", true)
        put("EnableDirectPlay", !forceTranscode)
        put("EnableDirectStream", !forceTranscode)
        put("EnableTranscoding", true)
        put("AllowVideoStreamCopy", !forceTranscode)
        put("AllowAudioStreamCopy", !forceTranscode)
        audioIndex?.let { put("AudioStreamIndex", it) }
        subtitleIndex?.let { put("SubtitleStreamIndex", it) }
        // Jellyfin ignores both indexes unless the request also names the file they belong to.
        if (audioIndex != null || subtitleIndex != null) put("MediaSourceId", mediaSourceId ?: itemId)
        put("DeviceProfile", profile)
    }
    val res = post("Items/$itemId/PlaybackInfo", body, mapOf("userId" to userId)) as? JsonObject
        ?: throw JellyfinException("Jellyfin sent an unexpected answer.")
    res.str("ErrorCode")?.let { code ->
        throw JellyfinException(
            when (code) {
                "NotAllowed" -> "This Jellyfin user isn't allowed to play that."
                "NoCompatibleStream" -> "Jellyfin couldn't find a way to play this here."
                "RateLimitExceeded" -> "Jellyfin's streaming limit for this user was reached."
                else -> "Jellyfin can't play this ($code)."
            }
        )
    }
    val source = res["MediaSources"]?.objects()?.firstOrNull() ?: throw JellyfinException("This item has no playable file.")
    val sourceId = source.str("Id") ?: itemId
    val playSessionId = res.str("PlaySessionId")
    val transcodingUrl = source.str("TranscodingUrl")
    val directPlay = source.bool("SupportsDirectPlay") == true && !forceTranscode
    val directStream = source.bool("SupportsDirectStream") == true && !forceTranscode

    val (streamUrl, method) = when {
        directPlay || (directStream && transcodingUrl == null) -> {
            val u = url("Videos/$itemId/stream", buildMap {
                put("static", "true"); put("mediaSourceId", sourceId); put("deviceId", JellyfinDevice.id)
                playSessionId?.let { put("playSessionId", it) }
                source.str("Container")?.let { put("container", it) }
                if (withToken) put("api_key", config.token)
            }).toString()
            u to (if (directPlay) "DirectPlay" else "DirectStream")
        }
        transcodingUrl != null -> {
            var u = config.baseUrl + transcodingUrl
            if (withToken && !u.contains("api_key=", true) && !u.contains("ApiKey=", true)) {
                u += (if (u.contains('?')) "&" else "?") + "api_key=" + config.token
            }
            u to "Transcode"
        }
        else -> throw JellyfinException("Jellyfin couldn't find a way to play this here.")
    }

    val streams = (source["MediaStreams"] as? JsonArray)?.objects().orEmpty()
    fun parse(type: String) = parseStreams(streams, type)
    return JfPlayback(
        itemId = itemId, mediaSourceId = sourceId, playSessionId = playSessionId, url = streamUrl,
        isHls = method == "Transcode" || streamUrl.contains(".m3u8"), playMethod = method,
        audioStreams = parse("Audio"), subtitleStreams = parse("Subtitle"),
        audioIndex = audioIndex ?: source.int("DefaultAudioStreamIndex"),
        subtitleIndex = subtitleIndex ?: source.int("DefaultSubtitleStreamIndex"),
        transcodeReasons = if (method == "Transcode") transcodingUrl?.let(::reasonsFrom).orEmpty() else emptyList(),
        fileName = (source.str("Path") ?: source.str("Name"))?.substringAfterLast('/')?.substringAfterLast('\\'),
        sizeBytes = source.long("Size"),
        frameRate = streams.firstOrNull { it.str("Type") == "Video" }
            ?.let { it.double("RealFrameRate") ?: it.double("AverageFrameRate") }?.toFloat(),
        fonts = (source["MediaAttachments"] as? JsonArray)?.objects().orEmpty().mapNotNull { a ->
            val name = a.str("FileName").orEmpty(); val at = a.str("DeliveryUrl") ?: return@mapNotNull null
            val font = Regex("font|truetype|opentype", RegexOption.IGNORE_CASE).containsMatchIn(a.str("MimeType").orEmpty()) ||
                Regex("""\.(ttf|otf|ttc)$""", RegexOption.IGNORE_CASE).containsMatchIn(name) || a.str("Codec")?.lowercase() in setOf("ttf", "otf")
            if (font) JfFont(name.ifBlank { "font-${a.int("Index")}" }, config.baseUrl + at) else null
        },
    )
}

/** Puts a short playback report in Jellyfin's own log folder, so choppy playback on a TV can be looked into later. */
suspend fun JellyfinClient.sendPlaybackReport(text: String) = postText("ClientLog/Document", text)

private fun parseStreams(streams: List<JsonObject>, type: String): List<JfMediaStream> =
    streams.filter { it.str("Type") == type }.mapNotNull { s ->
        val idx = s.int("Index") ?: return@mapNotNull null
        JfMediaStream(
            index = idx,
            title = s.str("DisplayTitle") ?: s.str("Language") ?: "Track $idx",
            language = s.str("Language"),
            codec = s.str("Codec"),
            isText = s.bool("IsTextSubtitleStream") == true,
            isExternal = s.bool("IsExternal") == true,
            isDefault = s.bool("IsDefault") == true,
            isForced = s.bool("IsForced") == true,
            isHearingImpaired = s.bool("IsHearingImpaired") == true,
            name = s.str("Title")?.takeIf { it.isNotBlank() },
            path = s.str("Path")?.takeIf { it.isNotBlank() },
        )
    }

/**
 * The subtitle streams of one media source as Jellyfin knows them now. Used after a download, without
 * asking for a new playback plan (which could start another transcode).
 */
suspend fun JellyfinClient.subtitleStreams(userId: String, itemId: String, mediaSourceId: String): List<JfMediaStream> {
    val o = get("Items/$itemId", mapOf("userId" to userId, "Fields" to "MediaSources,MediaStreams")) as? JsonObject
        ?: return emptyList()
    val source = o["MediaSources"]?.objects()?.firstOrNull { it.str("Id") == mediaSourceId }
    val streams = (source?.get("MediaStreams") ?: o["MediaStreams"])?.objects().orEmpty()
    return parseStreams(streams, "Subtitle")
}

// ---- Downloading subtitles (needs a subtitle provider plugin on the server, e.g. Open Subtitles) ----

data class RemoteSubtitle(
    val id: String,
    val name: String,
    val provider: String?,
    val format: String?,
    val downloads: Int?,
    val hashMatch: Boolean,
    val forced: Boolean,
    val hearingImpaired: Boolean,
    /** Made for the same release as the video file (same release group and source), judged by name. */
    val releaseMatch: Boolean = false,
) {
    /** Safe to download without asking: made for this exact file, so it won't drift out of sync. */
    val goodMatch: Boolean get() = hashMatch || releaseMatch
}

private val FILE_EXTENSIONS = setOf("srt", "ass", "ssa", "sub", "idx", "vtt", "smi", "txt", "mkv", "mp4", "m4v", "avi", "ts", "webm", "mov", "wmv")

private val NOT_GROUPS = setOf(
    "x264", "x265", "h264", "h265", "hevc", "avc", "xvid", "divx", "aac", "ac3", "dts", "ddp", "atmos", "truehd", "flac",
    "1080p", "720p", "2160p", "480p", "4k", "uhd", "hdr", "hdr10", "dv", "sdr", "remastered", "extended", "proper", "repack",
    "srt", "eng", "english", "subs", "sub", "forced", "sdh", "cc", "hi", "internal", "limited", "unrated",
)

private val SOURCES = mapOf(
    "bluray" to "bluray", "blu" to "bluray", "bdrip" to "bluray", "brrip" to "bluray", "bdremux" to "bluray", "remux" to "bluray",
    "web" to "web", "webdl" to "web", "webrip" to "web", "amzn" to "web", "nf" to "web", "hmax" to "web", "dsnp" to "web", "atvp" to "web",
    "hdtv" to "hdtv", "dvdrip" to "dvd", "dvd" to "dvd", "hdrip" to "hdrip",
)

/**
 * Whether a subtitle's name says it was made for the same release as [fileName]: the same release group
 * (the part after the last dash, e.g. "SPARKS") and the same kind of source (Blu-ray, web, HDTV...).
 */
internal fun sameRelease(fileName: String?, subtitleName: String): Boolean {
    if (fileName.isNullOrBlank()) return false
    fun base(n: String) = n.substringBeforeLast('.').takeIf { n.substringAfterLast('.').lowercase() in FILE_EXTENSIONS } ?: n
    // "...x264-SPARKS", "... - YIFY", or a name without a dash ending in the group ("...BrRip.x264.YIFY").
    fun group(n: String): String? {
        val b = base(n).trim()
        val afterDash = b.substringAfterLast('-', "").trim().lowercase()
        if (afterDash.length >= 2 && afterDash.all(Char::isLetterOrDigit)) return afterDash
        val last = b.lowercase().split(Regex("[^a-z0-9]+")).lastOrNull { it.isNotEmpty() } ?: return null
        return last.takeIf { it.length >= 3 && it.any(Char::isLetter) && it !in NOT_GROUPS && SOURCES[it] == null }
    }
    fun source(n: String) = base(n).lowercase().split(Regex("[^a-z0-9]+")).firstNotNullOfOrNull { SOURCES[it] }
    val g = group(fileName) ?: return false
    return g == group(subtitleName) && source(fileName) != null && source(fileName) == source(subtitleName)
}

/**
 * Names of the subtitle downloaders installed on the server, or null when this user can't see them.
 * An empty list means no plugin is installed, so searching would always come back empty.
 */
suspend fun JellyfinClient.subtitleProviders(): List<String>? = runCatching {
    val o = get("Libraries/AvailableOptions", mapOf("libraryContentType" to "movies")) as? JsonObject
    o?.get("SubtitleFetchers")?.objects()?.mapNotNull { it.str("Name") }
}.getOrNull()

/** Searches the server's subtitle providers. [language] is ISO 639-2 (eng). Best matches first. */
suspend fun JellyfinClient.searchRemoteSubtitles(itemId: String, language: String, fileName: String? = null): List<RemoteSubtitle> =
    get("Items/$itemId/RemoteSearch/Subtitles/$language").objects().mapNotNull { r ->
        val id = r.str("Id") ?: return@mapNotNull null
        RemoteSubtitle(
            id = id,
            name = r.str("Name") ?: r.str("Comment") ?: "Subtitles",
            provider = r.str("ProviderName"),
            format = r.str("Format"),
            downloads = r.int("DownloadCount"),
            hashMatch = r.bool("IsHashMatch") == true,
            forced = r.bool("IsForced") == true,
            hearingImpaired = r.bool("HearingImpaired") == true || r.bool("IsHearingImpaired") == true,
            releaseMatch = sameRelease(fileName, r.str("Name") ?: ""),
        )
    }.sortedWith(
        // Same release name first: Open Subtitles' hash links are user-submitted and sometimes wrong
        // (Iron Man 2's YIFY hash pointed at a file 14 s late).
        compareByDescending<RemoteSubtitle> { it.releaseMatch && it.hashMatch }.thenByDescending { it.releaseMatch }.thenByDescending { it.hashMatch }.thenBy { it.forced }.thenBy { it.hearingImpaired }
            .thenByDescending { it.downloads ?: 0 }
    )

/** Deletes an external subtitle file (one saved next to the video) from the server. Needs an admin user. */
suspend fun JellyfinClient.deleteSubtitle(itemId: String, index: Int) {
    delete("Videos/$itemId/Subtitles/$index")
}

/** Saves [subtitleId] next to the video on the server; Jellyfin then lists it as an external subtitle. */
suspend fun JellyfinClient.downloadRemoteSubtitle(itemId: String, subtitleId: String) {
    post("Items/$itemId/RemoteSearch/Subtitles/${java.net.URLEncoder.encode(subtitleId, "UTF-8").replace("+", "%20")}", null)
}

private fun reasonsFrom(url: String): List<String> =
    Regex("[?&]TranscodeReasons=([^&]*)", RegexOption.IGNORE_CASE).find(url)?.groupValues?.get(1)
        ?.let { java.net.URLDecoder.decode(it, "UTF-8") }?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty()

/** Jellyfin converts any text subtitle (external or inside the file) to WebVTT at this URL. */
fun JellyfinClient.subtitleUrl(p: JfPlayback, index: Int, withToken: Boolean = false, styled: Boolean = false): String {
    val kind = if (styled) "ass" else if (p.subtitleStreams.any { it.index == index && it.isBluray }) "sup" else "vtt"
    val u = url("Videos/${p.itemId}/${p.mediaSourceId}/Subtitles/$index/0/Stream.$kind").toString()
    // A cast device fetches it itself and can't send headers.
    return if (withToken && !config.token.isNullOrBlank()) u + (if ('?' in u) "&" else "?") + "api_key=" + config.token else u
}

private fun progressBody(p: JfPlayback, positionTicks: Long, paused: Boolean) = buildJsonObject {
    put("ItemId", p.itemId)
    put("MediaSourceId", p.mediaSourceId)
    p.playSessionId?.let { put("PlaySessionId", it) }
    put("PositionTicks", positionTicks.coerceAtLeast(0))
    put("IsPaused", paused)
    put("CanSeek", true)
    put("PlayMethod", p.playMethod)
    p.audioIndex?.let { put("AudioStreamIndex", it) }
    p.subtitleIndex?.let { put("SubtitleStreamIndex", it) }
}

suspend fun JellyfinClient.reportStart(p: JfPlayback, positionTicks: Long) {
    post("Sessions/Playing", progressBody(p, positionTicks, false))
}

suspend fun JellyfinClient.reportProgress(p: JfPlayback, positionTicks: Long, paused: Boolean) {
    post("Sessions/Playing/Progress", progressBody(p, positionTicks, paused))
}

/** Stores progress made offline, dated when it was watched. */
internal suspend fun JellyfinClient.saveWatched(userId: String, w: WatchedOffline) {
    try {
        post("UserItems/${w.itemId}/UserData", buildJsonObject {
            put("PlaybackPositionTicks", w.positionTicks)
            if (w.done) put("Played", true)
            put("LastPlayedDate", java.time.Instant.ofEpochMilli(w.watchedAt).toString())
        }, mapOf("userId" to userId))
    } catch (e: JellyfinException) {
        // Before Jellyfin 10.9, or a user who may not edit this: started and stopped at the saved spot.
        if (e.code != 404 && e.code != 403 && e.code != 405) throw e
        val p = JfPlayback(w.itemId, w.mediaSourceId, null, "", false, "DirectPlay", emptyList(), emptyList(), null, null)
        val at = if (w.done) w.runTimeTicks ?: 0L else w.positionTicks
        reportStart(p, at)
        reportStopped(p, at)
    }
}

/** Saves the resume point and lets Jellyfin stop any transcode. */
suspend fun JellyfinClient.reportStopped(p: JfPlayback, positionTicks: Long) {
    post("Sessions/Playing/Stopped", buildJsonObject {
        put("ItemId", p.itemId)
        put("MediaSourceId", p.mediaSourceId)
        p.playSessionId?.let { put("PlaySessionId", it) }
        put("PositionTicks", positionTicks.coerceAtLeast(0))
    })
}
