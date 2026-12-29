package dev.arrhub.jellyfin

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import android.content.Context
import android.util.Log
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.arrhub.AppGraph
import dev.arrhub.api.ArrJson
import dev.arrhub.api.LastSeen
import dev.arrhub.api.MediaItem
import dev.arrhub.api.int
import dev.arrhub.api.obj
import dev.arrhub.api.objects
import dev.arrhub.api.str
import dev.arrhub.auth.ArrService
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonElement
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
    /** Series you're partway through, by Jellyfin id. */
    private val seriesInProgress: Map<String, SeriesProgress> = emptyMap(),
) {
    /** For "Continue watching": a half-watched movie, or a series with a half-watched or next episode. */
    fun inProgress(jf: JfItem?): Boolean = jf != null && (jf.canResume || (jf.isSeries && jf.id in seriesInProgress))

    /** When you last watched it (epoch milliseconds). "Continue watching" sorts on this, newest first. */
    fun lastWatched(jf: JfItem?): Long = jf?.let { seriesInProgress[it.id]?.lastWatched ?: it.lastPlayed } ?: 0L

    /** What the shelf names and measures for a title in progress: the movie itself, or the show's current episode. */
    fun current(jf: JfItem): JfItem = seriesInProgress[jf.id]?.episode ?: jf

    /** The episode to play for a series: the one you stopped partway through, otherwise the next one. */
    suspend fun episodeFor(series: JfItem): JfItem? {
        seriesInProgress[series.id]?.halfWatched?.let { id ->
            // Asked again, because it may have been finished or moved on since the list was loaded.
            runCatching { client.item(userId, id) }.getOrNull()?.takeIf { it.canResume }?.let { return it }
        }
        return client.nextUpFor(userId, series.id)
    }

    /** What Play on a show's page plays: [episodeFor], or once everything is watched, the first episode again. */
    suspend fun episodeToPlay(series: JfItem): JfItem? = episodeFor(series)
        ?: client.episodes(userId, series.id, null).let { all -> all.firstOrNull { (it.season ?: 0) > 0 } ?: all.firstOrNull() }

    /** The Jellyfin movie or series for this library item, or null if Jellyfin doesn't have it (yet). */
    fun forItem(service: ArrService, item: MediaItem): JfItem? {
        val raw = item.raw
        val index = if (service == ArrService.RADARR) movies else series
        return index.find(
            tmdb = raw.int("tmdbId"), imdb = raw.str("imdbId"),
            tvdb = if (service == ArrService.SONARR) raw.int("tvdbId") else null,
            // Fallback when Jellyfin's metadata lacks the IDs: same title and year.
            title = item.title, year = item.year,
            // Title alone only for titles that are on disk, so a missing remake can't borrow another version.
            titleOnly = if (service == ArrService.RADARR) !item.missing else item.inLibrary,
        )
    }

    val isEmpty: Boolean get() = movies.size == 0 && series.size == 0

    fun describeNear(service: ArrService, title: String) = (if (service == ArrService.RADARR) movies else series).describeNear(title)
}

/** Where you are in a series: when you last watched any of it, and the episode you stopped partway through. */
class SeriesProgress(val lastWatched: Long, val halfWatched: String?, val episode: JfItem? = null)

internal class ProviderIndex(items: List<Pair<JfItem, JsonObject?>>) {
    private val byTmdb = HashMap<String, JfItem>()
    private val byImdb = HashMap<String, JfItem>()
    private val byTvdb = HashMap<String, JfItem>()
    private val byTitleYear = HashMap<String, JfItem>()
    private val byTitle = HashMap<String, MutableList<JfItem>>()
    /** Per Jellyfin item: its provider IDs (lowercase keys) and its cleaned title and year. */
    private val idsOf = HashMap<String, Map<String, String>>()
    private val unidentified = ArrayList<Triple<JfItem, String, Int?>>()
    private val yearOf = HashMap<String, Int?>()
    val size = items.size

    init {
        for ((item, ids) in items) {
            // Names like "Saw 3D (2010)" from items Jellyfin never identified: split off the year.
            val m = NAME_YEAR.matchEntire(item.name.trim())
            val name = m?.groupValues?.get(1) ?: item.name
            val year = item.year ?: m?.groupValues?.get(2)?.toIntOrNull()
            yearOf[item.id] = year
            byTitleYear.putIfAbsent(titleKey(name, year), item)
            byTitle.getOrPut(norm(name)) { mutableListOf() }.add(item)
            val clean = ids.orEmpty().mapNotNull { (k, v) ->
                (v as? JsonPrimitive)?.content?.takeIf { it.isNotBlank() }?.let { k.lowercase() to it.lowercase() }
            }.toMap()
            idsOf[item.id] = clean
            if (clean.isEmpty()) unidentified += Triple(item, norm(name), year)
            clean["tmdb"]?.let { byTmdb.putIfAbsent(it, item) }
            clean["imdb"]?.let { byImdb.putIfAbsent(it, item) }
            clean["tvdb"]?.let { byTvdb.putIfAbsent(it, item) }
        }
    }

    fun find(tmdb: Int?, imdb: String?, tvdb: Int?, title: String? = null, year: Int? = null, titleOnly: Boolean = false): JfItem? {
        val want = buildMap {
            tmdb?.takeIf { it > 0 }?.let { put("tmdb", it.toString()) }
            imdb?.takeIf { it.isNotBlank() }?.let { put("imdb", it.lowercase()) }
            tvdb?.takeIf { it > 0 }?.let { put("tvdb", it.toString()) }
        }
        want["tvdb"]?.let { byTvdb[it] }?.let { return it }
        want["tmdb"]?.let { byTmdb[it] }?.let { return it }
        want["imdb"]?.let { byImdb[it] }?.let { return it }
        title ?: return null
        // Title fallbacks keep remakes apart (UK Shameless 2004 vs US 2011): the years must agree within one,
        // or one side has no year, and a Jellyfin item whose own IDs name a different title is never taken.
        fun near(c: JfItem) = year == null || yearOf[c.id] == null || kotlin.math.abs(yearOf[c.id]!! - year) <= 1
        fun noConflict(c: JfItem) = idsOf[c.id].orEmpty().none { (k, v) -> want[k] != null && want[k] != v }
        val t = norm(title)
        byTitleYear[titleKey(title, year)]?.takeIf(::noConflict)?.let { return it }
        if (year != null) (byTitleYear[titleKey(title, year - 1)]?.takeIf(::noConflict)
            ?: byTitleYear[titleKey(title, year + 1)]?.takeIf(::noConflict))?.let { return it }
        if (titleOnly) byTitle[t]?.filter { near(it) && noConflict(it) }?.singleOrNull()?.let { return it }
        // Unidentified Jellyfin items (no IDs) with a longer name, e.g. "Saw 3D: The Final Chapter", same year.
        if (year != null) unidentified.filter { (_, n, y) -> n.startsWith(t) && (y == null || kotlin.math.abs(y - year) <= 1) }
            .singleOrNull()?.let { return it.first }
        return null
    }

    /** For the diagnostics log: what Jellyfin has under a similar title, with year and ID keys. */
    fun describeNear(title: String): String {
        val t = norm(title)
        return byTitle.values.asSequence().flatten()
            .filter { norm(it.name).let { n -> n.startsWith(t) || t.startsWith(n) } }
            .take(3).joinToString { "\"${it.name}\" (${yearOf[it.id]}) ids=${idsOf[it.id].orEmpty()}" }
            .ifEmpty { "nothing similar" }
    }

    private fun norm(title: String) = title.lowercase().filter(Char::isLetterOrDigit)
    private fun titleKey(title: String, year: Int?) = norm(title) + "|" + (year ?: 0)

    private companion object { val NAME_YEAR = Regex("""(.+?)\s*\((\d{4})\)""") }
}

/**
 * Every movie or series in Jellyfin, fetched in pages. A single unpaged request isn't safe: servers and proxies
 * can cap how many items one answer holds, which left only the first titles of the library matched.
 */
private suspend fun index(ask: Ask, userId: String, type: String, watched: suspend () -> (JfItem) -> Long = { { it.lastPlayed } }): ProviderIndex {
    val all = ArrayList<Pair<JfItem, JsonObject?>>()
    var start = 0
    var total: Int? = null
    while (start < 100_000) {
        val res = ask("Items", mapOf(
            "userId" to userId, "IncludeItemTypes" to type, "Recursive" to "true",
            "Fields" to "ProviderIds", "EnableImages" to "false", "EnableUserData" to "true",
            // Without this, a user with "Group movies into collections" on gets each collection back as one
            // BoxSet instead of its movies, so every movie in a collection (Iron Man, John Wick, Bad Santa...) went missing.
            "CollapseBoxSetItems" to "false",
            "SortBy" to "SortName,Id", "SortOrder" to "Ascending",
            "StartIndex" to "$start", "Limit" to "$PAGE", "EnableTotalRecordCount" to "true",
        ))
        val obj = res as? JsonObject
        if (total == null) total = obj?.int("TotalRecordCount")
        val page = (obj?.get("Items") ?: res).objects()
        all += page.filterNot { it.str("LocationType").equals("Virtual", ignoreCase = true) }
            .mapNotNull { o -> parseItem(o)?.let { it to o.obj("ProviderIds") } }
        start += page.size
        // Stop on a short or empty page, or once we have everything the server says exists.
        if (page.isEmpty() || page.size < PAGE && (total == null || start >= total)) break
        if (total != null && start >= total) break
    }
    Log.i(LOG_TAG, "indexed ${all.size} Jellyfin ${type.lowercase()} items (server total ${total ?: "?"}), " +
        "${all.count { it.second.isNullOrEmpty() }} without provider IDs")
    all.filter { it.first.canResume }.sortedByDescending { it.first.lastPlayed }.take(30).takeIf { it.isNotEmpty() }?.let { half ->
        Log.i(LOG_TAG, "half-watched ${type.lowercase()}s: " + half.joinToString { (j, _) -> "${j.name} (${java.time.Instant.ofEpochMilli(j.lastPlayed)})" })
    }
    // When Jellyfin has a title twice (say an HD and a 4K library), use the copy that was watched last.
    val time = watched()
    return ProviderIndex(all.sortedByDescending { time(it.first) })
}

private const val PAGE = 500

/** Shows not watched for this long drop out of "Continue watching". The same default as Jellyfin's own Next Up. */
private const val NEXT_UP_DAYS = 365L

/**
 * Series to show under "Continue watching": ones with a half-watched episode (Jellyfin's Resume list) and
 * ones with a next episode after the last one watched (Next Up), each with the time you last watched it.
 */
private suspend fun seriesInProgress(ask: Ask, userId: String): Map<String, SeriesProgress> = coroutineScope {
    fun JsonElement?.list() = this?.let { (it as? JsonObject)?.get("Items") ?: it }?.objects()?.mapNotNull(::parseItem).orEmpty()
    val halfWatchedNow = async { runCatching {
        ask("UserItems/Resume", mapOf("userId" to userId, "IncludeItemTypes" to "Episode", "Limit" to "100", "EnableImages" to "false"))
    }.recoverCatching {
        ask("Users/$userId/Items/Resume", mapOf("IncludeItemTypes" to "Episode", "Limit" to "100", "EnableImages" to "false"))
    }.getOrNull().list().filter { it.seriesId != null }
        .groupBy { it.seriesId!! }.mapValues { (_, eps) -> eps.maxBy { it.lastPlayed } } }
    // Next Up doesn't say when a show was last watched, so that comes from the episodes finished most recently.
    val finishedNow = async { runCatching {
        ask("Items", mapOf(
            "userId" to userId, "IncludeItemTypes" to "Episode", "Recursive" to "true", "Filters" to "IsPlayed",
            "SortBy" to "DatePlayed", "SortOrder" to "Descending", "Limit" to "1000",
            "EnableImages" to "false", "EnableUserData" to "true", "EnableTotalRecordCount" to "false",
        ))
    }.getOrNull().list().filter { it.seriesId != null }
        .groupBy { it.seriesId!! }.mapValues { (_, eps) -> eps.maxOf { it.lastPlayed } } }
    val cutoff = java.time.Instant.now().minus(NEXT_UP_DAYS, java.time.temporal.ChronoUnit.DAYS)
        .truncatedTo(java.time.temporal.ChronoUnit.SECONDS)
    val nextUpNow = async { runCatching {
        ask("Shows/NextUp", mapOf("userId" to userId, "Limit" to "200", "EnableImages" to "false",
            "EnableRewatching" to "false", "nextUpDateCutoff" to cutoff.toString()))
    }.getOrNull().list()
        // The very first episode means nothing has been watched yet.
        .filterNot { it.season == 1 && it.episode == 1 && !it.canResume } }
    val halfWatched = halfWatchedNow.await(); val finished = finishedNow.await(); val nextUp = nextUpNow.await()

    val out = HashMap<String, SeriesProgress>()
    for ((id, ep) in halfWatched) {
        // An episode abandoned before you watched others of the show isn't where you are now.
        if (ep.lastPlayed >= (finished[id] ?: 0L)) out[id] = SeriesProgress(ep.lastPlayed, ep.id, ep)
    }
    for (ep in nextUp) ep.seriesId?.let { id ->
        if (id !in out) out[id] = SeriesProgress(maxOf(finished[id] ?: 0L, ep.lastPlayed), null, ep)
    }
    Log.i(LOG_TAG, "series in progress: ${out.size} (${halfWatched.size} with a half-watched episode, ${nextUp.size} next up)")
    val names = (halfWatched.values + nextUp).associate { it.seriesId to it.seriesName }
    Log.i(LOG_TAG, "series order: " + out.entries.sortedByDescending { it.value.lastWatched }.take(30)
        .joinToString { (id, p) -> "${names[id]} (${java.time.Instant.ofEpochMilli(p.lastWatched)})" })
    out
}

/** A question to Jellyfin, or to what it answered last time. */
private typealias Ask = suspend (path: String, query: Map<String, String>) -> JsonElement

/** The same question another day: Next Up's date moves along. */
private fun question(path: String, query: Map<String, String>) = path + (query - "nextUpDateCutoff").toSortedMap()

private fun JellyfinClient.lastKey(userId: String) = "jellyfin $userId ${config.baseUrl}"

/** Builds the lookup. The questions go out together: one after another, each waits for the Wi-Fi again. */
suspend fun JellyfinClient.loadMatches(userId: String): JellyfinMatches = withContext(Dispatchers.Default) {
    val answers = java.util.concurrent.ConcurrentHashMap<String, JsonElement>()
    val found = matches(userId) { path, query -> get(path, query).also { answers[question(path, query)] = it } }
    LastSeen.write(lastKey(userId), JsonObject(answers).toString())
    found
}

/** The lookup as it was the last time, or null. */
suspend fun JellyfinClient.lastMatches(userId: String): JellyfinMatches? = withContext(Dispatchers.Default) {
    val answers = LastSeen.read(lastKey(userId))?.let { runCatching { ArrJson.parseToJsonElement(it) as? JsonObject }.getOrNull() } ?: return@withContext null
    runCatching { matches(userId) { path, query -> answers[question(path, query)] ?: throw java.io.IOException("not asked last time") } }.getOrNull()
}

private suspend fun JellyfinClient.matches(userId: String, ask: Ask): JellyfinMatches = coroutineScope {
    val progress = async { seriesInProgress(ask, userId) }
    val movies = async { index(ask, userId, "Movie") }
    val series = async { index(ask, userId, "Series") { progress.await().let { p -> { item: JfItem -> p[item.id]?.lastWatched ?: 0L } } } }
    JellyfinMatches(this@matches, userId, movies.await(), series.await(), progress.await())
}

/** One shared lookup for the whole app, so every screen that asks reuses the same data. */
private object MatchCache {
    val state = MutableStateFlow<Pair<JellyfinConfig, JellyfinMatches>?>(null)
    /** Why the last try failed, for the config it was tried with; null once Jellyfin answers. */
    val problem = MutableStateFlow<Pair<JellyfinConfig, String>?>(null)
    private val mutex = Mutex()
    private var loadedAt = 0L

    /** What Jellyfin answered last time, until [refresh] knows better. */
    suspend fun last(config: JellyfinConfig) = mutex.withLock {
        val userId = config.userId ?: return@withLock
        if (state.value?.first != config) JellyfinClient(config).lastMatches(userId)?.let { state.value = config to it }
    }

    suspend fun refresh(config: JellyfinConfig, force: Boolean = false) = mutex.withLock {
        val userId = config.userId ?: return@withLock
        val fresh = state.value?.first == config && System.currentTimeMillis() - loadedAt < 15_000
        if (fresh && !force) return@withLock
        try {
            val client = JellyfinClient(config)
            // Downloads watched without a connection count too, so Jellyfin hears about those first.
            Offline.syncPending(client)
            val m = client.loadMatches(userId)
            Log.i(LOG_TAG, "library matches loaded (movies/series indexed: ${!m.isEmpty})")
            state.value = config to m
            loadedAt = System.currentTimeMillis()
            problem.value = null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(LOG_TAG, "loading library matches failed: ${e.javaClass.simpleName}: ${e.message}")
            problem.value = config to if ((e as? JellyfinException)?.code == 401) "Jellyfin no longer accepts your sign-in. Sign in again under Settings > Servers > Jellyfin."
                else if (isLocalAddress(config.host)) "Can't reach Jellyfin at its local address, so Continue watching isn't showing. Connect to your home Wi-Fi or VPN."
                else "Can't reach Jellyfin, so Continue watching isn't showing. Trying again every minute."
            // Jellyfin unreachable: keep the last result. The Radarr/Sonarr library still works without it.
        }
    }
}

/** Reads what Jellyfin answered last time while the app is still starting, so "Continue watching" is there from the first moment. */
internal suspend fun readMatchesEarly() {
    AppGraph.jellyfinStore.current()?.takeIf { it.isReady && it.playbackEnabled }?.let { MatchCache.last(it) }
}

/** Reloads the matches once Jellyfin has the new position, so "Continue watching" is right when the player closes. */
internal suspend fun refreshAfterWatching() {
    MatchCache.state.value?.first?.let { MatchCache.refresh(it, force = true) }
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
    val why = when {
        config == null -> null   // still loading the saved config
        config?.isReady != true -> "Jellyfin not signed in"
        config?.playbackEnabled != true -> "Play in Plundarr is off"
        config?.userId == null -> "no Watch as user (API-key setup)"
        else -> null
    }
    LaunchedEffect(why) { why?.let { Log.i(LOG_TAG, "no library matches: $it") } }
    // API-key setup without a "Watch as" user: if the server has exactly one user, pick it automatically.
    LaunchedEffect(config?.token, config?.userId) {
        val cfg = config ?: return@LaunchedEffect
        if (!cfg.isReady || !cfg.playbackEnabled || cfg.userId != null) return@LaunchedEffect
        runCatching { JellyfinClient(cfg).users() }
            .onSuccess { users ->
                val only = users.singleOrNull()
                if (only != null) {
                    Log.i(LOG_TAG, "picked the only Jellyfin user for Watch as")
                    AppGraph.jellyfinStore.save(cfg.copy(userId = only.id, userName = only.name))
                } else Log.i(LOG_TAG, "${users.size} Jellyfin users; choose one under Settings > Jellyfin > Watch as")
            }
            .onFailure { Log.w(LOG_TAG, "listing users failed: ${it.javaClass.simpleName}: ${it.message}") }
    }
    val cached by MatchCache.state.collectAsState()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(c, lifecycle) {
        if (c == null) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                MatchCache.last(c)
                MatchCache.refresh(c)
                delay(60_000)
            }
        }
    }
    // Something was imported or added: Jellyfin picks it up a few seconds later, then it can play here.
    val libraryChanges by dev.arrhub.ui.LibraryRefresh.requests.collectAsState()
    LaunchedEffect(c, libraryChanges) {
        if (c == null || libraryChanges.isEmpty()) return@LaunchedEffect
        delay(10_000)
        MatchCache.refresh(c)
    }
    return cached?.takeIf { c != null && it.first == c }?.second
}

/** An address that only works at home or over a VPN: a private IP, or a name without a public ending. */
internal fun isLocalAddress(host: String): Boolean {
    val h = host.lowercase()
    val n = h.split('.').map { it.toIntOrNull() }
    if (n.size == 4 && n.all { it != null }) return n[0] == 10 || (n[0] == 192 && n[1] == 168) || (n[0] == 172 && n[1] in 16..31) || (n[0] == 100 && n[1] in 64..127)
    return '.' !in h || h.endsWith(".local") || h.endsWith(".lan") || h.endsWith(".home.arpa") || h.endsWith(".wg")
}

/** One line saying why "Continue watching" is missing, while there is no answer from Jellyfin to show; otherwise null. */
@Composable
fun jellyfinProblem(matches: JellyfinMatches?): String? {
    val config by AppGraph.jellyfinStore.config.collectAsState(initial = null)
    val problem by MatchCache.problem.collectAsState()
    // An API key belongs to nobody, so someone has to be picked. A moment's grace: a server with one user picks itself.
    val nobody = config?.let { it.isReady && it.playbackEnabled && it.userId == null } == true
    val ask by androidx.compose.runtime.produceState(false, nobody) { value = false; if (nobody) { kotlinx.coroutines.delay(4_000); value = true } }
    if (nobody && ask) return "To play here, choose who is watching: Settings, Servers, Watching."
    return problem?.takeIf { matches == null && it.first == config }?.second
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
