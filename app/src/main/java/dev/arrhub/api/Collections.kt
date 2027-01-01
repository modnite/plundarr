package dev.arrhub.api

import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonObject

/** A Radarr movie collection (e.g. "The Matrix Collection"). Needs Radarr v4.3 or newer. */
data class MovieCollection(
    val id: Int,
    val title: String,
    val tmdbId: Int,
    val overview: String?,
    val posterUrl: String?,
    val monitored: Boolean,
    val movies: List<CollectionMovie>,
    val raw: JsonObject,
) {
    val missing get() = movies.filter { !it.inLibrary }
    val have get() = movies.count { it.inLibrary }
}

data class CollectionMovie(
    val tmdbId: Int, val title: String, val year: Int?, val posterUrl: String?, val overview: String?, val inLibrary: Boolean,
    val raw: JsonObject? = null,
)

/** The collection's wide picture. */
val MovieCollection.fanart: String? get() = MediaItem(null, title, null, null, null, "", false, false, false, raw).facts().fanartUrl

/** Collections, marked against what's already in the library. */
suspend fun RadarrClient.collections(): List<MovieCollection> = collectionList(libraryTmdbIds())

internal suspend fun RadarrClient.collectionList(owned: Set<Int>): List<MovieCollection> =
    ArrHttp.get(config, "collection").objects()
        .mapNotNull { it.toCollection(owned) }
        .sortedBy { it.title.lowercase().removePrefix("the ") }

private suspend fun RadarrClient.libraryTmdbIds(): Set<Int> =
    ArrHttp.get(config, "movie").objects().mapNotNull { it.int("tmdbId") }.toSet()

private fun JsonObject.toCollection(owned: Set<Int>): MovieCollection? {
    val id = int("id") ?: return null
    return MovieCollection(
        id = id,
        title = str("title") ?: "Collection",
        tmdbId = int("tmdbId") ?: 0,
        overview = str("overview"),
        posterUrl = posterUrl(),
        monitored = bool("monitored") == true,
        movies = this["movies"]?.objects().orEmpty().mapNotNull { m ->
            val t = m.int("tmdbId") ?: return@mapNotNull null
            CollectionMovie(t, m.str("title") ?: "Untitled", m.int("year")?.takeIf { it > 0 }, m.posterUrl(), m.str("overview"), t in owned, m)
        }.sortedBy { it.year ?: 9999 },
        raw = this,
    )
}

/**
 * Radarr creates the collection when the first movie of it is added, but may not have fetched the
 * rest of its movies yet. Waits for it, and asks Radarr to refresh the collection if its list is still empty.
 */
suspend fun RadarrClient.collectionByTmdb(tmdbId: Int, attempts: Int = 12): MovieCollection? {
    var refreshed = false
    var last: MovieCollection? = null
    repeat(attempts) { i ->
        val owned = libraryTmdbIds()
        val found = runCatching {
            ArrHttp.get(config, "collection", mapOf("tmdbId" to "$tmdbId")).let { res ->
                (res.objOrNull()?.let { listOf(it) } ?: res.objects())
            }.firstOrNull { it.int("tmdbId") == tmdbId }?.toCollection(owned)
        }.getOrNull()
        if (found != null) {
            last = found
            // Only the movie just added is listed: the rest haven't been fetched yet.
            if (found.movies.size > 1) return found
            if (!refreshed) {
                refreshed = true
                runCatching {
                    ArrHttp.post(
                        config, "command",
                        kotlinx.serialization.json.buildJsonObject {
                            put("name", kotlinx.serialization.json.JsonPrimitive("RefreshCollections"))
                            put("collectionIds", kotlinx.serialization.json.JsonArray(listOf(kotlinx.serialization.json.JsonPrimitive(found.id))))
                        },
                    )
                }
            }
        }
        if (i < attempts - 1) delay(2_000)
    }
    return last
}

/** Adds every movie of the collection that isn't in the library yet. Returns (added, failed titles). */
suspend fun RadarrClient.addMissing(collection: MovieCollection, options: AddOptions): Pair<Int, List<String>> {
    var added = 0
    val failed = mutableListOf<String>()
    for (m in collection.missing) {
        try {
            val found = ArrHttp.get(config, "movie/lookup/tmdb", mapOf("tmdbId" to "${m.tmdbId}"))
            val obj = found.objOrNull() ?: found.objects().firstOrNull() ?: throw IllegalStateException("not found")
            add(MediaItem(null, m.title, m.year, m.overview, m.posterUrl, "", false, false, false, obj), options)
            added++
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: ArrApiException) {
            if (e.code == 429) throw ArrApiException(429, (if (added > 0) "Added $added. " else "") + e.message, e.body) // the day's titles are used up
            failed += m.title
        } catch (e: Exception) {
            failed += m.title
        }
    }
    return added to failed
}

/** Turns Radarr's own collection monitoring on or off. When on, Radarr adds future movies of the collection by itself. */
suspend fun RadarrClient.setCollectionMonitored(collection: MovieCollection, monitored: Boolean, options: AddOptions?) {
    val body = collection.raw.with(
        *listOfNotNull(
            "monitored" to monitored.json(),
            options?.let { "qualityProfileId" to it.qualityProfileId.json() },
            options?.let { "rootFolderPath" to it.rootFolderPath.json() },
            options?.let { "searchOnAdd" to it.searchNow.json() },
        ).toTypedArray(),
    )
    ArrHttp.put(config, "collection/${collection.id}", body)
}

/** Adds a movie and then the rest of its collection. Returns a summary for the user. */
suspend fun RadarrClient.addWithCollection(item: MediaItem, options: AddOptions): String {
    add(item, options)
    val colTmdb = item.raw.obj("collection")?.int("tmdbId") ?: return "Added ${item.title}"
    val col = collectionByTmdb(colTmdb)
        ?: return "Added ${item.title}. Couldn't find its collection on the server yet, try again from Collections."
    if (col.movies.size <= 1) return "Added ${item.title}. Radarr hasn't loaded the rest of ${col.title} yet, try again from Collections in a minute."
    val (n, failed) = try { addMissing(col, options) } catch (e: ArrApiException) { return "Added ${item.title}. ${e.message}" }
    return buildString {
        append("Added ${item.title}")
        if (n > 0) append(" + $n more from ${col.title}")
        if (failed.isNotEmpty()) append(" · ${failed.size} failed: ${failed.take(3).joinToString()}")
    }
}
