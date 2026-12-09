package dev.arrhub.notify

import android.os.Build
import dev.arrhub.api.ArrHttp
import dev.arrhub.api.ArrJson
import dev.arrhub.jellyfin.JellyfinConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request

/** A movie or episode that exists in Jellyfin (has a real file, not a placeholder). */
data class JfLibraryItem(val id: String, val name: String)

/** Read-only lookups in the Jellyfin library, to tell when something is ready to watch. */
class JellyfinLibrary(private val config: JellyfinConfig) {

    suspend fun findMovie(w: PendingWatch): JfLibraryItem? {
        val items = items(mapOf("IncludeItemTypes" to "Movie", "SearchTerm" to w.title))
        val hit = items.firstOrNull { w.tmdbId != null && it.providerId("Tmdb") == w.tmdbId.toString() }
            ?: items.firstOrNull { it.str("Name").equals(w.title, true) && (w.year == null || it.int("ProductionYear") == w.year) }
        return hit?.toItem()
    }

    suspend fun findEpisode(w: PendingWatch): JfLibraryItem? {
        val shows = items(mapOf("IncludeItemTypes" to "Series", "SearchTerm" to w.title))
        val show = shows.firstOrNull { w.tvdbId != null && it.providerId("Tvdb") == w.tvdbId.toString() }
            ?: shows.firstOrNull { it.str("Name").equals(w.title, true) }
            ?: return null
        val showId = show.str("Id") ?: return null
        val q = buildMap {
            w.season?.let { put("season", it.toString()) }
            put("Fields", "LocationType")
            config.userId?.let { put("UserId", it) }
        }
        val eps = get("Shows/$showId/Episodes", q).objOrNull()?.get("Items").asObjects()
        return eps.firstOrNull {
            it.int("IndexNumber") == w.episode && (w.season == null || it.int("ParentIndexNumber") == w.season) &&
                !it.str("LocationType").equals("Virtual", true)
        }?.toItem()
    }

    private suspend fun items(query: Map<String, String>): List<JsonObject> {
        val path = config.userId?.let { "Users/$it/Items" } ?: "Items"
        val res = get(path, query + mapOf("Recursive" to "true", "Fields" to "ProviderIds,LocationType", "Limit" to "30"))
        return res.objOrNull()?.get("Items").asObjects().filterNot { it.str("LocationType").equals("Virtual", true) }
    }

    private suspend fun get(path: String, query: Map<String, String>): JsonElement = withContext(Dispatchers.IO) {
        val url = "${config.baseUrl}/$path".toHttpUrl().newBuilder().apply { query.forEach { (k, v) -> addQueryParameter(k, v) } }.build()
        val req = Request.Builder().url(url).header("Accept", "application/json").header("Authorization", authHeader()).build()
        ArrHttp.client.newCall(req).execute().use { resp ->
            if (resp.code == 401 && config.isReady) dev.arrhub.jellyfin.JellyfinAuthState.rejected(config.token)
            if (!resp.isSuccessful) throw java.io.IOException("Jellyfin answered ${resp.code}")
            if (config.isReady) dev.arrhub.jellyfin.JellyfinAuthState.accepted(config.token)
            ArrJson.parseToJsonElement(resp.body?.string().orEmpty())
        }
    }

    private fun authHeader(): String {
        fun clean(s: String) = s.replace("\"", "").replace(",", " ")
        val device = clean(listOfNotNull(Build.MANUFACTURER, Build.MODEL).joinToString(" ").ifBlank { "Android" })
        return "MediaBrowser Client=\"Plundarr\", Device=\"$device\", DeviceId=\"${clean(dev.arrhub.jellyfin.JellyfinDevice.id)}\", Version=\"0.1.0\", Token=\"${clean(config.token.trim())}\""
    }

    private fun JsonElement?.objOrNull() = this as? JsonObject
    private fun JsonElement?.asObjects(): List<JsonObject> = (this as? JsonArray)?.mapNotNull { it as? JsonObject }.orEmpty()
    private fun JsonObject.str(k: String) = (this[k] as? JsonPrimitive)?.takeIf { it.isString }?.content
    private fun JsonObject.int(k: String) = (this[k] as? JsonPrimitive)?.intOrNull
    private fun JsonObject.providerId(k: String): String? =
        (this["ProviderIds"] as? JsonObject)?.entries?.firstOrNull { it.key.equals(k, true) }?.value?.let { (it as? JsonPrimitive)?.content }
    private fun JsonObject.toItem(): JfLibraryItem? = str("Id")?.let { JfLibraryItem(it, str("Name").orEmpty()) }
}
