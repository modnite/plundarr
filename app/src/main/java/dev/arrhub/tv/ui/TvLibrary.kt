package dev.arrhub.tv.ui

import dev.arrhub.api.fanart
import dev.arrhub.api.collectionTmdbId
import dev.arrhub.api.groupId
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.layout.layout
import androidx.compose.foundation.layout.width
import dev.arrhub.api.str
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.arrhub.api.ArrClient
import dev.arrhub.api.MediaItem
import dev.arrhub.api.MovieCollection
import dev.arrhub.api.RadarrClient
import dev.arrhub.api.collectionsFor
import dev.arrhub.api.facts
import dev.arrhub.api.lowQuality
import dev.arrhub.auth.ArrService
import dev.arrhub.jellyfin.JellyfinMatches
import dev.arrhub.jellyfin.JfItem
import dev.arrhub.jellyfin.leftText
import dev.arrhub.ui.AppSheet
import dev.arrhub.ui.BigTitle
import dev.arrhub.ui.CollectionBulk
import dev.arrhub.ui.Glyph
import dev.arrhub.ui.ItemSize
import dev.arrhub.ui.LibShow
import dev.arrhub.ui.Load
import dev.arrhub.ui.LoadContent
import dev.arrhub.ui.Loader
import dev.arrhub.ui.MainButton
import dev.arrhub.ui.MessagePage
import dev.arrhub.ui.PickRows
import dev.arrhub.ui.Picks
import dev.arrhub.ui.SlimText
import dev.arrhub.ui.TvPickMark
import dev.arrhub.ui.TvSelectButton
import dev.arrhub.ui.Upgrades
import dev.arrhub.api.collectionEntries
import dev.arrhub.ui.collectionKey
import dev.arrhub.ui.collectionName
import dev.arrhub.ui.rememberSay
import dev.arrhub.ui.soft
import dev.arrhub.ui.tileStatus
import dev.arrhub.ui.RetryQuietly
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Remembers where you were in a library, so coming back from a details page lands on the same poster. */
class LibraryPlace(ctx: android.content.Context, service: ArrService) {
    private val prefs = dev.arrhub.ui.ShowPrefs(ctx.applicationContext, service)
    var list = LazyListState()
    /** Plain field, not state: writing it on every focus move must not recompose the posters. */
    var focusedKey: String? = null
    /** The collection opened from this library (its TMDb id). */
    var collection by mutableStateOf<Int?>(null)
    /** Radarr's collections, kept so a page rebuilt on return (from a title's details) has them at once. */
    var collections by mutableStateOf<Map<Int, MovieCollection>>(emptyMap())
    /** Counted up to ask Radarr about its collections again. */
    var askAgain by mutableStateOf(0)
    /** What the library shows; the same choices as on the phone, kept between launches. */
    var show by mutableStateOf(prefs.load())
        private set
    /** The movie whose picture lights the top of the page. */
    var hero by mutableStateOf<MediaItem?>(null)
    /** The button that opens the choice gets the remote back once the page has changed. */
    internal var toView = false
    /** Picking several titles. */
    val picks = Picks()
    /** Unwatched only: narrows On disk, Missing and Cam copies. */
    var unwatchedOnly by mutableStateOf(false)
        private set
    fun narrow(on: Boolean) { toView = true; unwatchedOnly = on; list = LazyListState(); focusedKey = null }
    fun choose(s: LibShow) { if (s == show) return; toView = true; show = s; prefs.save(s); list = LazyListState(); focusedKey = null }
}

/** The list scrolls itself to whole rows (see TvLibrary), so it skips the default nudge scrolling. */
@OptIn(ExperimentalFoundationApi::class)
internal object NoAutoScroll : BringIntoViewSpec {
    override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float = 0f
}

private enum class Kind { HERO, ROW, WIDE_ROW, GRID, WIDE_GRID, NONE }

/** One line of the page: a row that runs sideways, or one line of the grid. [title] is over it, [head] with the buttons beside it. */
private class Shelf(val key: String, val kind: Kind, val items: List<MediaItem>, val title: String? = null, val head: Boolean = false, val big: Boolean = false)

/** Posters across the grid, by the size picked under Settings, Appearance. */
internal val ItemSize.tvColumns: Int get() = when (this) { ItemSize.SMALL -> 8; ItemSize.MEDIUM -> 6; ItemSize.LARGE -> 4 }

/**
 * TV library for one server. Movies open on the one you're in the middle of, with its picture; then what came in last, and
 * every title in a grid. Shows open on what you're watching as wide pictures.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun TvLibrary(
    client: ArrClient,
    loader: Loader<List<MediaItem>>,
    matches: JellyfinMatches?,
    place: LibraryPlace,
    takeFocus: Boolean = true,
    /** Percent done by library id, for titles downloading right now. */
    downloading: Map<Int, Int> = emptyMap(),
    onSearch: () -> Unit,
    onServers: () -> Unit,
    onOpen: (MediaItem) -> Unit,
) {
    val service = client.service
    val radarr = client as? RadarrClient
    val movies = radarr != null
    val what = if (movies) "movies" else "shows"
    val failed = loader.state as? Load.Failed
    if (failed != null) {
        if (failed.unreachable) RetryQuietly(loader)
        SideEffect { place.hero = null }
        MessagePage(
            if (failed.unreachable) "Can't reach your $what" else "${service.displayName} didn't open the library",
            if (failed.unreachable) "" else failed.message,
            Modifier.padding(top = 72.dp), glyph = Glyph.Servers, parrot = if (failed.unreachable) dev.arrhub.R.drawable.parrot_offline else null,
        ) { MainButton("Try again", loader.reload, Modifier.width(180.dp), icon = Glyph.Restart); dev.arrhub.ui.SideButton("Servers", onServers, Modifier.width(160.dp), icon = Glyph.Settings) }
        return
    }
    LoadContent(loader) { all ->
        if (all.isEmpty()) {
            MessagePage("Nothing here yet", modifier = Modifier.padding(top = 72.dp), parrot = dev.arrhub.R.drawable.parrot_empty) { MainButton("Search", onSearch, icon = Glyph.Search) }
            return@LoadContent
        }
        val ctx = LocalContext.current
        val say = rememberSay()
        val scope = rememberCoroutineScope()
        fun jfFor(m: MediaItem) = matches?.forItem(service, m)
        val colInfo by androidx.compose.runtime.produceState(place.collections, radarr, all, place.askAgain) {
            if (radarr != null) { value = radarr.collectionsFor(all); place.collections = value }
        }
        val sizes = dev.arrhub.ui.LibraryLayoutPrefs.changes.let { c -> androidx.compose.runtime.produceState(c.value) { c.collect { value = it } } }.value
        val size = remember(sizes) { dev.arrhub.ui.LibraryLayoutPrefs(ctx.applicationContext).load().size }
        val low = remember(all) { if (movies) all.filter { it.lowQuality != null } else emptyList() }
        val show = place.show.let { if (it == LibShow.LOW && low.isEmpty() || it == LibShow.UNWATCHED && matches == null) LibShow.ALL else it }
        val picking = place.picks.on
        val resume = remember(all, matches) { if (matches == null) emptyList() else all.filter { matches.inProgress(jfFor(it)) }.sortedByDescending { matches.lastWatched(jfFor(it)) } }
        val hero = resume.firstOrNull()?.takeIf { movies && show == LibShow.ALL && !picking }
        SideEffect { place.hero = hero }
        val recent = remember(all) { all.sortedByDescending { it.raw.str("added").orEmpty() } }
        val narrowed = place.unwatchedOnly && show.canNarrow && matches != null
        val title = show.button(movies) + if (narrowed) ", unwatched" else ""
        val shown = remember(all, matches, show, narrowed) {
            all.filter { m ->
                (!narrowed || dev.arrhub.ui.unwatched(m, jfFor(m))) && when (show) {
                    LibShow.HAVE -> !m.missing
                    LibShow.MISSING -> m.missing
                    LibShow.UNWATCHED -> dev.arrhub.ui.unwatched(m, jfFor(m))
                    LibShow.LOW -> m.lowQuality != null
                    else -> true
                }
            }.sortedWith(compareBy { it.title.lowercase().removePrefix("the ") })
        }
        val groups = remember(all, colInfo, show) { if (show == LibShow.COLLECTIONS) collectionEntries(all, colInfo).entries.filter { it.groupId != null } else emptyList() }
        val shelves = remember(shown, resume, recent, groups, picking, hero) {
            val across = size.tvColumns
            val out = mutableListOf<Shelf>()
            fun grid(list: List<MediaItem>, title: String?, big: Boolean) = list.chunked(across).forEachIndexed { i, line -> out += Shelf("all$i", Kind.GRID, line, if (i == 0) title else null, head = i == 0 && title != null, big = big) }
            when {
                show == LibShow.COLLECTIONS -> {
                    groups.chunked(3).forEachIndexed { i, line -> out += Shelf("col$i", Kind.WIDE_GRID, line, if (i == 0 && !picking) "Collections" else null, head = i == 0 && !picking, big = true) }
                    if (groups.isEmpty()) out += Shelf("none", Kind.NONE, emptyList(), "Collections", head = true, big = true)
                }
                show == LibShow.HOME && !picking -> {
                    if (resume.isNotEmpty()) out += Shelf("resume", Kind.WIDE_ROW, resume.take(30), "Continue watching", head = true)
                    recent.take(across * 5).chunked(across).forEachIndexed { i, line -> out += Shelf("recent$i", Kind.GRID, line, if (i == 0) "Recently added" else null, head = i == 0 && resume.isEmpty()) }
                }
                else -> {
                    if (hero != null) {
                        out += Shelf("hero", Kind.HERO, listOf(hero))
                        out += Shelf("recent", Kind.ROW, recent.filter { it !in resume }.take(30), "Recently added", head = true)
                        if (resume.size > 1) out += Shelf("also", Kind.WIDE_ROW, resume.drop(1), "Also started")
                    }
                    if (shown.isEmpty()) out += Shelf("none", Kind.NONE, emptyList(), title.takeIf { !picking }, head = !picking, big = true)
                    grid(shown, if (picking) null else title, true)
                }
            }
            out
        }
        if (picking) {
            if (show == LibShow.COLLECTIONS && radarr != null) CollectionBulk(radarr, groups.mapNotNull { it.groupId }, colInfo, place.picks) { say(it); loader.reload(); place.askAgain++ }
            else dev.arrhub.ui.TitleBulk(client, all, shown, place.picks, matches)
        }
        val keys = remember(shelves) { shelves.flatMap { sh -> sh.items.map { sh.key + ":" + keyOf(it) } }.toHashSet() }
        val first = shelves.firstOrNull { it.items.isNotEmpty() }?.key
        // What you're watching comes from Jellyfin and lands above the rows a moment after they are up. Until a key is
        // pressed, the page moves up to show it and the focus goes to it.
        val watching = first == "hero" || first == "resume"
        val still = remember { booleanArrayOf(true, watching, false) } // no key yet, it was there, page has focus
        val late = watching && !still[1] && still[0]
        if (late) place.focusedKey = null
        // A poster that's gone (another filter, or it left the library) hands the return spot to the first one.
        val fallback = place.focusedKey.let { it == null || it !in keys }
        val restore = remember { FocusRequester() }
        val list = place.list
        // Select was pressed: the remote goes to the first poster.
        LaunchedEffect(picking) { if (picking) { place.focusedKey = null; list.scrollToItem(0); delay(80); runCatching { restore.requestFocus() } } }
        LaunchedEffect(first) {
            still[1] = watching
            if (late) { list.scrollToItem(0); delay(80); if (still[2]) runCatching { restore.requestFocus() } }
        }
        fun open(m: MediaItem) {
            val g = m.groupId
            when {
                picking -> (if (g != null) collectionKey(g) else m.id)?.let { place.picks.toggle(it) }
                g != null -> place.collection = g
                else -> onOpen(m)
            }
        }
        // TV-style scrolling: the row you move onto settles exactly at the top of the list, title included, so no row is
        // ever half cut. The list itself ignores the default "scroll just enough" requests; rows still scroll sideways.
        val rowSpec = LocalBringIntoViewSpec.current
        CompositionLocalProvider(LocalBringIntoViewSpec provides NoAutoScroll) {
            LazyColumn(
                state = list, contentPadding = PaddingValues(top = 11.dp, bottom = 330.dp), verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxSize().onFocusChanged { still[2] = it.hasFocus }.onPreviewKeyEvent { still[0] = false; false },
            ) {
                itemsIndexed(shelves, key = { _, sh -> sh.key }) { index, shelf ->
                    Column(Modifier.onFocusChanged { if (it.hasFocus) scope.launch { list.animateScrollToItem(if (index == 1 && shelves[0].kind == Kind.HERO) 0 else index) } }) {
                        if (shelf.title != null) Heading(shelf, place, movies, picking, matches != null, low, radarr, groups.isNotEmpty(), loader.reload)
                        val target = { m: MediaItem -> val k = shelf.key + ":" + keyOf(m); if (place.focusedKey == k || fallback && shelf.key == first && shelf.items.first() === m) Modifier.focusRequester(restore) else Modifier }
                        val note = { m: MediaItem -> place.focusedKey = shelf.key + ":" + keyOf(m) }
                        val poster: @Composable (MediaItem, Dp, Dp) -> Unit = { m, w, h ->
                            PosterCard(
                                m, { note(m); open(m) }, target(m), { note(m) }, badge = if (picking) ({ TvPickMark(place.picks, m.id) }) else null,
                                width = w, height = h, status = tileStatus(m, jfFor(m), matches, m.id?.let { downloading[it] }),
                            )
                        }
                        when (shelf.kind) {
                            Kind.HERO -> Hero(shelf.items[0], jfFor(shelf.items[0]), matches, target(shelf.items[0])) { note(shelf.items[0]) }
                            Kind.GRID -> {
                                val w = (864.dp - TvDims.gap * (size.tvColumns - 1)) / size.tvColumns
                                Row(Modifier.padding(start = TvDims.edge), horizontalArrangement = Arrangement.spacedBy(TvDims.gap)) { shelf.items.forEach { m -> androidx.compose.runtime.key(keyOf(m)) { poster(m, w, w * (200f / 134f)) } } }
                            }
                            Kind.ROW, Kind.WIDE_ROW -> CompositionLocalProvider(LocalBringIntoViewSpec provides rowSpec) {
                                // A LazyRow clips to its own bounds: this room keeps the white card whole.
                                LazyRow(Modifier.pullUp(10.dp), contentPadding = PaddingValues(start = TvDims.edge, end = TvDims.edge, top = 10.dp, bottom = 12.dp), horizontalArrangement = Arrangement.spacedBy(if (shelf.kind == Kind.ROW) TvDims.gap else 15.dp)) {
                                    items(shelf.items, key = { keyOf(it) }) { m ->
                                        if (shelf.kind == Kind.ROW) poster(m, TvDims.posterW, 168.dp) else WatchCard(m, jfFor(m), matches, target(m), { note(m) }) { note(m); open(m) }
                                    }
                                }
                            }
                            Kind.WIDE_GRID -> Row(Modifier.padding(start = TvDims.edge, bottom = 6.dp), horizontalArrangement = Arrangement.spacedBy(15.dp)) {
                                shelf.items.forEach { g -> androidx.compose.runtime.key(keyOf(g)) {
                                    val c = colInfo[g.groupId]
                                    val members = all.filter { it.collectionTmdbId == g.groupId }
                                    PictureCard(
                                        c?.fanart ?: members.firstOrNull()?.facts()?.fanartUrl ?: g.posterUrl, g.title.collectionName(),
                                        c?.let { "${it.have} of ${it.movies.size} in your library" } ?: "${members.size} in your library", 278.dp, 136.dp, { note(g); open(g) }, target(g), { note(g) },
                                        badge = if (picking) ({ TvPickMark(place.picks, g.groupId?.let(::collectionKey)) }) else null,
                                    )
                                } }
                            }
                            Kind.NONE -> if (show.nonePose(narrowed) != null) MessagePage(show.noneTitle(narrowed), scroll = false, parrot = show.nonePose(narrowed))
                            else SlimText(if (show == LibShow.COLLECTIONS) "Radarr lists a collection once a movie from it is in your library." else "None right now.", 18.sp, FontWeight.Normal, MaterialTheme.colorScheme.soft, Modifier.padding(start = TvDims.edge, top = 20.dp))
                        }
                    }
                }
            }
        }
        // Put the remote back on the poster you opened (or the first one when the app starts). Not when you just moved onto
        // this page from the top row: focus stays there until you press Down. Keyed on takeFocus: the page can stay
        // composed in the background, so coming back re-asks.
        LaunchedEffect(takeFocus) { if (takeFocus) { delay(80); runCatching { restore.requestFocus() } } }
    }
}

/** Moves what follows up by [by] without taking less room above it: a row's space for the white card over its heading. */
private fun Modifier.pullUp(by: Dp): Modifier = layout { m, c -> val p = m.measure(c); val d = by.roundToPx(); layout(p.width, p.height - d) { p.place(0, -d) } }

/** A heading with, on the page's first one, what it shows, Select and Refresh at the right. */
@Composable
private fun Heading(shelf: Shelf, place: LibraryPlace, movies: Boolean, picking: Boolean, jellyfin: Boolean, low: List<MediaItem>, radarr: RadarrClient?, groups: Boolean, reload: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(start = TvDims.edge, end = TvDims.edge, bottom = if (shelf.head) (if (shelf.big) 16.dp else 10.dp) else 10.dp).then(if (shelf.head) Modifier.height(42.dp) else Modifier.padding(top = 8.dp)),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        SlimText(shelf.title.orEmpty(), if (shelf.big && shelf.head) 22.sp else 17.sp, FontWeight.Medium, modifier = Modifier.weight(1f), fit = true)
        if (!shelf.head || picking) return@Row
        if (place.show == LibShow.LOW && !dev.arrhub.auth.OwnKey.limited && radarr != null && low.isNotEmpty()) UpgradeAllButton(radarr, low)
        TvViewButton(place, movies, jellyfin, low.isNotEmpty())
        if (place.show != LibShow.COLLECTIONS || groups) TvSelectButton(place.picks)
        if (shelf.big && place.show != LibShow.LOW) TvButton("Refresh", { reload(); place.askAgain++ }, icon = Glyph.Restart)
    }
    if (shelf.head && place.show == LibShow.LOW && low.isNotEmpty()) SlimText((if (low.size == 1) "1 cinema recording." else "${low.size} cinema recordings.") + " Upgrade looks for a proper copy.", 17.sp, FontWeight.Normal, MaterialTheme.colorScheme.soft, Modifier.padding(start = TvDims.edge, bottom = 18.dp))
}

/** The button that says what the library shows, and the panel it opens. */
@Composable
private fun TvViewButton(place: LibraryPlace, movies: Boolean, jellyfin: Boolean, low: Boolean) {
    var open by remember { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { if (place.toView) { place.toView = false; repeat(2) { delay(60); runCatching { focus.requestFocus() } } } }
    val label = place.show.button(movies)
    TvButton(label, { open = true }, Modifier.focusRequester(focus).semantics { contentDescription = "Showing: $label" }, after = Glyph.ChevronDown)
    if (open) AppSheet({ open = false }, if (movies) "Which movies?" else "Which shows?") { sheet ->
        val list = LibShow.entries.filter { s -> when (s) { LibShow.UNWATCHED -> jellyfin; LibShow.LOW -> low; LibShow.COLLECTIONS -> movies; else -> true } }
        PickRows(list.map { it.name(movies) }, list.indexOf(place.show), start = sheet.start, height = 50.dp) { i -> sheet.close { place.choose(list[i]) } }
        if (jellyfin && place.show.canNarrow) dev.arrhub.ui.SlimSwitchRow("Unwatched only", place.unwatchedOnly, { on -> sheet.close { place.narrow(on) } }, sub = "In “${place.show.button(movies)}”", height = 62.dp, divider = false, inset = 15.dp)
    }
}

/** The movie you're in the middle of: its name in large light type over its picture, and the buttons to go on. */
@Composable
private fun Hero(m: MediaItem, jf: JfItem?, matches: JellyfinMatches?, first: Modifier, onFocused: () -> Unit) {
    val ctx = LocalContext.current
    val now = jf?.let { matches?.current(it) ?: it }
    val soft = MaterialTheme.colorScheme.soft
    val facts = remember(m) { m.facts() }
    Column(Modifier.padding(start = TvDims.edge, top = 6.dp, bottom = 5.dp).onFocusChanged { if (it.hasFocus) onFocused() }) {
        SlimText("Continue watching", 15.5.sp, FontWeight.Medium, soft)
        BigTitle(m.title, Modifier.padding(end = 330.dp, bottom = 4.dp), 42f)
        SlimText(listOfNotNull(m.year?.takeIf { it > 0 }?.toString(), facts.genres.firstOrNull(), now?.leftText).joinToString(" \u00B7 "), 16.5.sp, FontWeight.Normal, soft, Modifier.padding(bottom = 14.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            TvButton("Resume", { if (jf != null) dev.arrhub.jellyfin.playJellyfin(ctx, jf, resume = true) }, first.then(Modifier.width(158.dp)), icon = Glyph.Play, primary = true, height = 50.dp)
            TvButton("Start over", { if (jf != null) dev.arrhub.jellyfin.playJellyfin(ctx, jf, resume = false) }, Modifier.width(158.dp), icon = Glyph.Restart, height = 50.dp)
        }
    }
}

/** Something you're in the middle of: a wide picture, the name, where you are and how much is left. */
@Composable
private fun WatchCard(m: MediaItem, jf: JfItem?, matches: JellyfinMatches?, modifier: Modifier, onFocused: () -> Unit, onClick: () -> Unit) {
    val now = remember(jf, matches) { jf?.let { matches?.current(it) ?: it } }
    val picture = remember(m, now?.id) { if (now?.isEpisode == true && now.hasPrimary) matches?.client?.imageUrl(now.id, 400) else m.facts().fanartUrl ?: m.posterUrl }
    val at = now?.takeIf { it.isEpisode }?.episode?.let { "episode $it" }
    val left = now?.leftText
    PictureCard(
        picture, m.title, if (at != null && left == null) "Next: $at" else listOfNotNull(at?.replaceFirstChar { it.uppercase() }, left).joinToString(" \u00B7 "),
        278.dp, 156.dp, onClick, modifier, onFocused, progress = now?.takeIf { it.canResume }?.progress,
    )
}

/** Upgrades every cam/telesync movie in the row; the result shows as a toast. */
@Composable
private fun UpgradeAllButton(radarr: RadarrClient, items: List<MediaItem>) {
    val progress = Upgrades.all
    val say = rememberSay()
    TvButton(progress?.let { "Upgrading $it" } ?: "Upgrade all", { Upgrades.startAll(radarr, items, say) }, icon = Glyph.Upgrade)
}

internal fun keyOf(m: MediaItem) = (m.id ?: m.title.hashCode()).toString()
