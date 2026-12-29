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

/** Radarr v3 API (also served by Radarr v4 and v5 at /api/v3). */
class RadarrClient(override val config: ServerConfig) : ArrClient {
    override val service = ArrService.RADARR

    private fun JsonObject.toItem(): MediaItem {
        val id = int("id")?.takeIf { it > 0 }
        val hasFile = bool("hasFile") == true
        val status = when {
            id == null -> str("status")?.replaceFirstChar { it.uppercase() } ?: ""
            hasFile -> obj("movieFile")?.obj("quality")?.obj("quality")?.lowQualityName() ?: "On disk"
            bool("isAvailable") == false -> "Not yet released"
            bool("monitored") == true -> "Missing"
            else -> "Unmonitored"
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
            missing = id != null && !hasFile,
            raw = this,
        )
    }

    override suspend fun title(id: Int) = (ArrHttp.get(config, "movie/$id").objOrNull() ?: error("It isn't in Radarr any more.")).toItem()

    override suspend fun library() = ArrHttp.get(config, "movie").let { answer ->
        withContext(Dispatchers.Default) { LastSeen.write(lastKey, answer.toString()); items(answer) }
    }
    override suspend fun readLastLibrary() = LastSeen.read(lastKey)?.let { withContext(Dispatchers.Default) { runCatching { items(ArrJson.parseToJsonElement(it)) }.getOrNull() } }
    private fun items(answer: JsonElement) = answer.objects().map { it.toItem() }.sortedBy { it.title.lowercase() }

    override suspend fun cast(item: MediaItem): List<CastMember> {
        // In the library: Radarr's own credits endpoint.
        item.id?.let { id ->
            runCatching {
                ArrHttp.get(config, "credit", mapOf("movieId" to "$id")).objects()
                    .filter { it.str("type").equals("cast", true) }
                    .sortedBy { it.int("order") ?: 999 }
                    .mapNotNull { it.toCastMember() }
            }.getOrNull()?.takeIf { it.isNotEmpty() }?.let { return it.take(12) }
        }
        // Not added yet: Radarr's public metadata service, which the server itself uses for lookups.
        val tmdbId = item.raw.int("tmdbId")?.takeIf { it > 0 } ?: return emptyList()
        return runCatching {
            val m = fetchPublicJson("https://api.radarr.video/v1/movie/$tmdbId").objOrNull() ?: return emptyList()
            val credits = m.obj("Credits") ?: m.obj("credits")
            (credits?.get("Cast") ?: credits?.get("cast"))?.objects().orEmpty()
                .sortedBy { it.int("Order") ?: it.int("order") ?: 999 }
                .mapNotNull { it.toCastMember() }
                .take(12)
        }.getOrDefault(emptyList())
    }

    override suspend fun lookup(term: String) =
        withLibraryDetails(ArrHttp.get(config, "movie/lookup", mapOf("term" to term)).objects().map { it.toItem() })

    override suspend fun qualityProfiles() =
        ArrHttp.get(config, "qualityprofile").objects().mapNotNull { o ->
            o.int("id")?.let { QualityProfile(it, o.str("name") ?: "Profile $it") }
        }

    override suspend fun rootFolders() =
        ArrHttp.get(config, "rootfolder").objects().mapNotNull { o ->
            val id = o.int("id"); val path = o.str("path")
            if (id != null && path != null) RootFolder(id, path, o.long("freeSpace")) else null
        }

    override suspend fun add(item: MediaItem, options: AddOptions) {
        val body = item.raw.with(
            "qualityProfileId" to options.qualityProfileId.json(),
            "rootFolderPath" to options.rootFolderPath.json(),
            "monitored" to options.monitored.json(),
            "minimumAvailability" to "released".json(),   // guess: a sensible default
            "addOptions" to mapOf("searchForMovie" to options.searchNow).json(),
        )
        ArrHttp.post(config, "movie", body)
    }

    override suspend fun queue(): List<QueueEntry> =
        fetchQueue(config, mapOf("includeMovie" to "true")).map { o ->
            val movie = o.obj("movie")
            val title = movie?.let { m -> (m.str("title") ?: "Unknown") + (m.int("year")?.takeIf { it > 0 }?.let { " ($it)" } ?: "") }
                ?: o.str("title") ?: "Unknown"
            parseQueue(o, title, o.str("title").orEmpty(), o.int("movieId"))
        }.sortedForDisplay()

    override suspend fun manualImportCandidates(entry: QueueEntry): List<ImportCandidate> {
        val id = entry.downloadId ?: return emptyList()
        return ArrHttp.get(config, "manualimport", mapOf("downloadId" to id, "filterExistingFiles" to "true"))
            .objects().map { o ->
                val movie = o.obj("movie")
                o.candidateBase().copy(
                    downloadId = o.str("downloadId") ?: id,
                    movieId = movie?.int("id")?.takeIf { it > 0 } ?: entry.mediaId,
                    movieTitle = movie?.str("title") ?: entry.title.takeIf { entry.mediaId != null },
                )
            }
    }

    override suspend fun manualImport(files: List<ImportCandidate>, mode: String): Int? {
        val payload = files.filter { it.movieId != null }.map { f ->
            mapOf(
                "path" to f.path,
                "folderName" to f.folderName,
                "movieId" to f.movieId,
                "releaseGroup" to f.releaseGroup,
                "quality" to f.quality,
                "languages" to f.languages,
                "indexerFlags" to f.indexerFlags,
                "downloadId" to f.downloadId,
            ).filterValues { it != null }.json()
        }
        return runCommand(config, "ManualImport", mapOf("files" to kotlinx.serialization.json.JsonArray(payload), "importMode" to mode.json()))
    }

    override suspend fun calendar(start: LocalDate, end: LocalDate): List<CalendarEntry> {
        val movies = ArrHttp.get(
            config, "calendar",
            mapOf("start" to start.toString(), "end" to end.plusDays(1).toString(), "unmonitored" to "false"),
        ).objects()
        val zone = ZoneId.systemDefault()
        return movies.flatMap { m ->
            listOf("inCinemas" to "In cinemas", "digitalRelease" to "Digital release", "physicalRelease" to "Physical release")
                .mapNotNull { (key, label) ->
                    val instant = m.str(key)?.let { runCatching { Instant.parse(it) }.getOrNull() } ?: return@mapNotNull null
                    val date = instant.atZone(zone).toLocalDate()
                    if (date < start || date > end) return@mapNotNull null
                    CalendarEntry(date, null, m.str("title") ?: "Untitled", label, m.bool("hasFile") == true, service, m.int("id"), m.fanartUrl() ?: m.posterUrl())
                }
        }.sortedBy { it.date }
    }
}
