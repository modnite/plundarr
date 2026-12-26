package dev.arrhub.ui

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import dev.arrhub.api.ArrClient
import dev.arrhub.api.MediaItem
import dev.arrhub.api.MovieCollection
import dev.arrhub.api.RadarrClient
import dev.arrhub.api.asItem
import dev.arrhub.api.fanart
import dev.arrhub.api.collectionEntries
import dev.arrhub.api.collectionTmdbId
import dev.arrhub.api.collectionsFor
import dev.arrhub.api.facts
import dev.arrhub.api.groupId
import dev.arrhub.api.int
import dev.arrhub.api.lowQuality
import dev.arrhub.api.obj
import dev.arrhub.api.setCollectionMonitored
import dev.arrhub.api.str
import dev.arrhub.auth.ArrService
import dev.arrhub.jellyfin.JellyfinMatches
import dev.arrhub.jellyfin.JfItem
import dev.arrhub.jellyfin.PlayingElsewhere
import dev.arrhub.jellyfin.leftText
import kotlinx.coroutines.launch

/** What the library shows, picked with the button beside its name. LOW: cam, telesync and similar copies (movies, only when there are some). */
enum class LibShow(val label: String, val button: String = label) {
    HOME("Home"), ALL("All"), HAVE("On disk"), MISSING("Missing"), UNWATCHED("Unwatched"), LOW("Cam and telesync copies", "Cam copies"), COLLECTIONS("Collections");

    fun name(movies: Boolean) = if (this == ALL) (if (movies) "All movies" else "All shows") else label
    fun button(movies: Boolean) = if (this == ALL) name(movies) else button
}

/** Movies open on everything with the one you're in the middle of on top; shows on what you're watching. Kept between launches. */
internal class ShowPrefs(ctx: Context, private val service: ArrService) {
    private val prefs = ctx.getSharedPreferences("library_layout", Context.MODE_PRIVATE)
    fun load() = runCatching { LibShow.valueOf(prefs.getString("show_${service.name}", null)!!) }.getOrDefault(if (service == ArrService.RADARR) LibShow.ALL else LibShow.HOME)
        // Cam copies come and go; opening on an empty list of them would look broken.
        .let { if (it == LibShow.LOW) LibShow.ALL else it }
    fun save(s: LibShow) = prefs.edit().putString("show_${service.name}", s.name).apply()
}

/** The space above what is under the header: the status bar and the header's own line. */
@Composable
private fun headerSpace(): Dp = WindowInsets.statusBars.asPaddingValues().calculateTopPadding() + 56.dp

private const val HERO_HEIGHT = 500

@Composable
fun LibraryScreen(
    client: ArrClient,
    shared: Loader<List<MediaItem>>? = null,
    /** Opens the TV remote, offered while another player is on. Null: Jellyfin isn't set up. */
    onOpenRemote: (() -> Unit)? = null,
    /** Opens the downloads, offered when the server can't be reached. Null: no downloads on this device. */
    onOpenDownloads: (() -> Unit)? = null,
    onSearch: () -> Unit = {},
    /** Percent done by library id, for titles downloading right now. */
    downloading: Map<Int, Int> = emptyMap(),
) {
    val own = if (shared == null) rememberLoader(client) { client.library() } else null
    val loader = shared ?: own!!
    val radarr = client as? RadarrClient
    val movies = radarr != null
    val ctx = LocalContext.current
    val showPrefs = remember(client.service) { ShowPrefs(ctx.applicationContext, client.service) }
    var show by rememberSaveable(client.service) { mutableStateOf(showPrefs.load()) }
    var viewOpen by remember(client) { mutableStateOf(false) }
    val playingElsewhere = if (onOpenRemote != null) dev.arrhub.jellyfin.rememberPlayingElsewhere() else null
    var openCol by rememberSaveable(client.service) { mutableStateOf<Int?>(null) }
    var open by remember(client) { mutableStateOf<MediaItem?>(null) }
    // Null unless Jellyfin playback is set up.
    val matches = dev.arrhub.jellyfin.rememberJellyfinMatches()
    val problem = dev.arrhub.jellyfin.jellyfinProblem(matches)
    fun jfFor(item: MediaItem) = matches?.forItem(client.service, item)
    val scope = rememberCoroutineScope()
    // When the page moves by itself (what you're watching appearing or changing order, a title joining the library) the
    // picture under your finger changes just as you tap, which used to start the wrong title. Taps wait a moment then.
    val settleUntil = remember { longArrayOf(0L) }
    fun settling() = android.os.SystemClock.uptimeMillis() < settleUntil[0]
    fun play(item: MediaItem, fromStart: Boolean = false) {
        if (settling()) return
        val jf = jfFor(item) ?: return
        val m = matches ?: return
        when {
            jf.isPlayable -> dev.arrhub.jellyfin.playJellyfin(ctx, jf, resume = !fromStart)
            m.inProgress(jf) -> scope.launch {
                val next = runCatching { m.episodeFor(jf) }.getOrNull()
                if (next != null) dev.arrhub.jellyfin.playJellyfin(ctx, next, resume = !fromStart) else open = item
            }
            else -> open = item
        }
    }
    val layoutPrefs = rememberLibraryLayoutPrefs()
    var layout by remember { mutableStateOf(layoutPrefs.load()) }
    val picks = remember(client) { Picks() }
    val selecting = picks.on
    var deleting by remember(client) { mutableStateOf<List<MediaItem>?>(null) }
    var filesFor by remember(client) { mutableStateOf<Pair<MediaItem, Int?>?>(null) }
    val say = rememberSay()
    val all = (loader.state as? Load.Ok<List<MediaItem>>)?.value.orEmpty()
    val lowItems = remember(all) { if (movies) all.filter { it.lowQuality != null } else emptyList() }
    // Collection names, pictures and the movies not in the library yet, from Radarr's collection list.
    val colInfo by produceState(emptyMap<Int, MovieCollection>(), radarr, all) { if (radarr != null && all.isNotEmpty()) value = radarr.collectionsFor(all) }
    LogUnmatched(client, all, matches)
    BackHandler(enabled = selecting) { picks.stop() }

    // In progress, most recently watched first.
    val resume = remember(all, matches) {
        val m = matches
        if (m == null) emptyList() else all.filter { m.inProgress(jfFor(it)) }.sortedByDescending { m.lastWatched(jfFor(it)) }
    }
    val recent = remember(all) { all.sortedByDescending { it.raw.str("added").orEmpty() } }
    val shown = remember(all, show, matches) {
        all.filter { item ->
            when (show) {
                LibShow.HAVE -> !item.missing
                LibShow.MISSING -> item.missing
                LibShow.UNWATCHED -> matches == null || (jfFor(item)?.let { j -> if (j.isSeries) (j.unplayed ?: 0) > 0 else !j.played } ?: item.missing)
                LibShow.LOW -> item.lowQuality != null
                else -> true
            }
        }
    }
    val order = remember(resume, shown, show) { listOf(resume, shown).map { l -> l.map { it.id } } }
    LaunchedEffect(order) { settleUntil[0] = android.os.SystemClock.uptimeMillis() + 700 }

    fun tap(item: MediaItem) { if (selecting) { if (item.id != null) picks.toggle(item.id) } else if (!settling()) open = item }

    val failed = loader.state as? Load.Failed
    val name = client.service.label()
    val page: @Composable () -> Unit = {
        when {
            failed != null -> Column(Modifier.fillMaxSize()) {
                LibraryHeader(name)
                MessagePage(
                    if (failed.unreachable) "Can't reach your ${name.lowercase()}" else "${client.service.displayName} didn't open the library",
                    when {
                        !failed.unreachable -> failed.message
                        onOpenDownloads != null -> "Check your connection. What you have downloaded still plays."
                        else -> "Check your connection, or the address under Settings, Servers."
                    },
                    Modifier.weight(1f).padding(bottom = LocalNavSpace.current), Glyph.Servers,
                ) {
                    MainButton("Try again", loader.reload, icon = Glyph.Restart)
                    if (onOpenDownloads != null) SideButton("Downloads", onOpenDownloads, icon = Glyph.Download)
                }
            }
            loader.state !is Load.Ok -> Column(Modifier.fillMaxSize()) { LibraryHeader(name); Box(Modifier.weight(1f)) { LoadContent(loader) { } } }
            all.isEmpty() -> Column(Modifier.fillMaxSize()) {
                LibraryHeader(name)
                MessagePage("Nothing here yet", "Search for a ${if (movies) "movie" else "show"} you like and press Add.", Modifier.weight(1f).padding(bottom = LocalNavSpace.current), if (movies) Glyph.Film else Glyph.Tv) {
                    MainButton("Search", onSearch, icon = Glyph.Search)
                }
            }
            else -> {
                // The movie you're in the middle of lights the top of the page.
                val hero = resume.firstOrNull()?.takeIf { movies && show == LibShow.ALL && !selecting }
                val heroArt = remember(hero) { hero?.let { it.facts().fanartUrl ?: it.posterUrl } }
                val art = remember { GlassArt() }
                art.image = rememberSoftArt(heroArt)
                val state = rememberLazyGridState()
                // A different choice starts at its top.
                var seen by rememberSaveable { mutableStateOf(show) }
                // What you're watching arrives a moment after the library: until you scroll, the page stays at its top.
                var touched by rememberSaveable { mutableStateOf(false) }
                LaunchedEffect(state) { androidx.compose.runtime.snapshotFlow { state.isScrollInProgress }.collect { if (it) touched = true } }
                LaunchedEffect(hero?.id, resume.size) { if (!touched) state.scrollToItem(0) }
                LaunchedEffect(show) { if (seen != show) { seen = show; state.scrollToItem(0) } }
                val top = headerSpace()
                val cs = MaterialTheme.colorScheme
                val groups = remember(all, colInfo, show) { if (show == LibShow.COLLECTIONS) collectionEntries(all, colInfo).entries.filter { it.groupId != null } else emptyList() }
                val columns = if (selecting && show == LibShow.HOME) 2 else when { layout.view == LibraryView.LIST || show == LibShow.COLLECTIONS || show == LibShow.HOME && !selecting -> 1; else -> layout.size.columns }
                val wide = androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp
                CompositionLocalProvider(LocalGlassArt provides (if (hero != null) art else null)) {
                    Box(Modifier.fillMaxSize()) {
                        if (hero != null) HeroPicture(heroArt, art) { if (state.firstVisibleItemIndex == 0) -state.firstVisibleItemScrollOffset.toFloat() else Float.NEGATIVE_INFINITY }
                        LazyVerticalGrid(
                            state = state, columns = if (columns == 1 && wide < 700) GridCells.Fixed(1) else if (columns == 1) GridCells.Adaptive(320.dp) else GridCells.Adaptive(((minOf(wide, 420) - 40 - 10 * (columns - 1)) / columns - 1).dp),
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = if (hero != null) 0.dp else top + 14.dp, bottom = 24.dp + LocalNavSpace.current),
                            horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(if (columns == 1) 0.dp else 16.dp),
                        ) {
                            val playing = playingElsewhere?.takeIf { !selecting && show in setOf(LibShow.HOME, LibShow.ALL) }
                            if (hero != null) full("hero") { HeroWords(hero, jfFor(hero), matches, top, { play(hero) }, { play(hero, true) }, { if (!settling()) open = hero }) }
                            if (playing != null) full("playing") {
                                Column {
                                    SlimHeading("Playing on ${playing.device}", top = if (hero != null) 4.dp else 0.dp)
                                    ArtCard(playing.picture, playing.title, playing.detail, { onOpenRemote?.invoke() }, progress = playing.progress)
                                    MainButton("Open the remote", { onOpenRemote?.invoke() }, Modifier.fillMaxWidth(), icon = Glyph.Tv, height = 52.dp)
                                }
                            }
                            if (problem != null && !selecting) full("note") { Prose(problem, Modifier.padding(bottom = 12.dp), 15.sp, cs.onSurfaceVariant) }
                            when {
                                show == LibShow.COLLECTIONS -> {
                                    if (groups.isEmpty()) full("none") { MessagePage("No collections yet", "Radarr lists a collection once a movie from it is in your library.", glyph = Glyph.Film) }
                                    gridItems(groups, key = { "c" + it.groupId }, contentType = { "card" }) { g ->
                                        val c = colInfo[g.groupId]
                                        val members = all.filter { it.collectionTmdbId == g.groupId }
                                        ArtCard(c?.fanart ?: members.firstOrNull()?.facts()?.fanartUrl ?: g.posterUrl, g.title.collectionName(), c?.let { "${it.have} of ${it.movies.size} in your library" } ?: "${members.size} in your library", { if (selecting) picks.toggle(collectionKey(g.groupId)) else openCol = g.groupId }, selected = if (selecting) collectionKey(g.groupId) in picks else null)
                                    }
                                }
                                show == LibShow.HOME && !selecting -> homeItems(resume, recent, matches, ::jfFor, downloading, movies, wide, ::play) { if (!settling()) open = it }
                                else -> {
                                    if (show == LibShow.LOW && radarr != null && lowItems.isNotEmpty() && !selecting) full("note") {
                                        Column {
                                            Prose((if (lowItems.size == 1) "1 cinema recording." else "${lowItems.size} cinema recordings.") + " Upgrade looks for a proper copy.", Modifier.padding(bottom = 12.dp), 16.sp)
                                            MainButton(Upgrades.all?.let { "Upgrading $it" } ?: "Upgrade all", { Upgrades.startAll(radarr, lowItems, say) }, Modifier.fillMaxWidth(), icon = Glyph.Upgrade, enabled = Upgrades.all == null)
                                        }
                                    }
                                    if (hero != null) {
                                        full("recent") { RecentRow(recent.filter { it !in resume }.take(12), ::jfFor, downloading) { if (!settling()) open = it } }
                                        val rest = resume.drop(1)
                                        if (rest.isNotEmpty()) full("also") {
                                            Column {
                                                SlimText("Also started", 16.5.sp, FontWeight.Medium, modifier = Modifier.padding(bottom = 10.dp))
                                                val card = Modifier.width(minOf(280, wide - 80).dp)
                                                LazyRow(bleed(), contentPadding = PaddingValues(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                                    items(rest, key = { it.id ?: 0 }) { m -> WatchCard(m, jfFor(m), matches, card) { play(m) } }
                                                }
                                            }
                                        }
                                        full("all") { SlimText(show.name(true), 16.5.sp, FontWeight.Medium) }
                                    }
                                    val what = if (selecting && show == LibShow.HOME) recent else shown
                                    if (what.isEmpty()) full("none") {
                                        MessagePage("None right now", "No ${name.lowercase()} are in “${show.name(movies)}”.", Modifier.padding(top = 80.dp), if (movies) Glyph.Film else Glyph.Tv) {
                                            MainButton("Show all", { show = LibShow.ALL; showPrefs.save(show) }, icon = Glyph.Check)
                                        }
                                    }
                                    gridItems(what, key = { it.id ?: it.title.hashCode() }, contentType = { "tile" }) { item ->
                                        val status = tileStatus(item, jfFor(item), matches, item.id?.let { downloading[it] })
                                        val pick = if (selecting) item.id in picks else null
                                        when {
                                            layout.view == LibraryView.LIST -> LibraryRow(item, layout.size, status, pick) { tap(item) }
                                            layout.size == ItemSize.LARGE -> ArtCard(item.facts().fanartUrl ?: item.posterUrl, item.title, status, { tap(item) }, selected = pick)
                                            else -> MediaTile(item, status, { tap(item) }, small = layout.size == ItemSize.SMALL, selected = pick)
                                        }
                                    }
                                }
                            }
                        }
                        // The header stays; the page fades out under it once it has moved.
                        Box(Modifier.fillMaxWidth().height(top + 14.dp).drawBehind {
                            val moved = if (hero != null) (state.firstVisibleItemIndex > 0 || state.firstVisibleItemScrollOffset > 90.dp.toPx()) else (state.firstVisibleItemIndex > 0 || state.firstVisibleItemScrollOffset > 0)
                            if (moved) drawRect(Brush.verticalGradient(0f to cs.background, 0.8f to cs.background.copy(alpha = 0.94f), 1f to cs.background.copy(alpha = 0f)))
                        })
                        if (selecting) PickHeader(picks, Modifier.statusBarsPadding().padding(start = 20.dp, end = 20.dp, top = 14.dp))
                        else LibraryHeader(name) {
                            DropPill(show.button(movies), "Showing ${show.name(movies)}. Change what is shown", { viewOpen = true })
                            if (show != LibShow.COLLECTIONS || groups.isNotEmpty()) SelectButton({ picks.start() })
                        }
                        if (selecting) {
                            if (show == LibShow.COLLECTIONS && radarr != null) CollectionBulk(radarr, groups.mapNotNull { it.groupId }, colInfo, picks) { say(it); loader.reload() }
                            else TitleBulk(client, all, if (show == LibShow.HOME) recent else shown, picks, matches)
                            BulkBar(picks, Modifier.align(Alignment.BottomCenter))
                        }
                    }
                }
            }
        }
    }
    page()

    if (viewOpen) ViewSheet(
        onDismiss = { viewOpen = false }, onRefresh = loader.reload, movies = movies,
        options = LibShow.entries.filter { s ->
            when (s) { LibShow.UNWATCHED -> matches != null; LibShow.LOW -> lowItems.isNotEmpty(); LibShow.COLLECTIONS -> movies; else -> true }
        },
        show = show, onShow = { show = it; showPrefs.save(it) },
        layout = layout, onLayout = { layout = it; layoutPrefs.save(it) }, prefs = layoutPrefs,
    )
    openCol?.let { id ->
        if (radarr != null) CollectionPage(
            radarr, colInfo[id], all.filter { it.collectionTmdbId == id }.sortedWith(compareBy({ it.year ?: 9999 }, { it.title.lowercase() })),
            all.firstOrNull { it.collectionTmdbId == id }?.raw?.obj("collection")?.str("title") ?: "Collection",
            matches, downloading, onBack = { openCol = null }, onOpen = { open = it }, onChanged = { say(it); loader.reload() },
        )
    }
    open?.let { asked ->
        // The library's newest copy, so the page follows what happens while it is open.
        val item = remember(all, asked) { all.firstOrNull { it.id == asked.id } } ?: asked
        MediaDetailsDialog(client = client, item = item, onDismiss = { open = null }, onFiles = { filesFor = item to it }, onDelete = { deleting = listOf(item) })
    }
    filesFor?.let { (item, season) -> MediaFilesDialog(client, item, season, onDismiss = { filesFor = null; loader.reload() }) }
    deleting?.let { list ->
        DeleteMediaDialog(
            client, list, onDismiss = { deleting = null },
            onDeleted = { ok, notOk ->
                deleting = null; open = null
                say("Removed " + (if (ok == 1 && list.size == 1) list[0].title else "$ok") + if (notOk > 0) ", $notOk couldn't be removed" else "")
                loader.reload()
            },
        )
    }
}

private fun LazyGridScope.full(key: String, content: @Composable () -> Unit) = item(key = key, span = { GridItemSpan(maxLineSpan) }, contentType = key) { content() }

/** Home: what you're in the middle of as wide pictures, then what came in last. */
private fun LazyGridScope.homeItems(
    resume: List<MediaItem>, recent: List<MediaItem>, matches: JellyfinMatches?, jfFor: (MediaItem) -> JfItem?, downloading: Map<Int, Int>, movies: Boolean, wide: Int,
    onPlay: (MediaItem) -> Unit, onOpen: (MediaItem) -> Unit,
) {
    if (resume.isNotEmpty()) {
        full("cw") { SlimHeading("Continue watching", top = 0.dp) }
        gridItems(resume, key = { "cw" + it.id }, contentType = { "card" }) { m -> WatchCard(m, jfFor(m), matches, Modifier.fillMaxWidth()) { onPlay(m) } }
    }
    full("added") { SlimHeading("Recently added", top = if (resume.isEmpty()) 0.dp else 8.dp, bottom = 10.dp) }
    val across = if (wide >= 700) 5 else 2
    items((recent.size.coerceAtMost(across * 6) + across - 1) / across, key = { "r$it" }, contentType = { "pair" }, span = { GridItemSpan(maxLineSpan) }) { line ->
        Row(Modifier.padding(bottom = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            val some = recent.drop(line * across).take(across)
            some.forEach { m -> Box(Modifier.weight(1f)) { MediaTile(m, tileStatus(m, jfFor(m), matches, m.id?.let { downloading[it] }), { onOpen(m) }) } }
            repeat(across - some.size) { Spacer(Modifier.weight(1f)) }
        }
    }
}

/** The picture behind the top of the page. It moves with the page, in the drawing phase only. */
@Composable
private fun HeroPicture(url: Any?, art: GlassArt, offset: () -> Float) {
    val bg = MaterialTheme.colorScheme.background
    Box(Modifier.fillMaxWidth().height(HERO_HEIGHT.dp).graphicsLayer { translationY = offset().coerceAtLeast(-size.height); alpha = if (offset() < -size.height) 0f else 1f }.glassSource(art)) {
        AsyncImage(url, null, Modifier.matchParentSize(), contentScale = ContentScale.Crop, alignment = BiasAlignment(-0.56f, -1f))
        Box(Modifier.matchParentSize().background(Brush.verticalGradient(0f to bg.copy(alpha = 0.6f), 0.22f to bg.copy(alpha = 0f), 0.38f to bg.copy(alpha = 0f), 0.66f to bg.copy(alpha = 0.67f), 1f to bg)))
    }
}

@Composable
private fun HeroWords(item: MediaItem, jf: JfItem?, matches: JellyfinMatches?, top: Dp, onPlay: () -> Unit, onRestart: () -> Unit, onOpen: () -> Unit) {
    val now = remember(jf, matches) { jf?.let { matches?.current(it) ?: it } }
    val cs = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().padding(top = top + 128.dp, bottom = 2.dp)) {
        Column(Modifier.fillMaxWidth().clickable(remember { androidx.compose.foundation.interaction.MutableInteractionSource() }, null, role = Role.Button, onClickLabel = "Open ${item.title}", onClick = onOpen)) {
            SlimText("Continue watching", 14.5.sp, FontWeight.Medium, cs.soft)
            BigTitle(item.title, Modifier.padding(top = 2.dp, bottom = 4.dp))
            now?.leftText?.let { SlimText(it, 15.5.sp, FontWeight.Normal, cs.soft) }
        }
        ButtonRow(Modifier.padding(top = 14.dp), gap = 10.dp) {
            MainButton("Resume", onPlay, icon = Glyph.Play)
            SideButton("Start over", onRestart, icon = Glyph.Restart)
        }
    }
}

/** A title's name in the large light type: smaller when it is long, on two lines when it is very long. */
@Composable
fun BigTitle(text: String, modifier: Modifier = Modifier, size: Float = 38f) = androidx.compose.material3.Text(
    text, modifier.fitWidth(0.62f, orWrap = true), maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
    style = MaterialTheme.typography.displayMedium.copy(fontSize = size.sp, lineHeight = (size * 1.15f).sp, letterSpacing = (-size * 0.024f).sp),
)

@Composable
private fun RecentRow(list: List<MediaItem>, jfFor: (MediaItem) -> JfItem?, downloading: Map<Int, Int>, onOpen: (MediaItem) -> Unit) = Column {
    SlimText("Recently added", 16.5.sp, FontWeight.Medium, modifier = Modifier.padding(bottom = 9.dp))
    LazyRow(bleed(), contentPadding = PaddingValues(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        items(list, key = { it.id ?: 0 }) { m -> Box(Modifier.width(155.dp)) { MediaTile(m, tileStatus(m, jfFor(m), null, m.id?.let { downloading[it] }), { onOpen(m) }, ratio = 155f / 190f) } }
    }
}

/** Something you're in the middle of: its picture, its name, where you are, and how far. One tap plays it. */
@Composable
private fun WatchCard(item: MediaItem, jf: JfItem?, matches: JellyfinMatches?, modifier: Modifier, onPlay: () -> Unit) {
    val now = remember(jf, matches) { jf?.let { matches?.current(it) ?: it } }
    val at = now?.takeIf { it.isEpisode }?.placeText
    val left = now?.leftText
    ArtCard(
        item.facts().fanartUrl ?: item.posterUrl, item.title,
        if (at != null && left == null) "Next episode: ${at.replaceFirstChar { it.lowercase() }}" else listOfNotNull(at, left).joinToString(" · "), onPlay, modifier, progress = now?.progress, label = "Play ${item.title}",
    )
}

/** A wide picture with its name and one line on it. */
@Composable
fun ArtCard(picture: Any?, title: String, sub: String, onClick: () -> Unit, modifier: Modifier = Modifier, progress: Float? = null, selected: Boolean? = null, height: Dp = 150.dp, label: String? = null) {
    val cs = MaterialTheme.colorScheme
    Box(
        modifier.fillMaxWidth().padding(bottom = 10.dp).height(height).clip(RoundedCornerShape(20.dp)).background(cs.surfaceVariant)
            .clickable(role = Role.Button, onClickLabel = label, onClick = onClick),
    ) {
        if (picture != null) AsyncImage(picture, null, Modifier.matchParentSize(), contentScale = ContentScale.Crop, alignment = BiasAlignment(0f, -0.4f))
        Box(Modifier.matchParentSize().background(Brush.verticalGradient(0.2f to Color.Transparent, 1f to Color(0xCC000000))))
        Column(Modifier.align(Alignment.BottomStart).padding(start = 16.dp, end = 16.dp, bottom = if (progress != null) 18.dp else 16.dp), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            SlimText(title, 20.sp, FontWeight.Medium, Color.White, fit = true)
            if (sub.isNotEmpty()) SlimText(sub, 15.sp, FontWeight.Normal, Color(0xFFE8E8EC), fit = true)
        }
        if (progress != null && progress > 0f) Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().height(5.dp).background(Color.White.copy(alpha = 0.27f))) {
            Box(Modifier.fillMaxWidth(progress.coerceIn(0f, 1f)).height(5.dp).background(LocalAccent.current))
        }
        if (selected != null) SelectBadge(selected, Modifier.align(Alignment.TopEnd).padding(10.dp))
    }
}

/** One title in the list view. */
@Composable
private fun LibraryRow(item: MediaItem, size: ItemSize, status: String, selected: Boolean?, onClick: () -> Unit) {
    val w = when (size) { ItemSize.SMALL -> 44.dp; ItemSize.MEDIUM -> 60.dp; ItemSize.LARGE -> 80.dp }
    SlimRow(
        item.title, onClick, sub = status, height = w * 1.5f + 12.dp, size = if (size == ItemSize.SMALL) 17.sp else 19.sp, subSize = if (size == ItemSize.SMALL) 14.5.sp else 15.5.sp,
        picture = { Poster(item.posterUrl, w) }, trailing = { if (selected != null) SelectBadge(selected, onPicture = false) },
    )
}

/** A small poster in a row. */
@Composable
fun Poster(url: Any?, width: Dp, modifier: Modifier = Modifier, height: Dp = width * 1.5f) =
    AsyncImage(url, null, modifier.size(width, height).clip(RoundedCornerShape(10.dp)).background(MaterialTheme.colorScheme.surfaceVariant), contentScale = ContentScale.Crop)

/** The line under a poster, the thing you'd most want to know first: arriving, how much is left, missing, watched, or on disk. */
fun tileStatus(item: MediaItem, jf: JfItem?, matches: JellyfinMatches?, downloading: Int?): String {
    val now = jf?.let { matches?.current(it) ?: it }
    val stats = item.raw.obj("statistics")
    val have = stats?.int("episodeFileCount"); val of = stats?.int("episodeCount")
    return when {
        downloading != null -> "Downloading $downloading%"
        now?.isEpisode != true && now?.leftText != null -> now.leftText!!
        have != null && of != null && of > 0 -> if (have == 0) "Missing" else "$have of $of on disk"
        item.lowQuality != null -> if (item.lowQuality!!.contains("tele", ignoreCase = true)) "Telesync copy" else "Cam copy"
        jf?.played == true && !item.missing -> "Watched"
        else -> posterStatus(item).orEmpty().replace("Downloaded", "On disk")
    }
}

/** "Season 2, episode 4". */
val JfItem.placeText: String? get() = if (season != null && episode != null) "Season $season, episode $episode" else null

/** "Dune Collection" is called Dune: the page already says it is a collection. */
internal fun String.collectionName() = removeSuffix(" Collection").ifBlank { this }

/** How much of the library Jellyfin knows, and which titles on disk it doesn't (logcat PlundarrJF). */
@Composable
private fun LogUnmatched(client: ArrClient, all: List<MediaItem>, matches: JellyfinMatches?) = LaunchedEffect(matches, all.size) {
    if (matches == null || all.isEmpty()) return@LaunchedEffect
    val onDisk = all.filter { it.inLibrary && !it.missing }
    val missing = onDisk.filter { matches.forItem(client.service, it) == null }
    android.util.Log.i(dev.arrhub.jellyfin.LOG_TAG, "${client.service} library: ${all.size} items, ${onDisk.size} on disk, ${all.count { matches.forItem(client.service, it) != null }} matched, ${missing.size} on disk without a match")
    missing.take(60).forEach {
        android.util.Log.i(dev.arrhub.jellyfin.LOG_TAG, "  unmatched: ${it.title} (${it.year}) tmdb=${it.raw.int("tmdbId")} tvdb=${it.raw.int("tvdbId")} imdb=${it.raw.str("imdbId")}; Jellyfin has: ${matches.describeNear(client.service, it.title)}")
    }
}

/** One collection: its picture, how much of it you have, adding what is missing, following it, and its movies. */
@Composable
private fun CollectionPage(
    client: RadarrClient, c: MovieCollection?, have: List<MediaItem>, name: String, matches: JellyfinMatches?, downloading: Map<Int, Int>,
    onBack: () -> Unit, onOpen: (MediaItem) -> Unit, onChanged: (String) -> Unit,
) {
    BackHandler(onBack = onBack)
    val cs = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    val say = rememberSay()
    WithoutBar()
    var adding by remember { mutableStateOf<List<dev.arrhub.api.CollectionMovie>?>(null) }
    var following by remember { mutableStateOf(false) }
    var followed by remember(c) { mutableStateOf(c?.monitored == true) }
    var busy by remember(c) { mutableStateOf(false) }
    val missing = c?.missing.orEmpty()
    val title = (c?.title ?: name).collectionName()
    val url = c?.fanart ?: have.firstOrNull()?.facts()?.fanartUrl ?: c?.posterUrl
    val art = remember { GlassArt() }
    art.image = rememberSoftArt(url)
    val scroll = androidx.compose.foundation.rememberScrollState()
    CompositionLocalProvider(LocalGlassArt provides art) {
        Box(Modifier.fillMaxSize().background(cs.background).clickable(remember { androidx.compose.foundation.interaction.MutableInteractionSource() }, null) {}) {
            Box(Modifier.fillMaxWidth().height(330.dp).graphicsLayer { translationY = -scroll.value.toFloat() }.glassSource(art)) {
                AsyncImage(url, null, Modifier.matchParentSize(), contentScale = ContentScale.Crop, alignment = BiasAlignment(0.2f, -1f))
                Box(Modifier.matchParentSize().background(Brush.verticalGradient(0f to cs.background.copy(alpha = 0.47f), 0.3f to cs.background.copy(alpha = 0f), 1f to cs.background)))
            }
            Column(
                Modifier.fillMaxSize().verticalScroll(scroll).statusBarsPadding().padding(start = 20.dp, end = 20.dp, top = 162.dp, bottom = 24.dp + LocalNavSpace.current),
            ) {
                BigTitle(title)
                SlimText(if (c != null) "${c.have} of ${c.movies.size} in your library" else "${have.size} in your library", 16.sp, FontWeight.Normal, cs.soft, fit = true)
                Spacer(Modifier.height(14.dp))
                if (missing.isNotEmpty()) MainButton(if (missing.size == 1) "Add the missing one" else "Add the ${missing.size} missing", { adding = missing }, Modifier.fillMaxWidth(), icon = Glyph.Download)
                if (c != null) SlimSwitchRow("Follow collection", followed, { on ->
                    if (on) following = true
                    else {
                        busy = true
                        scope.launch {
                            runCatching { client.setCollectionMonitored(c, false, null) }.onSuccess { followed = false; onChanged("Stopped following $title") }.onFailure { say(it.message ?: "That didn't work.") }
                            busy = false
                        }
                    }
                }, sub = "New ones are added by themselves", height = 72.dp, enabled = !busy)
                if (have.isNotEmpty()) {
                    SlimHeading("In your library", bottom = 8.dp)
                    have.chunked(3).forEach { line ->
                        Row(Modifier.fillMaxWidth().padding(bottom = 10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            line.forEach { m -> MediaTile(m, tileStatus(m, matches?.forItem(client.service, m), matches, m.id?.let { downloading[it] }), { onOpen(m) }, Modifier.weight(1f), small = true, ratio = 110f / 130f) }
                            repeat(3 - line.size) { Spacer(Modifier.weight(1f)) }
                        }
                    }
                }
                if (missing.isNotEmpty()) {
                    SlimHeading("Not in your library")
                    missing.forEach { m ->
                        SlimRow(m.title, null, sub = releasedText(m), glyph = Glyph.Film, trailing = { ActionButton("Add", Glyph.Download, { adding = listOf(m) }) })
                    }
                }
                c?.overview?.takeIf { it.isNotBlank() }?.let { Prose(it, Modifier.padding(top = 16.dp)) }
            }
            BackButton("Collections", onBack, Modifier.statusBarsPadding().padding(start = 20.dp, top = 14.dp))
        }
    }
    adding?.let { list -> CollectionAdd(client, c!!, list, { adding = null }) { adding = null; onChanged(it) } }
    if (following && c != null) CollectionFollow(client, c, { following = false }) { following = false; followed = true; onChanged(it) }
}

/** "2021", or that it isn't out yet. */
internal fun releasedText(m: dev.arrhub.api.CollectionMovie): String {
    val year = m.year ?: return "Not released"
    return if (m.raw?.str("status") in setOf("announced", "inCinemas") && year >= java.time.LocalDate.now().year) "$year, not released yet" else "$year"
}
