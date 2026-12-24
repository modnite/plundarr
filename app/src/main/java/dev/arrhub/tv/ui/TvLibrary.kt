package dev.arrhub.tv.ui

import androidx.compose.material.icons.filled.VideoLibrary
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.size
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.focus.focusProperties
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.arrhub.api.MediaItem
import dev.arrhub.api.MovieCollection
import dev.arrhub.api.RadarrClient
import dev.arrhub.api.asItem
import dev.arrhub.api.collectionTmdbId
import dev.arrhub.api.collectionsFor
import dev.arrhub.api.collectionEntries
import dev.arrhub.api.groupId
import dev.arrhub.api.groupSize
import dev.arrhub.api.lookupMovie
import dev.arrhub.api.obj
import dev.arrhub.api.facts
import dev.arrhub.api.str
import dev.arrhub.api.lowQuality
import androidx.compose.material.icons.filled.Upgrade
import dev.arrhub.auth.ArrService
import dev.arrhub.api.sizedImageUrl
import dev.arrhub.jellyfin.JfItem
import dev.arrhub.jellyfin.leftText
import dev.arrhub.ui.AppSheet
import dev.arrhub.tv.tvPicture
import dev.arrhub.ui.Glyph
import dev.arrhub.ui.SlimBar
import dev.arrhub.ui.SlimRow
import dev.arrhub.ui.SlimSwitchRow
import dev.arrhub.ui.SlimText
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import dev.arrhub.jellyfin.JellyfinMatches
import dev.arrhub.ui.EmptyBox
import dev.arrhub.ui.LoadContent
import dev.arrhub.ui.Loader
import dev.arrhub.ui.accent
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.collectLatest

/** Remembers where you were in a library, so coming back from a details page lands on the same poster. */
class LibraryPlace {
    val list = LazyListState()
    /** Plain field, not state: writing it on every focus move must not recompose the posters. */
    var focusedKey: String? = null
    /** The collection opened from this library (its TMDb id), and where you are inside it. */
    var collection by mutableStateOf<Int?>(null)
    var inside = LibraryPlace.Inner()
    /** Radarr's collections, kept so a page rebuilt on return (from a title's details) has them at once. */
    var collections by mutableStateOf<Map<Int, MovieCollection>>(emptyMap())
    /** Counted up to ask Radarr about its collections again. */
    var askAgain by mutableStateOf(0)
    /** What the Show panel is set to. */
    var filter by mutableStateOf(TvFilter.ALL)
    var unwatched by mutableStateOf(false)
    /** Picking several titles (the Select button beside View). */
    val picks = dev.arrhub.ui.Picks()
    class Inner { val list = LazyListState(); var focusedKey: String? = null }
}

/** What the Show panel offers; the same names as the phone's. */
enum class TvFilter(val label: String) { ALL("All"), MISSING("Missing"), HAVE("On disk"), LOW("Cam/TS"), COLLECTIONS("Collections") }

/** The list scrolls itself to whole rows (see TvLibrary), so it skips the default nudge scrolling. */
@OptIn(ExperimentalFoundationApi::class)
internal object NoAutoScroll : BringIntoViewSpec {
    override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float = 0f
}

private data class Shelf(val title: String, val items: List<MediaItem>, val key: String)

/** Posters across the TV library grid. */
private const val GRID_COLUMNS = 6
/** Space between posters across and down (24 and 28 px of the 1280 px mockup). */
private val GridGapX = 18.dp
private val GridGapY = 18.dp

/** What the button over the library says: what is on the page right now. */
private fun LibraryPlace.viewLabel(movies: Boolean, jellyfin: Boolean): String {
    val what = if (filter == TvFilter.ALL) (if (movies) "All movies" else "All shows") else filter.label
    return when {
        !unwatched || !jellyfin || filter == TvFilter.COLLECTIONS -> what
        filter == TvFilter.ALL -> if (movies) "Unwatched movies" else "Unwatched shows"
        else -> "$what, unwatched"
    }
}

/** The button that says what the library shows, and the panel it opens: which titles, and Unwatched only. */
@Composable
fun TvViewButton(place: LibraryPlace, items: List<MediaItem>, movies: Boolean, jellyfin: Boolean) {
    val cs = MaterialTheme.colorScheme
    var open by remember { mutableStateOf(false) }
    val label = place.viewLabel(movies, jellyfin)
    FocusBox({ open = true }) {
        Row(
            Modifier.background(cs.surfaceVariant).height(40.dp).padding(start = 16.dp, end = 12.dp)
                .semantics { contentDescription = "Showing: $label" },
            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            SlimText(label, 15.sp, FontWeight.SemiBold)
            Icon(Glyph.ChevronDown, null, Modifier.size(16.dp))
        }
    }
    if (open) AppSheet({ open = false }, "Show") { sheet ->
        val low = remember(items) { if (movies) items.count { it.lowQuality != null } else 0 }
        TvFilter.entries.filter {
            when (it) { TvFilter.LOW -> low > 0 || place.filter == it; TvFilter.COLLECTIONS -> movies; else -> true }
        }.forEach { f ->
            val on = place.filter == f
            SlimRow(
                if (f == TvFilter.ALL) (if (movies) "All movies" else "All shows") else f.label,
                { sheet.close { place.filter = f } }, if (on) Modifier.focusRequester(sheet.start) else Modifier,
                value = if (f == TvFilter.LOW && !on) "$low" else null,
                trailing = if (on) ({ Icon(Glyph.Check, "Selected", Modifier.size(19.dp), tint = cs.onSurface) }) else null,
            )
        }
        if (jellyfin) {
            androidx.compose.material3.HorizontalDivider(Modifier.padding(horizontal = 14.dp, vertical = 10.dp), thickness = 1.dp, color = cs.outlineVariant)
            SlimSwitchRow("Unwatched only", place.unwatched, { place.unwatched = it; if (it && place.filter == TvFilter.COLLECTIONS) place.filter = TvFilter.ALL }, divider = false)
        }
    }
}

/** An open collection's button: follow it, or add the movies that are missing. */
@Composable
fun TvManageButton(place: LibraryPlace, radarr: RadarrClient) {
    val c = place.collection?.let { place.collections[it] } ?: return
    var open by remember { mutableStateOf(false) }
    val say = dev.arrhub.ui.rememberSay()
    TvButton("Manage", { open = true }, icon = Glyph.Settings)
    if (open) dev.arrhub.ui.CollectionDialog(radarr, c, onDismiss = { open = false }, onChanged = { open = false; say(it); place.askAgain++; dev.arrhub.ui.LibraryRefresh.request(ArrService.RADARR) })
}

/**
 * TV library for one server: "Continue watching" and "Recently added" rows when they
 * have something, then every title in a six-column grid with its title and status under each poster.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun TvLibrary(
    service: ArrService,
    loader: Loader<List<MediaItem>>,
    matches: JellyfinMatches?,
    place: LibraryPlace,
    takeFocus: Boolean = true,
    /** Movies: offers Collections, each poster opening to that collection's movies. */
    radarr: RadarrClient? = null,
    client: dev.arrhub.api.ArrClient,
    /** False while the page is kept in the background (another section is showing). */
    active: Boolean = true,
    /** Percent done by library id, for titles downloading right now. */
    downloading: Map<Int, Int> = emptyMap(),
    onOpen: (MediaItem) -> Unit,
) {
    // Switching between the library and a collection removes the poster that has focus. Without a place to
    // hold it, focus fell out of the page for a moment. This invisible spot takes it until the new page puts
    // it on a poster; it can only be focused during that switch.
    val holder = remember { FocusRequester() }
    var holding by remember { mutableStateOf(false) }
    fun hold() { holding = true; runCatching { holder.requestFocus() } }
    androidx.compose.foundation.layout.Box(
        Modifier.size(1.dp).focusProperties { canFocus = holding }.focusRequester(holder).focusable(),
    )
    LoadContent(loader) { all ->
        if (all.isEmpty()) { EmptyBox("Nothing in your ${service.displayName} library yet. Use Search to add some.", androidx.compose.material.icons.Icons.Filled.VideoLibrary); return@LoadContent }
        val colInfo by androidx.compose.runtime.produceState(place.collections, radarr, all, place.askAgain) {
            if (radarr != null) { value = radarr.collectionsFor(all); place.collections = value }
        }
        val col = place.collection
        androidx.activity.compose.BackHandler(enabled = active && col != null) { hold(); place.collection = null }
        val scope = rememberCoroutineScope()
        if (col != null && radarr != null) {
            // One collection: its movies in the library, oldest first, then the ones you don't have yet.
            val members = remember(all, col) { all.filter { it.collectionTmdbId == col }.sortedWith(compareBy({ it.year ?: 9999 }, { it.title.lowercase() })) }
            if (members.isEmpty()) { LaunchedEffect(Unit) { place.collection = null }; return@LoadContent }
            val info = colInfo[col]
            val name = info?.title ?: members.first().raw.obj("collection")?.str("title") ?: "Collection"
            val missing = remember(info) { info?.missing?.map { it.asItem() }.orEmpty() }
            if (place.picks.on) dev.arrhub.ui.TitleBulk(radarr, all, members, place.picks, matches)
            androidx.compose.runtime.key(col) {
                ShelfPage(
                    place.inside.list, { place.inside.focusedKey }, { place.inside.focusedKey = it }, takeFocus, all, matches, missing, service, downloading,
                    makeShelves = { perRow -> collectionShelves(name, members, missing, perRow) },
                    onFocusTaken = { holding = false },
                    picks = place.picks,
                    onOpen = { m -> if (place.picks.on) { if (m.inLibrary) m.id?.let { place.picks.toggle(it) } } else if (m.inLibrary) onOpen(m) else scope.launch { onOpen(radarr.lookupMovie(m)) } },
                )
            }
        } else androidx.compose.runtime.key("library") {
            val grouped = radarr != null
            val low = remember(all) { if (radarr != null) all.filter { it.lowQuality != null } else emptyList() }
            val cols = remember(all, colInfo) { if (grouped) collectionEntries(all, colInfo).entries else emptyList() }
            val filter = place.filter
            val unwatched = place.unwatched && matches != null
            val picking = place.picks.on
            if (picking) dev.arrhub.ui.TitleBulk(client, all, remember(all, matches, filter, unwatched, low) { shelves(service, all, matches, GRID_COLUMNS, filter, unwatched, low, cols, true).flatMap { it.items } }, place.picks, matches)
            ShelfPage(
                place.list, { place.focusedKey }, { place.focusedKey = it }, takeFocus, all, matches, listOf(colInfo, filter, unwatched, cols.size, picking), service, downloading,
                makeShelves = { perRow -> shelves(service, all, matches, perRow, filter, unwatched, low, cols, picking) },
                picks = place.picks,
                onFocusTaken = { holding = false },
                onOpen = { m ->
                    val g = m.groupId
                    if (picking) m.id?.let { place.picks.toggle(it) }
                    else if (g != null) { hold(); place.inside = LibraryPlace.Inner(); place.collection = g } else onOpen(m)
                },
                lead = { if (radarr != null && filter == TvFilter.LOW && low.isNotEmpty() && !picking) UpgradeAllButton(radarr, low) },
            )
        }
    }
}

/** The page itself, for the library and for a collection: the rows, then the grid. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ShelfPage(
    list: LazyListState,
    getFocused: () -> String?,
    setFocused: (String) -> Unit,
    takeFocus: Boolean,
    all: List<MediaItem>,
    matches: JellyfinMatches?,
    shelfKey: Any?,
    service: ArrService,
    downloading: Map<Int, Int>,
    makeShelves: (perRow: Int) -> List<Shelf>,
    onFocusTaken: () -> Unit,
    picks: dev.arrhub.ui.Picks,
    onOpen: (MediaItem) -> Unit,
    /** Something to put beside the grid's heading (the "Upgrade all" button of Cam/TS), or nothing. */
    lead: @Composable () -> Unit = {},
) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val perRow = GRID_COLUMNS
            val tileW = (maxWidth - TvDims.edge * 2 - GridGapX * (perRow - 1)) / perRow
            val tileH = tileW * 1.5f
            val shelves = remember(all, matches, perRow, shelfKey) { makeShelves(perRow) }
            val keys = remember(shelves) { shelves.flatMap { sh -> sh.items.map { sh.key + ":" + keyOf(it) } }.toHashSet() }
            val first = shelves.firstOrNull { it.items.isNotEmpty() }?.key
            // "Continue watching" comes from Jellyfin and lands above the rows a moment after they are up. Until a
            // key is pressed, the page moves up to show it and the focus goes to its first card.
            val still = remember { booleanArrayOf(true, first == "resume", false) } // no key yet, row was there, page has focus
            val late = first == "resume" && !still[1] && still[0]
            if (late) setFocused("")
            // A poster that's gone (another filter, or it left the library) hands the return spot to the first one.
            val fallback = getFocused().let { it == null || it !in keys }
            val place = remember(list) { CardPlace(getFocused, setFocused) }
            val restore = remember { FocusRequester() }
            // Select was pressed: the remote goes to the first poster.
            val picking = picks.on
            LaunchedEffect(picking) {
                if (picking) { setFocused(""); list.scrollToItem(0); delay(80); runCatching { restore.requestFocus() } }
            }
            LaunchedEffect(first) {
                val move = late
                still[1] = first == "resume"
                if (move) {
                    list.scrollToItem(0)
                    delay(80)
                    if (still[2]) runCatching { restore.requestFocus() }
                }
            }
            // TV-style scrolling: the row you move onto settles exactly at the top of the list, title
            // included, so no row is ever half cut. The list itself ignores the default "scroll just enough"
            // requests; rows still scroll sideways normally.
            val rowSpec = LocalBringIntoViewSpec.current
            val scope = rememberCoroutineScope()
            CompositionLocalProvider(LocalBringIntoViewSpec provides NoAutoScroll) {
            LazyColumn(
                state = list,
                // Room above the top row for the white card of a focused poster, so it isn't cut off where the list starts.
                contentPadding = PaddingValues(top = 16.dp, bottom = 300.dp),
                verticalArrangement = Arrangement.spacedBy(GridGapY),
                modifier = Modifier.fillMaxSize().onFocusChanged { still[2] = it.hasFocus }
                    .onPreviewKeyEvent { still[0] = false; false },
            ) {
                itemsIndexed(shelves, key = { _, sh -> sh.key }) { index, shelf ->
                    val grid = shelf.key.startsWith("all")
                    Column(Modifier.onFocusChanged { if (it.hasFocus) scope.launch { list.animateScrollToItem(index) } }) {
                        if (shelf.items.isEmpty()) {
                            RowTitle(shelf.title)
                        } else if (grid) {
                            if (shelf.key == "all0") Row(Modifier.padding(end = TvDims.edge), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                                RowTitle(shelf.title, Modifier.weight(1f, fill = false))
                                Spacer(Modifier.width(18.dp)); lead()
                            }
                            // The grid, as plain rows so it scrolls cheaply.
                            Row(Modifier.padding(start = TvDims.edge, end = TvDims.edge, top = if (shelf.key == "all0") 9.dp else 0.dp, bottom = 2.dp), horizontalArrangement = Arrangement.spacedBy(GridGapX)) {
                                shelf.items.forEach { m -> Card(m, shelf, first, fallback, place, restore, tileW, tileH, service, matches, downloading, picks, onOpen) }
                            }
                        } else {
                            RowTitle(shelf.title)
                            CompositionLocalProvider(LocalBringIntoViewSpec provides rowSpec) {
                                LazyRow(
                                    // A LazyRow clips to its own bounds: this room keeps the white card whole.
                                    contentPadding = PaddingValues(start = TvDims.edge, end = TvDims.edge, top = 9.dp, bottom = if (shelf.key == "resume") 0.dp else 9.dp),
                                    horizontalArrangement = Arrangement.spacedBy(GridGapX),
                                ) {
                                    items(shelf.items, key = { keyOf(it) }) { m -> Card(m, shelf, first, fallback, place, restore, tileW, tileH, service, matches, downloading, picks, onOpen) }
                                }
                            }
                        }
                    }
                }
            }
            }
            // Put the remote back on the poster you opened (or the first one when the app starts).
            // Not when you just moved onto this page from the top row: focus stays there until you press Down.
            // Keyed on takeFocus: the page can stay composed in the background, so coming back re-asks.
            LaunchedEffect(takeFocus) {
                if (takeFocus) { delay(80); if (runCatching { restore.requestFocus() }.isSuccess) onFocusTaken() }
            }
        }
}

/** Where focus was on a page (see [LibraryPlace]); a plain holder so focus moves don't recompose. */
private class CardPlace(val get: () -> String?, val set: (String) -> Unit) {
    var focusedKey: String?
        get() = get()
        set(v) { if (v != null) set(v) }
}

@Composable
private fun Card(
    m: MediaItem, shelf: Shelf, firstShelf: String?, fallback: Boolean, place: CardPlace, restore: FocusRequester,
    width: androidx.compose.ui.unit.Dp, height: androidx.compose.ui.unit.Dp,
    service: ArrService, matches: JellyfinMatches?, downloading: Map<Int, Int>, picks: dev.arrhub.ui.Picks, onOpen: (MediaItem) -> Unit,
) {
    val key = shelf.key + ":" + keyOf(m)
    val target = place.focusedKey == key || (fallback && shelf.items.firstOrNull() === m && shelf.key == firstShelf)
    if (shelf.key == "resume") {
        ResumeCard(m, matches?.forItem(service, m)?.let { matches.current(it) }, matches, if (target) Modifier.focusRequester(restore) else Modifier, { place.focusedKey = key }) { place.focusedKey = key; onOpen(m) }
        return
    }
    val n = m.groupSize
    val percent = if (n == null) m.id?.let { downloading[it] } else null
    PosterCard(
        m,
        onClick = { place.focusedKey = key; onOpen(m) },
        modifier = if (target) Modifier.focusRequester(restore) else Modifier,
        onFocused = { place.focusedKey = key },
        badge = if (n != null) ({ TvCountBadge(n) }) else ({ dev.arrhub.ui.TvPickMark(picks, m.id) }),
        width = width, height = height,
        status = if (n != null) null else percent?.let { "Downloading $it%" } ?: posterStatus(m)?.let {
            // "2024 · 21/24 episodes" doesn't fit under a poster; the count says more than the year.
            if (it.endsWith(" episodes")) it.substringAfter(" · ") else it
        },
        highlight = percent != null,
    )
}

/** "Continue watching": the picture, the title with its episode, how much is left, and the bar. */
@Composable
private fun ResumeCard(m: MediaItem, now: JfItem?, matches: JellyfinMatches?, modifier: Modifier, onFocused: () -> Unit, onClick: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    val picture = remember(m, now?.id) {
        if (now?.episodeLabel != null && now.hasPrimary) matches?.client?.imageUrl(now.id, 200) else m.facts().fanartUrl?.let { sizedImageUrl(it, 342) } ?: m.posterUrl
    }
    FocusBox(onClick, modifier, shape = RoundedCornerShape(11.dp), onFocused = onFocused) {
        Row(Modifier.size(274.dp, 72.dp).background(cs.surfaceContainer), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            coil3.compose.AsyncImage(
                picture, null, contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                modifier = Modifier.size(108.dp, 72.dp).tvPicture().background(cs.surfaceVariant),
            )
            Column(Modifier.weight(1f).padding(start = 12.dp, end = 13.5.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                SlimText(listOfNotNull(m.title, now?.episodeLabel).joinToString(" "), 14.5.sp, FontWeight.SemiBold)
                SlimText(now?.leftText ?: "Next episode", 12.5.sp, FontWeight.Medium, cs.onSurfaceVariant)
                now?.takeIf { it.canResume }?.progress?.let { SlimBar(it) }
            }
        }
    }
}

/** How many movies a collection holds, in the poster's corner. */
@Composable
private fun TvCountBadge(n: Int) {
    val cs = MaterialTheme.colorScheme
    androidx.compose.foundation.layout.Box(Modifier.fillMaxWidth().padding(6.dp), contentAlignment = androidx.compose.ui.Alignment.TopEnd) {
        androidx.compose.foundation.layout.Box(
            Modifier.background(cs.primary, RoundedCornerShape(6.dp)).padding(horizontal = 8.dp, vertical = 2.dp),
        ) { Text("$n", style = MaterialTheme.typography.labelMedium, color = cs.onPrimary, maxLines = 1) }
    }
}


/** Upgrades every cam/telesync movie in the row; the result shows as a toast. */
@Composable
private fun UpgradeAllButton(radarr: RadarrClient, items: List<MediaItem>) {
    val progress = dev.arrhub.ui.Upgrades.all
    val say = dev.arrhub.ui.rememberSay()
    androidx.compose.foundation.layout.Box(Modifier.padding(vertical = 5.dp)) {
        TvButton(progress?.let { "Upgrading $it" } ?: "Upgrade all", {
            dev.arrhub.ui.Upgrades.startAll(radarr, items, say)
        }, icon = Glyph.Upgrade)
    }
}

internal fun keyOf(m: MediaItem) = (m.id ?: m.title.hashCode()).toString()

private fun shelves(
    service: ArrService, all: List<MediaItem>, matches: JellyfinMatches?, perRow: Int,
    filter: TvFilter, unwatched: Boolean, low: List<MediaItem>, cols: List<MediaItem>,
    /** Only the grid: a title is then on the page once. */
    picking: Boolean = false,
): List<Shelf> {
    val out = mutableListOf<Shelf>()
    val az = compareBy<MediaItem> { it.title.lowercase().removePrefix("the ") }
    val what = if (service == ArrService.RADARR) "movies" else "shows"
    // Something missing that Jellyfin doesn't know hasn't been watched either.
    fun List<MediaItem>.seen() = if (!unwatched) this else filter { item ->
        matches?.forItem(service, item)?.let { j -> if (j.isSeries) (j.unplayed ?: 0) > 0 else !j.played } ?: item.missing
    }
    val (title, grid) = when (filter) {
        TvFilter.ALL -> if (unwatched) "Unwatched" to all.seen().sortedWith(az) else {
            if (matches != null && !picking) {
                val resume = all.filter { matches.inProgress(matches.forItem(service, it)) }
                    .sortedByDescending { matches.lastWatched(matches.forItem(service, it)) }
                if (resume.isNotEmpty()) out += Shelf("Continue watching", resume.take(30), "resume")
            }
            if (!picking) out += Shelf("Recently added", all.sortedByDescending { it.raw.str("added") ?: "" }.take(30), "recent")
            "All $what" to all.sortedWith(az)
        }
        TvFilter.MISSING -> "Missing" to all.filter { it.missing }.seen().sortedWith(az)
        TvFilter.HAVE -> "On disk" to all.filter { !it.missing }.seen().sortedWith(az)
        TvFilter.LOW -> "Cam and telesync copies" to low.seen().sortedWith(az)
        TvFilter.COLLECTIONS -> "Collections" to cols
    }
    if (grid.isEmpty()) out += Shelf("Nothing here.", emptyList(), "empty")
    else grid.chunked(perRow).forEachIndexed { i, chunk -> out += Shelf("$title · ${grid.size}", chunk, "all$i") }
    return out
}

private fun collectionShelves(name: String, members: List<MediaItem>, missing: List<MediaItem>, perRow: Int): List<Shelf> {
    val out = mutableListOf<Shelf>()
    members.chunked(perRow).forEachIndexed { i, chunk -> out += Shelf("$name · ${members.size}", chunk, "all$i") }
    if (missing.isNotEmpty()) out += Shelf("Not in your library · ${missing.size}", missing, "missing")
    return out
}
