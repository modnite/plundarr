package dev.arrhub.api

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Radarr's theatre-recorded and pre-release qualities: worth replacing as soon as a proper release exists. */
private val LOW_NAMES = setOf("CAM", "TELESYNC", "TELECINE", "WORKPRINT", "DVDSCR", "REGIONAL")
private val LOW_SOURCES = mapOf("cam" to "CAM", "telesync" to "TELESYNC", "telecine" to "TELECINE", "workprint" to "WORKPRINT")

internal fun JsonObject.lowQualityName(): String? {
    val name = str("name")?.uppercase()
    if (name != null && name in LOW_NAMES) return name
    return LOW_SOURCES[str("source")?.lowercase()]
}

/** The quality name ("CAM", "TELESYNC"…) when a movie's file is a cam, telesync or similar copy; null otherwise. */
val MediaItem.lowQuality: String?
    get() = raw.obj("movieFile")?.obj("quality")?.obj("quality")?.lowQualityName()

sealed interface UpgradeResult {
    data class Grabbed(val release: String, val quality: String) : UpgradeResult
    data object NoneFound : UpgradeResult
    data object AlreadyDownloading : UpgradeResult
}

/**
 * Looks for a better release of a movie whose file is a cam or telesync, and sends the best one to the
 * download client. Radarr's own search won't do this when the quality profile has upgrades turned off
 * (it rejects every release with "does not allow upgrades"), so this runs Radarr's interactive search and
 * grabs the release Radarr ranks highest among those that fail only that check. The import then replaces
 * the old file, because the new quality is higher.
 */
suspend fun RadarrClient.upgrade(item: MediaItem): UpgradeResult {
    val id = item.id ?: return UpgradeResult.NoneFound
    if (queue().any { it.mediaId == id }) return UpgradeResult.AlreadyDownloading
    val releases = ArrHttp.getSlow(config, "release", mapOf("movieId" to "$id")).objects()
    val best = releases.filter { r ->
        val q = r.obj("quality")?.obj("quality")
        q != null && q.lowQualityName() == null && q.str("name") != "Unknown" &&
            r.bool("downloadAllowed") != false &&
            r["rejections"]?.arr().orEmpty().all { (it as? JsonPrimitive)?.content.orEmpty().contains("does not allow upgrades", true) }
    }.minByOrNull { it.int("releaseWeight") ?: Int.MAX_VALUE } ?: return UpgradeResult.NoneFound
    val guid = best.str("guid") ?: return UpgradeResult.NoneFound
    val indexerId = best.int("indexerId") ?: return UpgradeResult.NoneFound
    ArrHttp.post(config, "release", JsonObject(mapOf("guid" to JsonPrimitive(guid), "indexerId" to JsonPrimitive(indexerId))))
    return UpgradeResult.Grabbed(best.str("title").orEmpty(), best.obj("quality")?.obj("quality")?.str("name").orEmpty())
}

/** One line for the result of [upgrade]. */
fun UpgradeResult.describe(title: String): String = when (this) {
    is UpgradeResult.Grabbed -> "$title: downloading $quality. It replaces the old copy when it's done."
    UpgradeResult.NoneFound -> "$title: no better release yet."
    UpgradeResult.AlreadyDownloading -> "$title: already downloading."
}

/** Upgrades several movies one after another; [progress] gets "n of m" as it goes. Returns a summary line. */
suspend fun RadarrClient.upgradeAll(items: List<MediaItem>, progress: (Int, Int) -> Unit = { _, _ -> }): String {
    var grabbed = 0; var none = 0; var busy = 0; var failed = 0
    items.forEachIndexed { i, item ->
        progress(i + 1, items.size)
        when (runCatching { upgrade(item) }.getOrNull()) {
            is UpgradeResult.Grabbed -> grabbed++
            UpgradeResult.NoneFound -> none++
            UpgradeResult.AlreadyDownloading -> busy++
            null -> failed++
        }
    }
    return listOfNotNull(
        "$grabbed downloading".takeIf { grabbed > 0 },
        "$busy already downloading".takeIf { busy > 0 },
        "$none with no better release yet".takeIf { none > 0 },
        "$failed couldn't be searched".takeIf { failed > 0 },
    ).joinToString(", ").replaceFirstChar { it.uppercase() } + "."
}
