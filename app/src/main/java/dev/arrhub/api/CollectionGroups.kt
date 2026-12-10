package dev.arrhub.api

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

/*
 * Movies shown grouped by their Radarr collection: "Star Wars Collection" becomes one entry in the
 * library, and opening it shows the movies in it. A collection is grouped once two or more of its
 * movies are in the library.
 */

/** Marks the stand-in item that represents a whole collection in the library. */
private const val GROUP_KEY = "plundarrCollection"
private const val GROUP_SIZE_KEY = "plundarrCollectionSize"

/** TMDb id of the collection this library movie belongs to, if Radarr knows one. */
val MediaItem.collectionTmdbId: Int? get() = raw.obj("collection")?.int("tmdbId")?.takeIf { it > 0 }

/** For a collection stand-in: the collection's TMDb id. Null for ordinary titles. */
val MediaItem.groupId: Int? get() = raw.int(GROUP_KEY)

/** For a collection stand-in: how many of its movies are in the library. */
val MediaItem.groupSize: Int? get() = raw.int(GROUP_SIZE_KEY)

class CollectionGroups(
    /** The library with each grouped collection's movies replaced by one stand-in, in the input's order. */
    val entries: List<MediaItem>,
    /** Collection TMDb id to its movies in the library, oldest first. */
    val members: Map<Int, List<MediaItem>>,
) {
    companion object { fun none(items: List<MediaItem>) = CollectionGroups(items, emptyMap()) }
}

/**
 * Groups [items] (already sorted) by collection. A stand-in takes the place its collection's name would
 * have in a list sorted by [sortKey]. [info] gives names, posters and backdrops; without it the first
 * movie's poster stands in.
 */
fun groupCollections(
    items: List<MediaItem>,
    info: Map<Int, MovieCollection>,
    sortKey: (String) -> String = { it.lowercase() },
): CollectionGroups {
    val members = items.filter { it.collectionTmdbId != null }.groupBy { it.collectionTmdbId!! }
        .filterValues { it.size >= 2 }
        .mapValues { (_, list) -> list.sortedWith(compareBy({ it.year ?: 9999 }, { it.title.lowercase() })) }
    if (members.isEmpty()) return CollectionGroups.none(items)
    val rest = items.filter { it.collectionTmdbId !in members }
    val stands = members.map { (id, list) -> standIn(id, list, info[id]) }.sortedBy { sortKey(it.title) }
    // Merge the stand-ins into the sorted list.
    val out = ArrayList<MediaItem>(rest.size + stands.size)
    var i = 0
    for (item in rest) {
        while (i < stands.size && sortKey(stands[i].title) <= sortKey(item.title)) out += stands[i++]
        out += item
    }
    while (i < stands.size) out += stands[i++]
    return CollectionGroups(out, members)
}

private fun standIn(id: Int, movies: List<MediaItem>, c: MovieCollection?): MediaItem {
    val first = movies.first()
    val name = c?.title ?: first.raw.obj("collection")?.str("title") ?: "Collection"
    val years = movies.mapNotNull { it.year }
    val span = if (years.isEmpty()) null else if (years.min() == years.max()) "${years.min()}" else "${years.min()}–${years.max()}"
    return MediaItem(
        id = -id,   // never clashes with a Radarr id
        title = name,
        year = null,
        overview = c?.overview?.takeIf { it.isNotBlank() },
        posterUrl = c?.posterUrl ?: first.posterUrl,
        status = listOfNotNull("${movies.size} movies", span).joinToString(" · "),
        monitored = true,
        inLibrary = true,
        missing = false,
        raw = buildJsonObject {
            put(GROUP_KEY, JsonPrimitive(id))
            put(GROUP_SIZE_KEY, JsonPrimitive(movies.size))
            put("images", c?.raw?.get("images") ?: first.raw["images"] ?: JsonArray(emptyList()))
        },
    )
}

/** Radarr's collections by TMDb id, marked against [library]. Empty if the server can't list them. */
suspend fun RadarrClient.collectionsFor(library: List<MediaItem>): Map<Int, MovieCollection> {
    if (library.none { it.collectionTmdbId != null }) return emptyMap()
    val owned = library.mapNotNull { it.raw.int("tmdbId") }.toSet()
    return runCatching { collectionList(owned) }.getOrDefault(emptyList()).associateBy { it.tmdbId }
}

/** A collection movie that isn't in the library (see [asItem]), as Radarr's lookup gives it: ready to add. */
suspend fun RadarrClient.lookupMovie(item: MediaItem): MediaItem {
    val tmdb = item.raw.int("tmdbId") ?: return item
    val obj: JsonObject = runCatching {
        ArrHttp.get(config, "movie/lookup/tmdb", mapOf("tmdbId" to "$tmdb")).let { it.objOrNull() ?: it.objects().firstOrNull() }
    }.getOrNull() ?: return item
    return MediaItem(null, obj.str("title") ?: item.title, obj.int("year")?.takeIf { it > 0 } ?: item.year, obj.str("overview") ?: item.overview,
        obj.posterUrl() ?: item.posterUrl, "", false, false, false, obj)
}

/** A collection movie that isn't in the library, as a plain item for a poster. */
fun CollectionMovie.asItem() = MediaItem(
    null, title, year, overview, posterUrl, "Not in your library", false, false, false,
    raw ?: buildJsonObject { put("tmdbId", JsonPrimitive(tmdbId)); put("title", JsonPrimitive(title)) },
)
