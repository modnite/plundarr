package dev.arrhub.api

import dev.arrhub.auth.ArrService
import dev.arrhub.auth.ServerConfig
import java.time.LocalDate

/** What the screens can do with either server. Radarr and Sonarr each implement it. */
interface ArrClient {
    val service: ArrService
    val config: ServerConfig
    suspend fun library(): List<MediaItem>
    /** The library as it was the last time this device saw it, or null. */
    suspend fun lastLibrary(): List<MediaItem>? = LastSeen.ready(lastKey) { readLastLibrary() }
    suspend fun readLastLibrary(): List<MediaItem>?
    val lastKey: String get() = "library " + config.baseUrl
    /** One title of the library, by its id. */
    suspend fun title(id: Int): MediaItem
    suspend fun lookup(term: String): List<MediaItem>
    suspend fun qualityProfiles(): List<QualityProfile>
    suspend fun rootFolders(): List<RootFolder>
    suspend fun add(item: MediaItem, options: AddOptions)
    suspend fun queue(): List<QueueEntry>
    suspend fun removeFromQueue(id: Int, options: RemoveOptions) = removeQueueItem(config, id, options)
    /** Releases held by a delay profile can be grabbed right away. */
    suspend fun grabPending(id: Int) { ArrHttp.post(config, "queue/grab/$id", kotlinx.serialization.json.JsonObject(emptyMap())) }
    /** Asks the server to re-check its download clients now instead of on its own ~1 minute timer. */
    suspend fun refreshDownloads() { runCommand(config, "RefreshMonitoredDownloads") }
    /**
     * Same, then waits (up to [maxMs]) for the server to finish, so the queue read right after has the
     * download clients' latest progress. Radarr/Sonarr only update queue progress when this runs, which
     * on their own is once a minute. Usually takes well under a second.
     */
    suspend fun refreshDownloadsAndWait(maxMs: Long = 2_500) {
        val id = runCommand(config, "RefreshMonitoredDownloads") ?: return
        val deadline = System.currentTimeMillis() + maxMs
        while (System.currentTimeMillis() < deadline) {
            kotlinx.coroutines.delay(250)
            val s = runCatching { commandStatus(id) }.getOrNull() ?: continue
            if (s.finished) return
        }
    }
    suspend fun commandStatus(id: Int): CommandStatus? = dev.arrhub.api.commandStatus(config, id)
    suspend fun recentCommands(name: String): List<CommandStatus> = dev.arrhub.api.recentCommands(config, name)
    /** Files in a finished download that can be imported by hand (for "import blocked" and friends). */
    suspend fun manualImportCandidates(entry: QueueEntry): List<ImportCandidate>
    /** Imports the given files. [mode] is "auto" (server decides), "move" or "copy". Returns the command id. */
    suspend fun manualImport(files: List<ImportCandidate>, mode: String): Int?
    /** A few main cast members, best effort: empty if no source answers. */
    suspend fun cast(item: MediaItem): List<CastMember>

    /** Episodes of a series, for matching files by hand (Sonarr only). */
    suspend fun episodes(seriesId: Int): List<EpisodeRef> = emptyList()
    suspend fun calendar(start: LocalDate, end: LocalDate): List<CalendarEntry>

    /** Asks the server to search for a library item now: the movie, or a series' missing monitored episodes. Returns the command id. */
    suspend fun searchNow(item: MediaItem): Int? {
        val id = item.id ?: return null
        val ids = kotlinx.serialization.json.JsonArray(listOf(kotlinx.serialization.json.JsonPrimitive(id)))
        return when (service) {
            ArrService.RADARR -> runCommand(config, "MoviesSearch", mapOf("movieIds" to ids))
            ArrService.SONARR -> runCommand(config, "SeriesSearch", mapOf("seriesId" to kotlinx.serialization.json.JsonPrimitive(id)))
            ArrService.PROWLARR -> null
        }
    }

    /** Asks Sonarr to look for one episode now. */
    suspend fun searchEpisode(id: Int) {
        val ids = kotlinx.serialization.json.JsonArray(listOf(kotlinx.serialization.json.JsonPrimitive(id)))
        runCommand(config, "EpisodeSearch", mapOf("episodeIds" to ids))
    }

    /** Turns monitoring on or off for a library movie or series. Only that one setting is sent. */
    suspend fun setMonitored(item: MediaItem, monitored: Boolean) {
        if (item.id == null || service == ArrService.PROWLARR) return
        editTitles(listOf(item), monitored = monitored)
    }

    /** What the server says about monitoring right now, or null when it can't be asked. */
    suspend fun isMonitored(item: MediaItem): Boolean? {
        val id = item.id ?: return null
        val path = when (service) {
            ArrService.RADARR -> "movie/$id"
            ArrService.SONARR -> "series/$id"
            ArrService.PROWLARR -> return null
        }
        return try {
            (ArrHttp.get(config, path) as? kotlinx.serialization.json.JsonObject)?.bool("monitored")
        } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { null }
    }

    companion object {
        fun forConfig(config: ServerConfig): ArrClient = when (config.service) {
            ArrService.RADARR -> RadarrClient(config)
            ArrService.SONARR -> SonarrClient(config)
            ArrService.PROWLARR -> throw IllegalArgumentException("Prowlarr has no library; use ProwlarrClient")
        }
    }
}

internal fun formatBytes(bytes: Long?): String {
    if (bytes == null || bytes <= 0) return "0 B"
    val units = listOf("B", "KB", "MB", "GB", "TB")
    var v = bytes.toDouble(); var i = 0
    while (v >= 1024 && i < units.lastIndex) { v /= 1024; i++ }
    return if (i == 0) "${bytes} B" else String.format("%.1f %s", v, units[i])
}

/** Human-readable size, for the UI. */
fun formatBytesPublic(bytes: Long?): String = formatBytes(bytes)

/**
 * Search results, with the ones you already have replaced by their library entry. The server's lookup never says
 * whether a title is on disk, so an owned movie read "Missing" (and a show "0/0 episodes") beside "In library".
 */
internal suspend fun ArrClient.withLibraryDetails(found: List<MediaItem>): List<MediaItem> {
    if (found.none { it.inLibrary }) return found
    val mine = try { library().associateBy { it.id } } catch (e: java.io.IOException) { return found }
    return found.map { if (it.inLibrary) mine[it.id] ?: it else it }
}

/** Every quality the server knows, for setting a file's by hand: its name and the server's own object. */
suspend fun ArrClient.qualities(): List<Pair<String, kotlinx.serialization.json.JsonObject>> =
    ArrHttp.get(config, "qualitydefinition").objects().mapNotNull { d -> d.obj("quality")?.let { q -> q.str("name")?.let { it to q } } }.reversed()
