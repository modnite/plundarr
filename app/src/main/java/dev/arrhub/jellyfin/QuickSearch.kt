package dev.arrhub.jellyfin

import dev.arrhub.api.ArrApiException
import dev.arrhub.api.ArrClient
import dev.arrhub.api.ArrHttp
import dev.arrhub.api.ArrJson
import dev.arrhub.api.Release
import dev.arrhub.api.ReleaseTarget
import dev.arrhub.api.grab
import dev.arrhub.api.objects
import dev.arrhub.api.releases
import dev.arrhub.api.runCommand
import dev.arrhub.auth.ArrService
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import okhttp3.HttpUrl.Companion.toHttpUrl

// Plundarr Server asks every indexer at once and answers within seconds. Without one, or with an older one, Radarr and
// Sonarr do the search themselves as before.

private fun ReleaseTarget.fields(): Map<String, JsonPrimitive> = when (this) {
    is ReleaseTarget.Movie -> mapOf("engine" to JsonPrimitive("radarr"), "movieId" to JsonPrimitive(id))
    is ReleaseTarget.Season -> mapOf("engine" to JsonPrimitive("sonarr"), "seriesId" to JsonPrimitive(seriesId), "seasonNumber" to JsonPrimitive(number))
    is ReleaseTarget.Episode -> mapOf("engine" to JsonPrimitive("sonarr"), "episodeId" to JsonPrimitive(id))
}

/** What to say about Plundarr's answer to a search for [name]. */
internal fun searchWords(answer: JsonElement, name: String): String {
    val o = answer as? JsonObject
    fun text(k: String) = (o?.get(k) as? JsonPrimitive)?.contentOrNull
    return when {
        text("result") == "grabbed" -> "$name: downloading" + (text("quality")?.takeIf { it.isNotBlank() }?.let { " $it" } ?: "")
        text("result") == "queued" -> "$name is already downloading"
        ((o?.get("found") as? JsonPrimitive)?.intOrNull ?: 0) > 0 -> "No release of $name fits your quality settings"
        else -> "Nothing found for $name yet"
    }
}

/** Finds one movie or episode and starts it. Answers with what to say about it. */
suspend fun ArrClient.findNow(what: ReleaseTarget, name: String): String {
    val root = PlundarrServer.root(config)
    if (root != null) try {
        return searchWords(ArrHttp.postUrl(config, "$root/plundarr/v1/get".toHttpUrl(), JsonObject(what.fields())), name)
    } catch (e: ArrApiException) {
        if (e.code != 404) throw e // an older Plundarr Server
    }
    when (what) {
        is ReleaseTarget.Movie -> runCommand(config, "MoviesSearch", mapOf("movieIds" to JsonArray(listOf(JsonPrimitive(what.id)))))
        is ReleaseTarget.Season -> runCommand(config, "SeasonSearch", mapOf("seriesId" to JsonPrimitive(what.seriesId), "seasonNumber" to JsonPrimitive(what.number)))
        is ReleaseTarget.Episode -> searchEpisode(what.id)
    }
    return "Searching for $name"
}

/** Every release there is. [longer] has Radarr or Sonarr look, which takes up to a minute and can find a little more. */
suspend fun ArrClient.findReleases(what: ReleaseTarget, longer: Boolean): List<Release> {
    val root = if (longer) null else PlundarrServer.root(config)
    if (root != null) try {
        val url = "$root/plundarr/v1/releases".toHttpUrl().newBuilder().apply { what.fields().forEach { (k, v) -> addQueryParameter(k, v.content) } }.build()
        val got = (ArrHttp.getUrl(config, url) as? JsonObject)?.get("items")?.objects().orEmpty()
        if (got.isNotEmpty()) return got.map(::Release)
    } catch (e: CancellationException) { throw e } catch (e: Exception) { /* they search themselves then */ }
    return releases(what)
}

/** Downloads one of [findReleases]. */
suspend fun ArrClient.take(r: Release, what: ReleaseTarget) {
    val root = if (r.quick) PlundarrServer.root(config) else null
    if (root == null) { grab(r, what); return }
    try {
        ArrHttp.postUrl(config, "$root/plundarr/v1/releases".toHttpUrl(), JsonObject(what.fields() + ("guid" to JsonPrimitive(r.guid))))
    } catch (e: ArrApiException) {
        val own = runCatching { ((ArrJson.parseToJsonElement(e.body) as JsonObject)["error"] as JsonPrimitive).contentOrNull }.getOrNull()
        throw JellyfinException(own ?: e.message ?: "That didn't work.")
    }
}

/** The Search button of a movie or show. */
suspend fun ArrClient.searchTitle(item: dev.arrhub.api.MediaItem): String {
    val id = item.id
    if (service == ArrService.RADARR && id != null) return findNow(ReleaseTarget.Movie(id), item.title)
    return if (searchNow(item) != null) "Searching for missing episodes of ${item.title}" else "Couldn't start a search."
}
