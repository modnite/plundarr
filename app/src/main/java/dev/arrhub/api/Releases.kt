package dev.arrhub.api

import dev.arrhub.auth.ArrService
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** One copy an indexer offers, as Radarr or Sonarr judged it. */
class Release(raw: JsonObject) {
    val guid = raw.str("guid").orEmpty()
    val indexerId = raw.int("indexerId") ?: 0
    val title = raw.str("title").orEmpty()
    val quality = raw.obj("quality")?.obj("quality")?.str("name")
    val size = raw.long("size") ?: 0L
    val indexer = raw.str("indexer").orEmpty().replace(Regex("\\s*\\(Prowlarr\\)$"), "")
    private val torrent = raw.str("protocol") == "torrent"
    private val seeders = raw.int("seeders")
    private val hours = (raw["ageHours"] as? JsonPrimitive)?.content?.toDoubleOrNull() ?: ((raw.int("age") ?: 0) * 24.0)
    /** Found by Plundarr Server, which also sends it on. */
    val quick = raw.bool("quick") == true
    val rejected = raw.bool("rejected") == true
    /** Why it wasn't picked by itself. */
    val why = raw.rejectionTexts()
    internal val weight = raw.int("releaseWeight") ?: Int.MAX_VALUE
    val source get() = if (!torrent) "Usenet" else "Torrent" + (seeders?.let { ", $it seeding" } ?: "")
    /** "1080p Blu-ray, x265": what the copy is, without the file name's code. */
    val friendly: String get() {
        val q = quality ?: return title
        val size = Regex("(\\d{3,4})p").find(q)?.value?.replace("2160p", "4K")
        val kind = when {
            "remux" in q.lowercase() -> "Blu-ray, full size"
            "bluray" in q.lowercase() || "br-disk" in q.lowercase() -> "Blu-ray"
            "web" in q.lowercase() -> "web copy"
            "hdtv" in q.lowercase() || "sdtv" in q.lowercase() -> "TV recording"
            "dvd" in q.lowercase() -> "DVD"
            "telesync" in q.lowercase() || "telecine" in q.lowercase() -> "telesync copy"
            "cam" in q.lowercase() -> "cam copy"
            else -> return q
        }
        val codec = if (Regex("(?i)[xh]\\.?265|hevc").containsMatchIn(title)) "x265" else null
        val spoken = languages.filter { it != "English" && it != "Unknown" && it != "Original" }.take(2)
        return (listOf(listOfNotNull(size, kind).joinToString(" ").replaceFirstChar { it.uppercase() }) + listOfNotNull(codec) + spoken).joinToString(", ")
    }
    private val languages = raw["languages"]?.objects().orEmpty().mapNotNull { it.str("name") }
    /** "9.8 GB · 214 seeders · 3 days old". */
    val line: String get() = listOf(formatBytes(size), if (!torrent) "Usenet" else seeders?.let { if (it == 1) "1 seeder" else "$it seeders" } ?: "Torrent", if (hours < 24) "New today" else "$age old").joinToString(" · ")
    /** Why it was turned down, in plain words where the server's own are known. */
    val plainWhy: List<String> get() = why.map { w ->
        val t = w.lowercase()
        when {
            "larger than" in t || "maximum allowed" in t -> "Bigger than your limit"
            "smaller than" in t || "minimum allowed" in t -> "Smaller than your limit"
            "not wanted in profile" in t || "quality profile" in t && "not" in t -> "Not a quality you want"
            "language" in t && ("wanted" in t || "not" in t) -> "Not in the language you want"
            "existing file" in t || "cutoff" in t || "already" in t && "queue" !in t -> "You have one as good"
            "queue" in t -> "Already downloading"
            "blocklist" in t || "blacklist" in t -> "Blocked before"
            "custom format" in t -> "Not the kind you prefer"
            "seeders" in t -> "Too few seeders"
            "sample" in t -> "Only a sample"
            else -> w
        }
    }.distinct()
    val age: String get() {
        fun n(v: Double, one: String) = v.let(Math::round).let { "$it $one" + if (it == 1L) "" else "s" }
        return when {
            hours < 1 -> "New"
            hours < 48 -> n(hours, "hour")
            hours < 24 * 14 -> n(hours / 24, "day")
            hours < 24 * 60 -> n(hours / 168, "week")
            hours < 24 * 730 -> n(hours / 730, "month")
            else -> n(hours / 8760, "year")
        }
    }
}

/** What to look for: a movie, one season of a show, or one episode. */
sealed interface ReleaseTarget {
    data class Movie(val id: Int) : ReleaseTarget
    data class Season(val seriesId: Int, val number: Int) : ReleaseTarget
    data class Episode(val id: Int) : ReleaseTarget
}

/** Asks every indexer what there is. Slow: up to a couple of minutes. The best comes first, turned down ones last. */
suspend fun ArrClient.releases(what: ReleaseTarget): List<Release> {
    val query = when (what) {
        is ReleaseTarget.Movie -> mapOf("movieId" to "${what.id}")
        is ReleaseTarget.Season -> mapOf("seriesId" to "${what.seriesId}", "seasonNumber" to "${what.number}")
        is ReleaseTarget.Episode -> mapOf("episodeId" to "${what.id}")
    }
    return ArrHttp.getSlow(config, "release", query).objects().map(::Release).sortedWith(compareBy({ it.rejected }, { it.weight }))
}

/** Sends one release to the download client, also one that was turned down. */
suspend fun ArrClient.grab(r: Release, what: ReleaseTarget) {
    val body = mutableMapOf("guid" to JsonPrimitive(r.guid), "indexerId" to JsonPrimitive(r.indexerId))
    if (r.rejected) when (what) {
        is ReleaseTarget.Movie -> body["movieId"] = JsonPrimitive(what.id)
        is ReleaseTarget.Episode -> body["episodeId"] = JsonPrimitive(what.id)
        is ReleaseTarget.Season -> { body["seriesId"] = JsonPrimitive(what.seriesId); body["seasonNumber"] = JsonPrimitive(what.number) }
    }
    ArrHttp.post(config, "release", JsonObject(body))
}

/**
 * True when a search for this show would find nothing to do: none of its seasons is monitored, and no monitored
 * episode is missing. Sonarr accepts such a search and then quietly does nothing.
 */
fun MediaItem.nothingToSearch(service: ArrService): Boolean {
    if (service != ArrService.SONARR) return false
    val seasons = raw["seasons"]?.arr()?.objects().orEmpty()
    val stats = raw.obj("statistics") ?: return false
    return seasons.isNotEmpty() && seasons.none { it.bool("monitored") == true } && (stats.int("episodeCount") ?: 0) <= (stats.int("episodeFileCount") ?: 0)
}
