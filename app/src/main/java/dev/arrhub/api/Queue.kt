package dev.arrhub.api

import dev.arrhub.auth.ServerConfig
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** How a queue item is doing, boiled down from status + trackedDownloadState + trackedDownloadStatus. */
enum class QueuePhase(val label: String, val needsAttention: Boolean = false) {
    DOWNLOADING("Downloading"),
    QUEUED("Queued in client"),
    PAUSED("Paused"),
    DELAYED("Delayed"),               // held by a delay profile, not sent to the client yet
    DOWNLOAD_CLIENT_UNAVAILABLE("Client unavailable", true),
    IMPORT_PENDING("Waiting to import"),
    IMPORTING("Importing"),
    IMPORT_BLOCKED("Import blocked", true),
    IMPORTED("Imported"),
    FAILED_PENDING("Failed, waiting", true),
    FAILED("Failed", true),
    WARNING("Needs attention", true),
    COMPLETED("Completed"),
    UNKNOWN("Unknown"),
}

/** What happens to a download once it is all in, as Plundarr Server tells it. */
fun stepWords(step: String?): String? = when (step) {
    "checking" -> "Checking the download"
    "unpacking" -> "Unpacking"
    "saving" -> "Moving to the library"
    else -> null
}

private val steps = listOf("checking", "unpacking", "saving")

fun isStep(words: String) = steps.any { stepWords(it) == words }

/** "Downloading 18%", or the step it is at, from [QueueEntry.comingAt]. */
fun comingWords(at: Int): String = steps.getOrNull(at - 101)?.let(::stepWords) ?: "Downloading $at%"

data class QueueEntry(
    val id: Int,
    val title: String,              // movie or series title
    val detail: String,             // episode label or release name
    val releaseName: String,
    val phase: QueuePhase,
    val rawStatus: String,          // e.g. "downloading", "completed"
    val trackedState: String?,      // e.g. "importBlocked"
    val trackedStatus: String?,     // "ok" | "warning" | "error"
    val messages: List<String>,     // the server's own explanations
    val progress: Float,            // 0..1
    val size: Long,
    val sizeLeft: Long,
    val timeLeft: String?,
    val quality: String?,
    val protocol: String?,          // "torrent" | "usenet"
    val downloadClient: String?,
    val indexer: String?,
    val downloadId: String?,
    val outputPath: String?,
    val mediaId: Int?,              // movieId or seriesId
    val raw: JsonObject,
) {
    val step: String? get() = if (phase == QueuePhase.DOWNLOADING) raw.str("step")?.takeIf { it in steps } else null

    /** How far it is in percent, or over 100 for the steps after the download. */
    val comingAt: Int get() = step?.let { 101 + steps.indexOf(it) } ?: (progress * 100).toInt()

    /** The movie's or series' poster, when the queue read included it. */
    val posterUrl: String?
        get() = ((raw["movie"] as? JsonObject) ?: (raw["series"] as? JsonObject))?.posterUrl()

    /** The movie's or series' wide picture. */
    val fanartUrl: String?
        get() = ((raw["movie"] as? JsonObject) ?: (raw["series"] as? JsonObject))?.fanartUrl()

    /** "Harbour S02E04" for an episode, the movie's title otherwise. */
    val rowTitle: String
        get() = Regex("^S\\d+E\\d+").find(detail)?.let { "$title ${it.value}" } ?: title.replace(Regex(" \\(\\d{4}\\)$"), "")

    val canManualImport: Boolean
        get() = downloadId != null && phase in setOf(
            QueuePhase.IMPORT_BLOCKED, QueuePhase.IMPORT_PENDING, QueuePhase.WARNING, QueuePhase.COMPLETED, QueuePhase.FAILED_PENDING,
        )
}

internal fun JsonObject.fanartUrl(): String? = MediaItem(null, "", null, null, null, "", false, false, false, this).facts().fanartUrl

data class RemoveOptions(
    val removeFromClient: Boolean = true,
    val blocklist: Boolean = false,
    /** With blocklist: don't start a new search for a replacement. */
    val skipRedownload: Boolean = false,
)

data class EpisodeRef(val id: Int, val season: Int, val number: Int, val title: String, val hasFile: Boolean, val airDateUtc: String? = null, val fileId: Int? = null) {
    val label get() = "S%02dE%02d · %s".format(season, number, title)
}

/** A file inside a download that can be imported by hand. Editable fields are vars on a copy. */
data class ImportCandidate(
    val path: String,
    val relativePath: String,
    val folderName: String?,
    val size: Long,
    val quality: JsonElement,
    val languages: JsonElement,
    val releaseGroup: String?,
    val indexerFlags: Int,
    val releaseType: String?,
    val downloadId: String?,
    val rejections: List<String>,
    // Radarr
    val movieId: Int? = null,
    val movieTitle: String? = null,
    // Sonarr
    val seriesId: Int? = null,
    val seriesTitle: String? = null,
    val seasonNumber: Int? = null,
    val episodes: List<EpisodeRef> = emptyList(),
) {
    val qualityName: String? get() = (quality as? JsonObject)?.obj("quality")?.str("name")
    val matched: Boolean get() = movieId != null || (seriesId != null && episodes.isNotEmpty())
}

internal fun parseQueue(o: JsonObject, title: String, detail: String, mediaId: Int?): QueueEntry {
    val size = o.double("size") ?: 0.0
    val left = o.double("sizeleft") ?: 0.0
    val progress = if (size > 0) ((size - left) / size).toFloat().coerceIn(0f, 1f) else 0f
    val status = o.str("status")?.lowercase().orEmpty()
    val state = o.str("trackedDownloadState")
    val tstatus = o.str("trackedDownloadStatus")?.lowercase()
    val phase = when {
        state.equals("importBlocked", true) -> QueuePhase.IMPORT_BLOCKED
        state.equals("failedPending", true) -> QueuePhase.FAILED_PENDING
        state.equals("failed", true) || status == "failed" -> QueuePhase.FAILED
        state.equals("importing", true) -> QueuePhase.IMPORTING
        state.equals("imported", true) -> QueuePhase.IMPORTED
        state.equals("importPending", true) && tstatus == "warning" -> QueuePhase.IMPORT_BLOCKED  // Radarr/Sonarr v3 style
        state.equals("importPending", true) -> QueuePhase.IMPORT_PENDING
        status == "delay" || status == "pending" -> QueuePhase.DELAYED
        status == "downloadclientunavailable" -> QueuePhase.DOWNLOAD_CLIENT_UNAVAILABLE
        status == "paused" -> QueuePhase.PAUSED
        status == "queued" -> QueuePhase.QUEUED
        tstatus == "warning" || tstatus == "error" || status == "warning" -> QueuePhase.WARNING
        status == "completed" -> QueuePhase.COMPLETED
        status == "downloading" -> QueuePhase.DOWNLOADING
        else -> QueuePhase.UNKNOWN
    }
    val messages = buildList {
        o["statusMessages"]?.objects()?.forEach { m ->
            val msgs = m["messages"]?.arr()?.mapNotNull { (it as? JsonPrimitive)?.content }.orEmpty()
            if (msgs.isEmpty()) m.str("title")?.let(::add) else addAll(msgs)
        }
        o.str("errorMessage")?.takeIf { it.isNotBlank() }?.let(::add)
    }.distinct()
    val quality = o.obj("quality")?.obj("quality")?.str("name")
    return QueueEntry(
        id = o.int("id") ?: -1,
        title = title,
        detail = detail,
        releaseName = o.str("title").orEmpty(),
        phase = phase,
        rawStatus = status,
        trackedState = state,
        trackedStatus = tstatus,
        messages = messages,
        progress = if (phase in setOf(QueuePhase.IMPORT_PENDING, QueuePhase.IMPORT_BLOCKED, QueuePhase.IMPORTING, QueuePhase.IMPORTED, QueuePhase.COMPLETED)) 1f else progress,
        size = size.toLong(),
        sizeLeft = left.toLong(),
        timeLeft = o.str("timeleft")?.takeIf { it != "00:00:00" },
        quality = quality,
        protocol = o.str("protocol"),
        downloadClient = o.str("downloadClient"),
        indexer = o.str("indexer"),
        downloadId = o.str("downloadId"),
        outputPath = o.str("outputPath"),
        mediaId = mediaId,
        raw = o,
    )
}

/** Issues first, then active downloads, then the rest. */
internal fun List<QueueEntry>.sortedForDisplay(): List<QueueEntry> = sortedWith(
    compareBy<QueueEntry>({ !it.phase.needsAttention }, { it.phase != QueuePhase.DOWNLOADING }, { it.title.lowercase() }),
)

internal suspend fun fetchQueue(config: ServerConfig, include: Map<String, String>): List<JsonObject> {
    val all = mutableListOf<JsonObject>()
    var page = 1
    while (true) {
        val res = ArrHttp.get(
            config, "queue",
            mapOf("page" to "$page", "pageSize" to "200", "includeUnknownMovieItems" to "true", "includeUnknownSeriesItems" to "true") + include,
        ).objOrNull() ?: break
        val records = res["records"]?.objects().orEmpty()
        all += records
        val total = res.int("totalRecords") ?: all.size
        if (records.isEmpty() || all.size >= total || page >= 10) break
        page++
    }
    return all
}

internal suspend fun removeQueueItem(config: ServerConfig, id: Int, o: RemoveOptions) {
    ArrHttp.delete(
        config, "queue/$id",
        mapOf(
            "removeFromClient" to o.removeFromClient.toString(),
            "blocklist" to o.blocklist.toString(),
            "skipRedownload" to o.skipRedownload.toString(),
        ),
    )
}

/** Starts a server command and returns its id (or null if the server didn't say). */
internal suspend fun runCommand(config: ServerConfig, name: String, extra: Map<String, JsonElement> = emptyMap()): Int? =
    ArrHttp.post(config, "command", JsonObject(mapOf("name" to JsonPrimitive(name)) + extra)).objOrNull()?.int("id")

/** A server command's progress. [finished] once it is completed, failed, aborted or cancelled. */
data class CommandStatus(val id: Int, val name: String, val status: String, val message: String?, val queuedAt: java.time.Instant?) {
    val finished get() = status in setOf("completed", "failed", "aborted", "cancelled", "orphaned")
    val succeeded get() = status == "completed"
}

internal fun JsonObject.toCommandStatus(): CommandStatus? {
    val id = int("id") ?: return null
    return CommandStatus(
        id = id,
        name = str("name") ?: obj("body")?.str("name").orEmpty(),
        status = str("status")?.lowercase().orEmpty(),
        message = str("message") ?: str("exception"),
        queuedAt = str("queued")?.let { runCatching { java.time.Instant.parse(it) }.getOrNull() },
    )
}

internal suspend fun commandStatus(config: ServerConfig, id: Int): CommandStatus? =
    ArrHttp.get(config, "command/$id").objOrNull()?.toCommandStatus()

/** Recent commands with this name, newest first. Used to find out if a request that errored was actually accepted. */
internal suspend fun recentCommands(config: ServerConfig, name: String): List<CommandStatus> =
    ArrHttp.get(config, "command").objects().mapNotNull { it.toCommandStatus() }
        .filter { it.name.equals(name, true) }
        .sortedByDescending { it.queuedAt }

internal fun JsonObject.rejectionTexts(): List<String> =
    this["rejections"]?.arr()?.mapNotNull { r ->
        when (r) {
            is JsonObject -> r.str("reason")
            is JsonPrimitive -> r.content
            else -> null
        }
    }.orEmpty()

internal fun JsonObject.candidateBase(): ImportCandidate = ImportCandidate(
    path = str("path").orEmpty(),
    relativePath = str("relativePath") ?: str("name") ?: str("path").orEmpty().substringAfterLast('/').substringAfterLast('\\'),
    folderName = str("folderName"),
    size = long("size") ?: 0,
    quality = this["quality"] ?: JsonNull,
    languages = this["languages"] ?: JsonArray(emptyList()),
    releaseGroup = str("releaseGroup"),
    indexerFlags = int("indexerFlags") ?: 0,
    releaseType = str("releaseType"),
    downloadId = str("downloadId"),
    rejections = rejectionTexts(),
)
