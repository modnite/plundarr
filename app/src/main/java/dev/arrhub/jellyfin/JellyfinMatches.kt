package dev.arrhub.jellyfin

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import android.content.Context
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.arrhub.AppGraph
import dev.arrhub.api.MediaItem
import dev.arrhub.api.int
import dev.arrhub.api.obj
import dev.arrhub.api.objects
import dev.arrhub.api.str
import dev.arrhub.auth.ArrService
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Links Radarr movies and Sonarr series to the same titles in Jellyfin, so the existing library
 * can show Play/Resume, progress and watched state. Matched by TMDB/IMDb (movies) and TVDB/TMDB/IMDb (shows).
 */
class JellyfinMatches internal constructor(
    val client: JellyfinClient,
    val userId: String,
    private val movies: ProviderIndex,
    private val series: ProviderIndex,
) {
    /** The Jellyfin movie or series for this library item, or null if Jellyfin doesn't have it (yet). */
    fun forItem(service: ArrService, item: MediaItem): JfItem? {
        val raw = item.raw
        return when (service) {
            ArrService.RADARR -> movies.find(tmdb = raw.int("tmdbId"), imdb = raw.str("imdbId"), tvdb = null)
            ArrService.SONARR -> series.find(tmdb = raw.int("tmdbId"), imdb = raw.str("imdbId"), tvdb = raw.int("tvdbId"))
        }
    }

    val isEmpty: Boolean get() = movies.size == 0 && series.size == 0
}

internal class ProviderIndex(items: List<Pair<JfItem, JsonObject?>>) {
    private val byTmdb = HashMap<String, JfItem>()
    private val byImdb = HashMap<String, JfItem>()
    private val byTvdb = HashMap<String, JfItem>()
    val size = items.size

    init {
        for ((item, ids) in items) {
            ids ?: continue
            for ((k, v) in ids) {
                val value = (v as? JsonPrimitive)?.content?.takeIf { it.isNotBlank() } ?: continue
                when (k.lowercase()) {
                    "tmdb" -> byTmdb.putIfAbsent(value, item)
                    "imdb" -> byImdb.putIfAbsent(value.lowercase(), item)
                    "tvdb" -> byTvdb.putIfAbsent(value, item)
                }
            }
        }
    }

    fun find(tmdb: Int?, imdb: String?, tvdb: Int?): JfItem? =
        tvdb?.takeIf { it > 0 }?.let { byTvdb[it.toString()] }
            ?: tmdb?.takeIf { it > 0 }?.let { byTmdb[it.toString()] }
            ?: imdb?.takeIf { it.isNotBlank() }?.let { byImdb[it.lowercase()] }
}

private suspend fun JellyfinClient.index(userId: String, type: String): ProviderIndex {
    val res = get("Items", mapOf(
        "userId" to userId, "IncludeItemTypes" to type, "Recursive" to "true",
        "Fields" to "ProviderIds", "EnableImages" to "false", "EnableTotalRecordCount" to "false",
    ))
    val list = ((res as? JsonObject)?.get("Items") ?: res).objects()
        .filterNot { it.str("LocationType").equals("Virtual", ignoreCase = true) }
        .mapNotNull { o -> parseItem(o)?.let { it to o.obj("ProviderIds") } }
    return ProviderIndex(list)
}

/** Builds the lookup (two Jellyfin calls). */
suspend fun JellyfinClient.loadMatches(userId: String): JellyfinMatches =
    JellyfinMatches(this, userId, index(userId, "Movie"), index(userId, "Series"))

/** One shared lookup for the whole app, so every screen that asks reuses the same data. */
private object MatchCache {
    val state = MutableStateFlow<Pair<JellyfinConfig, JellyfinMatches>?>(null)
    private val mutex = Mutex()
    private var loadedAt = 0L

    suspend fun refresh(config: JellyfinConfig, force: Boolean = false) = mutex.withLock {
        val userId = config.userId ?: return@withLock
        val fresh = state.value?.first == config && System.currentTimeMillis() - loadedAt < 15_000
        if (fresh && !force) return@withLock
        try {
            state.value = config to JellyfinClient(config).loadMatches(userId)
            loadedAt = System.currentTimeMillis()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Jellyfin unreachable: keep the last result. The Radarr/Sonarr library still works without it.
        }
    }
}

/**
 * Jellyfin matches for the library, or null when Jellyfin isn't set up, in-app playback is off,
 * or no "watch as" user is chosen. Refreshes when the app comes to the front (e.g. after watching)
 * and every 60 seconds while visible; keeps the last result if Jellyfin can't be reached.
 */
@Composable
fun rememberJellyfinMatches(): JellyfinMatches? {
    val config by AppGraph.jellyfinStore.config.collectAsState(initial = null)
    val c = config?.takeIf { it.isReady && it.playbackEnabled && it.userId != null }
    val cached by MatchCache.state.collectAsState()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(c, lifecycle) {
        if (c == null) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                MatchCache.refresh(c)
                delay(60_000)
            }
        }
    }
    return cached?.takeIf { c != null && it.first == c }?.second
}

/** Starts the in-app player for a matched movie or episode. With [resume], continues from Jellyfin's saved spot. */
fun playJellyfin(context: Context, jf: JfItem, resume: Boolean = true) {
    JellyfinPlayerActivity.start(context, jf.id, if (resume) null else 0L)
}

// ---- Shows ----

/** Next episode to watch for a series, or null. */
suspend fun JellyfinClient.nextUpFor(userId: String, seriesId: String): JfItem? =
    get("Shows/NextUp", mapOf("userId" to userId, "seriesId" to seriesId, "Limit" to "1", "Fields" to "Overview"))
        .let { (it as? JsonObject)?.get("Items") ?: it }.objects().firstNotNullOfOrNull(::parseItem)
