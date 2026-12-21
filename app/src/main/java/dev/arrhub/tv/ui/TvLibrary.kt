package dev.arrhub.tv.ui

import androidx.compose.material.icons.filled.VideoLibrary
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.size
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
import dev.arrhub.api.upgradeAll
import androidx.compose.material.icons.filled.Upgrade
import dev.arrhub.auth.ArrService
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
    var collections: Map<Int, MovieCollection> = emptyMap()
    /** The filter chip chosen above the grid. */
    var filter by mutableStateOf(TvFilter.ALL)
    class Inner { val list = LazyListState(); var focusedKey: String? = null }
}

/** The chips above the TV library's grid; the same names as the phone's. */
enum class TvFilter(val label: String) { ALL("All"), MISSING("Missing"), HAVE("On disk"), UNWATCHED("Unwatched"), LOW("Cam/TS"), COLLECTIONS("Collections") }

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
private val GridGapY = 16.dp

/**
 * TV library for one server: filter chips, then "Continue watching" and "Recently added" rows when they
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
    /** Movies: adds a Collections chip, each poster opening to that collection's movies. */
    radarr: RadarrClient? = null,
    /** False while the page is kept in the background (another section is showing). */
    active: Boolean = true,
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
        val colInfo by androidx.compose.runtime.produceState(place.collections, radarr, all) {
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
            androidx.compose.runtime.key(col) {
                ShelfPage(
                    place.inside.list, { place.inside.focusedKey }, { place.inside.focusedKey = it }, takeFocus, all, matches, missing,
                    makeShelves = { perRow -> collectionShelves(name, members, missing, perRow) },
                    onFocusTaken = { holding = false },
                    onOpen = { m -> if (m.inLibrary) onOpen(m) else scope.launch { onOpen(radarr.lookupMovie(m)) } },
                )
            }
        } else androidx.compose.runtime.key("library") {
            val grouped = radarr != null
            val low = remember(all) { if (radarr != null) all.filter { it.lowQuality != null } else emptyList() }
            val cols = remember(all, colInfo) { if (grouped) collectionEntries(all, colInfo).entries else emptyList() }
            val filters = TvFilter.entries.filter {
                when (it) {
                    TvFilter.UNWATCHED -> matches != null
                    TvFilter.LOW -> low.isNotEmpty() || place.filter == TvFilter.LOW
                    TvFilter.COLLECTIONS -> grouped
                    else -> true
                }
            }
            val filter = place.filter.takeIf { it in filters } ?: TvFilter.ALL
            ShelfPage(
                place.list, { place.focusedKey }, { place.focusedKey = it }, takeFocus, all, matches, Triple(colInfo, filter, cols.size),
                makeShelves = { perRow -> shelves(service, all, matches, perRow, filter, low, cols) },
                onFocusTaken = { holding = false },
                onOpen = { m ->
                    val g = m.groupId
                    if (g != null) { hold(); place.inside = LibraryPlace.Inner(); place.collection = g } else onOpen(m)
                },
                lead = { if (radarr != null && filter == TvFilter.LOW && low.isNotEmpty()) UpgradeAllButton(radarr, low) },
                header = {
                    Row(
                        Modifier.padding(start = TvDims.edge, end = TvDims.edge, top = 8.dp, bottom = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        filters.forEach { f -> TvChip(f.label, f == filter, { place.filter = f }) }
                    }
                },
            )
        }
    }
}

/** The page itself, for the library and for a collection: chips (if any), then the rows and the grid. */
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
    makeShelves: (perRow: Int) -> List<Shelf>,
    onFocusTaken: () -> Unit,
    onOpen: (MediaItem) -> Unit,
    /** Something to put beside the grid's heading (the "Upgrade all" button of Cam/TS), or nothing. */
    lead: @Composable () -> Unit = {},
    /** The filter chips, above everything else; scrolls away with the page. */
    header: (@Composable () -> Unit)? = null,
) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val perRow = GRID_COLUMNS
            val tileW = (maxWidth - TvDims.edge * 2 - GridGapX * (perRow - 1)) / perRow
            val tileH = tileW * 1.5f
            val shelves = remember(all, matches, perRow, shelfKey) { makeShelves(perRow) }
            val keys = remember(shelves) { shelves.flatMap { sh -> sh.items.map { sh.key + ":" + keyOf(it) } }.toHashSet() }
            // A poster that's gone (another filter, or it left the library) hands the return spot to the first one.
            val fallback = getFocused().let { it == null || it !in keys }
            val place = remember(list) { CardPlace(getFocused, setFocused) }
            val restore = remember { FocusRequester() }
            val first = shelves.firstOrNull { it.items.isNotEmpty() }?.key
            // TV-style scrolling: the row you move onto settles exactly at the top of the list, title
            // included, so no row is ever half cut. The list itself ignores the default "scroll just enough"
            // requests; rows still scroll sideways normally.
            val rowSpec = LocalBringIntoViewSpec.current
            val scope = rememberCoroutineScope()
            val offset = if (header != null) 1 else 0
            CompositionLocalProvider(LocalBringIntoViewSpec provides NoAutoScroll) {
            LazyColumn(
                state = list,
                // Room above the top row for the focused poster's ring (it grows 8% and the ring sits 7dp
                // outside it), so the ring isn't cut off where the list starts.
                contentPadding = PaddingValues(top = 8.dp, bottom = 300.dp),
                verticalArrangement = Arrangement.spacedBy(GridGapY),
                modifier = Modifier.fillMaxSize(),
            ) {
                if (header != null) item(key = "chips") {
                    androidx.compose.foundation.layout.Box(Modifier.onFocusChanged { if (it.hasFocus) scope.launch { list.animateScrollToItem(0) } }) { header() }
                }
                itemsIndexed(shelves, key = { _, sh -> sh.key }) { index, shelf ->
                    val grid = shelf.key.startsWith("all")
                    Column(Modifier.onFocusChanged { if (it.hasFocus) scope.launch { list.animateScrollToItem(if (index == 0) 0 else index + offset) } }) {
                        if (shelf.items.isEmpty()) {
                            RowTitle(shelf.title, Modifier.padding(top = 10.dp))
                        } else if (grid) {
                            if (shelf.key == "all0") Row(Modifier.padding(end = TvDims.edge), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                                RowTitle(shelf.title, Modifier.padding(top = 6.dp).weight(1f, fill = false))
                                Spacer(Modifier.width(16.dp)); lead()
                            }
                            // The grid, as plain rows so it scrolls cheaply.
                            Row(Modifier.padding(start = TvDims.edge, end = TvDims.edge, top = 10.dp), horizontalArrangement = Arrangement.spacedBy(GridGapX)) {
                                shelf.items.forEach { m -> Card(m, shelf, first, fallback, place, restore, tileW, tileH, onOpen) }
                            }
                        } else {
                            RowTitle(shelf.title, Modifier.padding(top = 6.dp))
                            CompositionLocalProvider(LocalBringIntoViewSpec provides rowSpec) {
                                LazyRow(
                                    // A LazyRow clips to its own bounds: 14dp on top keeps the focus ring whole.
                                    contentPadding = PaddingValues(start = TvDims.edge, end = TvDims.edge, top = 14.dp, bottom = 6.dp),
                                    horizontalArrangement = Arrangement.spacedBy(GridGapX),
                                ) {
                                    items(shelf.items, key = { keyOf(it) }) { m -> Card(m, shelf, first, fallback, place, restore, tileW, tileH, onOpen) }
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
    width: androidx.compose.ui.unit.Dp, height: androidx.compose.ui.unit.Dp, onOpen: (MediaItem) -> Unit,
) {
    val key = shelf.key + ":" + keyOf(m)
    val target = place.focusedKey == key || (fallback && shelf.items.firstOrNull() === m && shelf.key == firstShelf)
    val n = m.groupSize
    PosterCard(
        m,
        onClick = { place.focusedKey = key; onOpen(m) },
        modifier = if (target) Modifier.focusRequester(restore) else Modifier,
        onFocused = { place.focusedKey = key },
        badge = if (n != null) ({ TvCountBadge(n) }) else null,
        width = width, height = height,
        status = if (n != null) null else posterStatus(m),
    )
}

/** How many movies a collection holds, in the poster's corner. */
@Composable
private fun TvCountBadge(n: Int) {
    val cs = MaterialTheme.colorScheme
    androidx.compose.foundation.layout.Box(Modifier.fillMaxWidth().padding(6.dp), contentAlignment = androidx.compose.ui.Alignment.TopEnd) {
        androidx.compose.foundation.layout.Box(
            Modifier.background(cs.primary, androidx.compose.foundation.shape.CircleShape).padding(horizontal = 8.dp, vertical = 2.dp),
        ) { Text("$n", style = MaterialTheme.typography.labelMedium, color = cs.onPrimary, maxLines = 1) }
    }
}


/** Upgrades every cam/telesync movie in the row; the result shows as a toast. */
@Composable
private fun UpgradeAllButton(radarr: RadarrClient, items: List<MediaItem>) {
    var progress by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val ctx = androidx.compose.ui.platform.LocalContext.current
    // Sits level with the posters' middle, like a row action.
    androidx.compose.foundation.layout.Box(Modifier.height(TvDims.posterH), contentAlignment = androidx.compose.ui.Alignment.Center) {
        TvButton(progress?.let { "Upgrading $it" } ?: "Upgrade all", {
            if (progress == null) {
                progress = "1 of ${items.size}"
                scope.launch {
                    val msg = radarr.upgradeAll(items) { n, total -> progress = "$n of $total" }
                    progress = null
                    android.widget.Toast.makeText(ctx, msg, android.widget.Toast.LENGTH_LONG).show()
                }
            }
        }, icon = androidx.compose.material.icons.Icons.Filled.Upgrade)
    }
}

internal fun keyOf(m: MediaItem) = (m.id ?: m.title.hashCode()).toString()

private fun shelves(
    service: ArrService, all: List<MediaItem>, matches: JellyfinMatches?, perRow: Int,
    filter: TvFilter, low: List<MediaItem>, cols: List<MediaItem>,
): List<Shelf> {
    val out = mutableListOf<Shelf>()
    val az = compareBy<MediaItem> { it.title.lowercase().removePrefix("the ") }
    val what = if (service == ArrService.RADARR) "movies" else "shows"
    val (title, grid) = when (filter) {
        TvFilter.ALL -> {
            if (matches != null) {
                val resume = all.filter { matches.inProgress(matches.forItem(service, it)) }
                    .sortedByDescending { matches.lastWatched(matches.forItem(service, it)) }
                if (resume.isNotEmpty()) out += Shelf("Continue watching", resume.take(30), "resume")
            }
            out += Shelf("Recently added", all.sortedByDescending { it.raw.str("added") ?: "" }.take(30), "recent")
            "All $what" to all.sortedWith(az)
        }
        TvFilter.MISSING -> "Missing" to all.filter { it.missing }.sortedWith(az)
        TvFilter.HAVE -> "On disk" to all.filter { !it.missing }.sortedWith(az)
        TvFilter.UNWATCHED -> "Unwatched" to all.filter { item ->
            matches?.forItem(service, item)?.let { j -> if (j.isSeries) (j.unplayed ?: 0) > 0 else !j.played } == true
        }.sortedWith(az)
        TvFilter.LOW -> "Cam and telesync copies" to low.sortedWith(az)
        TvFilter.COLLECTIONS -> "Collections" to cols
    }
    if (grid.isEmpty()) out += Shelf("Nothing here.", emptyList(), "empty")
    else grid.chunked(perRow).forEachIndexed { i, chunk -> out += Shelf("$title (${grid.size})", chunk, "all$i") }
    return out
}

private fun collectionShelves(name: String, members: List<MediaItem>, missing: List<MediaItem>, perRow: Int): List<Shelf> {
    val out = mutableListOf<Shelf>()
    members.chunked(perRow).forEachIndexed { i, chunk -> out += Shelf("$name (${members.size})", chunk, "all$i") }
    if (missing.isNotEmpty()) out += Shelf("Not in your library (${missing.size})", missing, "missing")
    return out
}
