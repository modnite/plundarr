package dev.arrhub.api

import dev.arrhub.auth.ArrService
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

private fun List<Int>.ids(): JsonArray = JsonArray(map { JsonPrimitive(it) })

/** Runs [op] on each of [list], one after the other. Returns how many failed. */
suspend fun <T> eachCounting(list: List<T>, op: suspend (T) -> Unit): Int {
    var failed = 0
    for (x in list) try { op(x) } catch (e: CancellationException) { throw e } catch (e: Exception) { failed++ }
    return failed
}

/** Changes the same settings on several library titles with one call. What is null stays as it is. */
suspend fun ArrClient.editTitles(items: List<MediaItem>, monitored: Boolean? = null, qualityProfileId: Int? = null, rootFolder: String? = null) {
    val movies = service == ArrService.RADARR
    val body = buildMap<String, JsonElement> {
        put(if (movies) "movieIds" else "seriesIds", items.mapNotNull { it.id }.ids())
        monitored?.let { put("monitored", JsonPrimitive(it)) }
        qualityProfileId?.let { put("qualityProfileId", JsonPrimitive(it)) }
        rootFolder?.let { put("rootFolderPath", JsonPrimitive(it)); put("moveFiles", JsonPrimitive(true)) }
    }
    ArrHttp.put(config, if (movies) "movie/editor" else "series/editor", JsonObject(body))
}

/** Radarr takes a list; Sonarr searches one show per command. Returns how many couldn't be started. */
suspend fun ArrClient.searchTitles(items: List<MediaItem>): Int {
    if (service == ArrService.RADARR) { runCommand(config, "MoviesSearch", mapOf("movieIds" to items.mapNotNull { it.id }.ids())); return 0 }
    return eachCounting(items) { searchNow(it) }
}

suspend fun ArrClient.searchEpisodes(ids: List<Int>) { runCommand(config, "EpisodeSearch", mapOf("episodeIds" to ids.ids())) }

suspend fun ArrClient.monitorEpisodes(ids: List<Int>, monitored: Boolean) {
    ArrHttp.put(config, "episode/monitor", JsonObject(mapOf("episodeIds" to ids.ids(), "monitored" to JsonPrimitive(monitored))))
}
