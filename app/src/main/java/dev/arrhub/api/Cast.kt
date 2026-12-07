package dev.arrhub.api

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import okhttp3.Request

data class CastMember(val name: String, val character: String?, val photoUrl: String?)

/** Details shown in the expanded card, read loosely from the server's movie/series object. */
data class MediaFacts(
    val genres: List<String>,
    val runtimeMinutes: Int?,
    val certification: String?,
    val rating: Double?,      // 0..10
    val studioOrNetwork: String?,
    val extra: String?,       // e.g. "3 seasons · Continuing"
    val fanartUrl: String?,
)

fun MediaItem.facts(): MediaFacts {
    val r = raw
    val genres = r["genres"]?.arr()?.mapNotNull { (it as? kotlinx.serialization.json.JsonPrimitive)?.content }.orEmpty()
    val ratings = r.obj("ratings")
    // Radarr v4+: ratings.tmdb.value / ratings.imdb.value. Sonarr and Radarr v3: ratings.value.
    val rating = ratings?.obj("imdb")?.double("value")?.takeIf { it > 0 }
        ?: ratings?.obj("tmdb")?.double("value")?.takeIf { it > 0 }
        ?: ratings?.double("value")?.takeIf { it > 0 }
    val fanart = r["images"]?.objects()?.firstOrNull { it.str("coverType") == "fanart" }?.let { it.str("remoteUrl") ?: it.str("url")?.takeIf { u -> u.startsWith("http") } }?.let { sizedImageUrl(it, 780) }
    val seasons = r.int("seasonCount") ?: r["seasons"]?.arr()?.count { (it as? JsonObject)?.int("seasonNumber")?.let { n -> n > 0 } == true }?.takeIf { it > 0 }
    val extra = listOfNotNull(
        seasons?.let { "$it season${if (it == 1) "" else "s"}" },
        r.str("status")?.replaceFirstChar { it.uppercase() }?.takeIf { seasons != null },
    ).joinToString(" · ").ifBlank { null }
    return MediaFacts(
        genres = genres,
        runtimeMinutes = r.int("runtime")?.takeIf { it > 0 },
        certification = r.str("certification")?.takeIf { it.isNotBlank() },
        rating = rating,
        studioOrNetwork = r.str("studio") ?: r.str("network"),
        extra = extra,
        fanartUrl = fanart,
    )
}

/** Plain GET without the server's API key, for public metadata sources. */
internal suspend fun fetchPublicJson(url: String): JsonElement = withContext(Dispatchers.IO) {
    ArrHttp.client.newCall(Request.Builder().url(url).header("Accept", "application/json").build()).execute().use { resp ->
        if (!resp.isSuccessful) throw ArrApiException(resp.code, "HTTP ${resp.code}")
        ArrJson.parseToJsonElement(resp.body?.string().orEmpty())
    }
}

/** Reads a cast list from any of the shapes the sources use (Radarr credit API, Radarr metadata, TVMaze). */
internal fun JsonObject.toCastMember(): CastMember? {
    val person = obj("person")
    val name = str("personName") ?: str("name") ?: str("Name") ?: person?.str("name") ?: return null
    val character = str("character") ?: str("Character") ?: obj("character")?.str("name")
    val photo = person?.obj("image")?.str("medium")
        ?: (this["images"] ?: this["Images"])?.objects()?.firstOrNull()?.let { it.str("remoteUrl") ?: it.str("url") ?: it.str("Url") }
            ?.takeIf { it.startsWith("http") }
    // TMDb "original" headshots are huge; a 185px-wide copy is plenty for a 64dp avatar.
    return CastMember(name, character?.takeIf { it.isNotBlank() }, photo?.replace("/t/p/original/", "/t/p/w185/"))
}
