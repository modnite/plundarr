package dev.arrhub.api

import dev.arrhub.auth.ArrService

/** How to delete a movie or series from the server's library. */
data class DeleteOptions(
    /** Also delete the media files from disk (cannot be undone). */
    val deleteFiles: Boolean,
    /** Add an import exclusion so import lists don't add it back. */
    val addExclusion: Boolean,
)

/** One media file on disk: a movie file, or an episode file (which may cover several episodes). */
data class MediaFile(val id: Int, val season: Int?, val label: String, val path: String, val size: Long, val quality: String?)

/** Removes one movie (Radarr) or series (Sonarr) from the library. */
suspend fun ArrClient.deleteItem(id: Int, options: DeleteOptions) {
    val (path, exclusionKey) = when (service) {
        ArrService.RADARR -> "movie/$id" to "addImportExclusion"
        ArrService.SONARR -> "series/$id" to "addImportListExclusion"
        ArrService.PROWLARR -> return
    }
    ArrHttp.delete(config, path, mapOf("deleteFiles" to "${options.deleteFiles}", exclusionKey to "${options.addExclusion}"))
}

/**
 * Removes several items one by one, so one failure doesn't block the rest.
 * Returns the ids that could not be deleted, with the error for each.
 */
suspend fun ArrClient.deleteItems(ids: List<Int>, options: DeleteOptions, onProgress: (done: Int) -> Unit = {}): Map<Int, String> {
    val failed = linkedMapOf<Int, String>()
    ids.forEachIndexed { i, id ->
        runCatching { deleteItem(id, options) }.onFailure { e ->
            // A 404 means it's already gone, which is what the user wanted.
            if ((e as? ArrApiException)?.code != 404) failed[id] = e.message ?: "Failed"
        }
        onProgress(i + 1)
    }
    return failed
}

/** Files on disk for a movie or series, sorted by season and episode. */
suspend fun ArrClient.mediaFiles(item: MediaItem): List<MediaFile> {
    val id = item.id ?: return emptyList()
    return when (service) {
        ArrService.RADARR -> ArrHttp.get(config, "moviefile", mapOf("movieId" to "$id")).objects().mapNotNull { o ->
            val fid = o.int("id") ?: return@mapNotNull null
            MediaFile(fid, null, o.str("relativePath") ?: "Movie file", o.str("path") ?: "", o.longOrZero("size"), o.qualityName())
        }
        ArrService.SONARR -> {
            val files = ArrHttp.get(config, "episodefile", mapOf("seriesId" to "$id")).objects()
            // Episode titles, keyed by the file that holds them.
            val byFile = ArrHttp.get(config, "episode", mapOf("seriesId" to "$id")).objects()
                .filter { (it.int("episodeFileId") ?: 0) > 0 }
                .groupBy { it.int("episodeFileId")!! }
            files.mapNotNull { o ->
                val fid = o.int("id") ?: return@mapNotNull null
                val eps = byFile[fid].orEmpty().sortedBy { it.int("episodeNumber") ?: 0 }
                val season = o.int("seasonNumber") ?: eps.firstOrNull()?.int("seasonNumber")
                val label = if (eps.isEmpty()) o.str("relativePath") ?: "Episode file" else {
                    val nums = eps.mapNotNull { it.int("episodeNumber") }
                    val code = "S%02d".format(season ?: 0) + nums.joinToString("") { "E%02d".format(it) }
                    "$code · " + (eps.first().str("title") ?: "")
                }
                MediaFile(fid, season, label, o.str("path") ?: o.str("relativePath") ?: "", o.longOrZero("size"), o.qualityName())
            }.sortedWith(compareBy({ it.season ?: 0 }, { it.label }))
        }
        ArrService.PROWLARR -> emptyList()
    }
}

/** Deletes media files from disk (the movie or series stays in the library, now missing those files). */
suspend fun ArrClient.deleteMediaFiles(ids: List<Int>): Map<Int, String> {
    val path = if (service == ArrService.RADARR) "moviefile" else "episodefile"
    val failed = linkedMapOf<Int, String>()
    ids.forEach { id ->
        runCatching { ArrHttp.delete(config, "$path/$id") }.onFailure { e ->
            if ((e as? ArrApiException)?.code != 404) failed[id] = e.message ?: "Failed"
        }
    }
    return failed
}

private fun kotlinx.serialization.json.JsonObject.longOrZero(key: String): Long =
    (this[key] as? kotlinx.serialization.json.JsonPrimitive)?.content?.toLongOrNull() ?: 0L

private fun kotlinx.serialization.json.JsonObject.qualityName(): String? =
    obj("quality")?.obj("quality")?.str("name")
