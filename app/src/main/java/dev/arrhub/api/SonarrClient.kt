package dev.arrhub.api

import dev.arrhub.auth.ArrService
import dev.arrhub.auth.ServerConfig
import kotlinx.serialization.json.JsonElement
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import kotlinx.serialization.json.JsonObject
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** Sonarr v3 API (Sonarr v3 and v4 both serve /api/v3). */
class SonarrClient(override val config: ServerConfig) : ArrClient {
    override val service = ArrService.SONARR

    private fun JsonObject.toItem(): MediaItem {
        val id = int("id")?.takeIf { it > 0 }
        val stats = obj("statistics")
        val have = stats?.int("episodeFileCount") ?: 0
        val total = stats?.int("episodeCount") ?: 0
        val status = if (id == null) {
            listOfNotNull(str("network"), int("seasonCount")?.let { "$it seasons" }).joinToString(" · ")
        } else {
            "$have/$total episodes · ${formatBytes(stats?.long("sizeOnDisk"))}"
        }
        return MediaItem(
            id = id,
            title = str("title") ?: "Untitled",
            year = int("year")?.takeIf { it > 0 },
            overview = str("overview"),
            posterUrl = posterUrl(),
            status = status,
            monitored = bool("monitored") == true,
            inLibrary = id != null,
            missing = id != null && have < total,
            raw = this,
        )
    }

    override suspend fun title(id: Int) = (ArrHttp.get(config, "series/$id").objOrNull() ?: error("It isn't in Sonarr any more.")).toItem()

    override suspend fun library() = ArrHttp.get(config, "series").let { answer ->
        withContext(Dispatchers.Default) { LastSeen.write(lastKey, answer.toString()); items(answer) }
    }
    override suspend fun readLastLibrary() = LastSeen.read(lastKey)?.let { withContext(Dispatchers.Default) { runCatching { items(ArrJson.parseToJsonElement(it)) }.getOrNull() } }
    private fun items(answer: JsonElement) = answer.objects().map { it.toItem() }.sortedBy { it.title.lowercase() }

    /** Sonarr has no cast data, so this asks TVMaze (public, no key) using the show's TVDB id. */
    override suspend fun cast(item: MediaItem): List<CastMember> {
        val tvdbId = item.raw.int("tvdbId")?.takeIf { it > 0 } ?: return emptyList()
        return runCatching {
            val show = fetchPublicJson("https://api.tvmaze.com/lookup/shows?thetvdb=$tvdbId").objOrNull() ?: return emptyList()
            val mazeId = show.int("id") ?: return emptyList()
            fetchPublicJson("https://api.tvmaze.com/shows/$mazeId/cast").objects()
                .mapNotNull { it.toCastMember() }
                .distinctBy { it.name }
                .take(12)
        }.getOrDefault(emptyList())
    }

    override suspend fun lookup(term: String) =
        withLibraryDetails(ArrHttp.get(config, "series/lookup", mapOf("term" to term)).objects().map { it.toItem() })

    override suspend fun qualityProfiles() =
        ArrHttp.get(config, "qualityprofile").objects().mapNotNull { o ->
            o.int("id")?.let { QualityProfile(it, o.str("name") ?: "Profile $it") }
        }

    override suspend fun rootFolders() =
        ArrHttp.get(config, "rootfolder").objects().mapNotNull { o ->
            val id = o.int("id"); val path = o.str("path")
            if (id != null && path != null) RootFolder(id, path, o.long("freeSpace")) else null
        }

    /** Sonarr v3 needs a languageProfileId; Sonarr v4 removed language profiles (the call 404s there). */
    private suspend fun languageProfileId(): Int? = runCatching {
        ArrHttp.get(config, "languageprofile").objects().firstNotNullOfOrNull { it.int("id") }
    }.getOrNull()

    override suspend fun add(item: MediaItem, options: AddOptions) {
        val extra = mutableListOf(
            "qualityProfileId" to options.qualityProfileId.json(),
            "rootFolderPath" to options.rootFolderPath.json(),
            "monitored" to options.monitored.json(),
            "seasonFolder" to true.json(),
            "addOptions" to mapOf(
                "monitor" to options.episodes,
                "searchForMissingEpisodes" to options.searchNow,
                "searchForCutoffUnmetEpisodes" to false,
            ).json(),
        )
        languageProfileId()?.let { extra += "languageProfileId" to it.json() }
        ArrHttp.post(config, "series", item.raw.with(*extra.toTypedArray()))
    }

    override suspend fun queue(): List<QueueEntry> =
        fetchQueue(config, mapOf("includeSeries" to "true", "includeEpisode" to "true")).map { o ->
            val ep = o.obj("episode")
            val detail = if (ep != null) {
                "S%02dE%02d · %s".format(ep.int("seasonNumber") ?: 0, ep.int("episodeNumber") ?: 0, ep.str("title") ?: "")
            } else o.str("title").orEmpty()
            parseQueue(o, o.obj("series")?.str("title") ?: o.str("title") ?: "Unknown", detail, o.int("seriesId"))
        }.sortedForDisplay()

    private fun JsonObject.toEpisode(): EpisodeRef? {
        val id = int("id") ?: return null
        return EpisodeRef(id, int("seasonNumber") ?: 0, int("episodeNumber") ?: 0, str("title") ?: "TBA", bool("hasFile") == true, str("airDateUtc"), int("episodeFileId")?.takeIf { it > 0 && bool("hasFile") == true })
    }

    override suspend fun episodes(seriesId: Int): List<EpisodeRef> =
        ArrHttp.get(config, "episode", mapOf("seriesId" to "$seriesId")).objects()
            .mapNotNull { it.toEpisode() }.sortedWith(compareBy({ it.season }, { it.number }))

    override suspend fun manualImportCandidates(entry: QueueEntry): List<ImportCandidate> {
        val id = entry.downloadId ?: return emptyList()
        return ArrHttp.get(config, "manualimport", mapOf("downloadId" to id, "filterExistingFiles" to "true"))
            .objects().map { o ->
                val series = o.obj("series")
                o.candidateBase().copy(
                    downloadId = o.str("downloadId") ?: id,
                    seriesId = series?.int("id")?.takeIf { it > 0 } ?: entry.mediaId,
                    seriesTitle = series?.str("title") ?: entry.title.takeIf { entry.mediaId != null },
                    seasonNumber = o.int("seasonNumber"),
                    episodes = o["episodes"]?.objects().orEmpty().mapNotNull { it.toEpisode() },
                )
            }
    }

    override suspend fun manualImport(files: List<ImportCandidate>, mode: String): Int? {
        val payload = files.filter { it.seriesId != null && it.episodes.isNotEmpty() }.map { f ->
            mapOf(
                "path" to f.path,
                "folderName" to f.folderName,
                "seriesId" to f.seriesId,
                "episodeIds" to f.episodes.map { it.id }.json(),
                "releaseGroup" to f.releaseGroup,
                "quality" to f.quality,
                "languages" to f.languages,
                "indexerFlags" to f.indexerFlags,
                "releaseType" to f.releaseType,
                "downloadId" to f.downloadId,
            ).filterValues { it != null }.json()
        }
        return runCommand(config, "ManualImport", mapOf("files" to kotlinx.serialization.json.JsonArray(payload), "importMode" to mode.json()))
    }

    override suspend fun calendar(start: LocalDate, end: LocalDate): List<CalendarEntry> {
        val zone = ZoneId.systemDefault()
        val episodes = ArrHttp.get(
            config, "calendar",
            mapOf(
                "start" to start.atStartOfDay(zone).toInstant().toString(),
                "end" to end.plusDays(1).atStartOfDay(zone).toInstant().toString(),
                "includeSeries" to "true",
                "unmonitored" to "false",
            ),
        ).objects()
        return episodes.mapNotNull { e ->
            val instant = e.str("airDateUtc")?.let { runCatching { Instant.parse(it) }.getOrNull() }
            val date = instant?.atZone(zone)?.toLocalDate()
                ?: e.str("airDate")?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
                ?: return@mapNotNull null
            CalendarEntry(
                date = date,
                time = instant,
                title = e.obj("series")?.str("title") ?: "Unknown series",
                detail = "S%02dE%02d · %s".format(e.int("seasonNumber") ?: 0, e.int("episodeNumber") ?: 0, e.str("title") ?: "TBA"),
                hasFile = e.bool("hasFile") == true,
                service = service,
                titleId = e.int("seriesId") ?: e.obj("series")?.int("id"),
                picture = e.obj("series")?.let { it.fanartUrl() ?: it.posterUrl() },
                words = when {
                    e.str("finaleType") == "series" -> "Series finale"
                    e.str("finaleType") == "season" -> "Season finale"
                    e.int("episodeNumber") == 1 && (e.int("seasonNumber") ?: 0) > 0 -> "Season ${e.int("seasonNumber")} begins"
                    e.int("seasonNumber") == 0 -> "Special: ${e.str("title") ?: "TBA"}"
                    else -> "Episode ${e.int("episodeNumber") ?: 0}"
                },
            )
        }.sortedWith(compareBy({ it.date }, { it.time }))
    }
}
