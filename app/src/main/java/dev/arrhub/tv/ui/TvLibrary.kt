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
    class Inner { val list = LazyListState(); var focusedKey: String? = null }
}

/** The list scrolls itself to whole rows (see TvLibrary), so it skips the default nudge scrolling. */
@OptIn(ExperimentalFoundationApi::class)
internal object NoAutoScroll : BringIntoViewSpec {
    override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float = 0f
}

private data class Shelf(val title: String, val items: List<MediaItem>, val key: String)

/**
 * TV library for one server: the focused title's backdrop and summary on top, and rows of posters
 * underneath ("Continue watching", "Recently added", "Not downloaded yet", then everything A to Z).
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun TvLibrary(
    service: ArrService,
    loader: Loader<List<MediaItem>>,
    matches: JellyfinMatches?,
    place: LibraryPlace,
    takeFocus: Boolean = true,
    /** Movies: adds a Collections row, each poster opening to that collection's movies. */
    radarr: RadarrClient? = null,
    /** False while the page is kept in the background (another section is showing). */
    active: Boolean = true,
    onOpen: (MediaItem) -> Unit,
) {
    // Switching between the library and a collection removes the poster that has focus. Without a place to
    // hold it, focus fell to the side menu for a moment and the menu opened. This invisible spot takes it
    // until the new page puts it on a poster; it can only be focused during that switch.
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
                    place.inside.list, { place.inside.focusedKey }, { place.inside.focusedKey = it }, takeFocus, members, matches, missing,
                    makeShelves = { perRow -> collectionShelves(name, members, missing, perRow) },
                    onFocusTaken = { holding = false },
                    onOpen = { m -> if (m.inLibrary) onOpen(m) else scope.launch { onOpen(radarr.lookupMovie(m)) } },
                )
            }
        } else androidx.compose.runtime.key("library") {
            val grouped = radarr != null
            ShelfPage(
                place.list, { place.focusedKey }, { place.focusedKey = it }, takeFocus, all, matches, colInfo,
                makeShelves = { perRow -> shelves(service, all, matches, perRow, if (grouped) colInfo else null) },
                onFocusTaken = { holding = false },
                onOpen = { m ->
                    val g = m.groupId
                    if (g != null) { hold(); place.inside = LibraryPlace.Inner(); place.collection = g } else onOpen(m)
                },
                lead = { shelf -> if (radarr != null) UpgradeAllButton(radarr, shelf.items) },
            )
        }
    }
}

/** The page itself, for the library and for a collection: the focused title's backdrop and summary on top, the shelves underneath. */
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
    /** Something to put before a row's posters (the "Upgrade all" button of the cam row), or nothing. */
    lead: @Composable (Shelf) -> Unit = {},
) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val perRow = ((maxWidth - TvDims.edge * 2 + TvDims.rowGap) / (TvDims.posterW + TvDims.rowGap)).toInt().coerceAtLeast(3)
            val shelves = remember(all, matches, perRow, shelfKey) { makeShelves(perRow) }
            val byKey = remember(shelves) { shelves.flatMap { it.items }.associateBy { keyOf(it) } }
            // Performance: these states are only written from focus callbacks and read inside the small
            // hero/backdrop composables, so moving between posters doesn't recompose the rows.
            val hero = remember(all) { mutableStateOf(getFocused()?.let { byKey[it.substringAfter(":")] } ?: shelves.first().items.first()) }
            // Backdrop follows focus, but only once you stop on a poster for a moment (saves loads on slow TVs).
            val heroShown = remember(all) { mutableStateOf(hero.value) }
            LaunchedEffect(all) { snapshotFlow { hero.value }.collectLatest { delay(350); heroShown.value = it } }
            val place = remember(list) { CardPlace(getFocused, setFocused) }
            HeroBackdrop(heroShown)
            val heroH = maxHeight * 0.42f
            Column(Modifier.fillMaxSize()) {
                Hero(heroShown, Modifier.height(heroH))
                val restore = remember { FocusRequester() }
                val first = shelves.first().key
                // TV-style scrolling: the row you move onto settles exactly at the top of the list, title
                // included, so no row is ever half cut (titles used to get clipped). The list itself
                // ignores the default "scroll just enough" requests; rows still scroll sideways normally.
                val rowSpec = LocalBringIntoViewSpec.current
                val scope = rememberCoroutineScope()
                CompositionLocalProvider(LocalBringIntoViewSpec provides NoAutoScroll) {
                LazyColumn(
                    state = list,
                    // Room above the row at the top for the focused poster's ring (it grows 8% and the ring sits 7dp
                    // outside it), so the ring isn't cut off where the list starts.
                    contentPadding = PaddingValues(top = 12.dp, bottom = 300.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    itemsIndexed(shelves, key = { _, sh -> sh.key }) { index, shelf ->
                        val grid = shelf.key.startsWith("all")
                        Column(Modifier.onFocusChanged { if (it.hasFocus) scope.launch { list.animateScrollToItem(index) } }) {
                            if (!grid || shelf.key == "all0") RowTitle(shelf.title, Modifier.padding(top = 6.dp))
                            if (grid) {
                                // A–Z grid, as plain rows so it scrolls cheaply.
                                Row(Modifier.padding(start = TvDims.edge, end = TvDims.edge, top = 10.dp, bottom = 6.dp), horizontalArrangement = TvRowArrangement) {
                                    shelf.items.forEach { m -> Card(m, shelf, first, place, restore, onOpen) { hero.value = m } }
                                }
                            } else {
                                CompositionLocalProvider(LocalBringIntoViewSpec provides rowSpec) {
                                    LazyRow(
                                        // A LazyRow clips to its own bounds: 14dp on top keeps the focus ring whole.
                                        contentPadding = PaddingValues(start = TvDims.edge, end = TvDims.edge, top = 14.dp, bottom = 6.dp),
                                        horizontalArrangement = TvRowArrangement,
                                    ) {
                                        if (shelf.key == LOW_SHELF) item(key = "lead") { lead(shelf) }
                                        items(shelf.items, key = { keyOf(it) }) { m -> Card(m, shelf, first, place, restore, onOpen) { hero.value = m } }
                                    }
                                }
                            }
                        }
                    }
                }
                }
                // Put the remote back on the poster you opened (or the first one when the app starts).
                // Not when you just moved onto this page in the side menu: focus stays in the menu until you press Right.
                // Keyed on takeFocus: the page can stay composed in the background, so Right from the menu re-asks.
                LaunchedEffect(takeFocus) {
                    if (takeFocus) { delay(80); if (runCatching { restore.requestFocus() }.isSuccess) onFocusTaken() }
                }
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
    m: MediaItem, shelf: Shelf, firstShelf: String, place: CardPlace, restore: FocusRequester,
    onOpen: (MediaItem) -> Unit, onFocused: () -> Unit,
) {
    val key = shelf.key + ":" + keyOf(m)
    val target = place.focusedKey == key || (place.focusedKey == null && shelf.items.firstOrNull() === m && shelf.key == firstShelf)
    PosterCard(
        m,
        onClick = { place.focusedKey = key; onOpen(m) },
        modifier = if (target) Modifier.focusRequester(restore) else Modifier,
        onFocused = { place.focusedKey = key; onFocused() },
        badge = { val n = m.groupSize; if (n != null) TvCountBadge(n) else StatusDot(m) },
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

private const val LOW_SHELF = "lowq"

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

private fun shelves(service: ArrService, all: List<MediaItem>, matches: JellyfinMatches?, perRow: Int, collections: Map<Int, MovieCollection>?): List<Shelf> {
    val out = mutableListOf<Shelf>()
    if (matches != null) {
        val resume = all.filter { matches.inProgress(matches.forItem(service, it)) }
            .sortedBy { matches.progressRank(matches.forItem(service, it)) }
        if (resume.isNotEmpty()) out += Shelf("Continue watching", resume.take(30), "resume")
    }
    val recent = all.sortedByDescending { it.raw.str("added") ?: "" }.take(30)
    out += Shelf("Recently added", recent, "recent")
    val missing = all.filter { it.missing && it.monitored }
    if (missing.isNotEmpty()) out += Shelf("Not downloaded yet", missing.take(60), "missing")
    // Cam and telesync copies, with an "Upgrade all" button in front.
    val low = all.filter { it.lowQuality != null }
    if (low.isNotEmpty()) out += Shelf("Cam and telesync copies (${low.size})", low, LOW_SHELF)
    // Collections as a category of their own: one poster each, opening to its movies.
    if (collections != null) {
        val cols = collectionEntries(all, collections).entries
        if (cols.isNotEmpty()) out += Shelf("Collections (${cols.size})", cols, "collections")
    }
    all.sortedBy { it.title.lowercase().removePrefix("the ") }.chunked(perRow).forEachIndexed { i, chunk ->
        out += Shelf("All ${if (service == ArrService.RADARR) "movies" else "shows"} (${all.size})", chunk, "all$i")
    }
    return out
}

private fun collectionShelves(name: String, members: List<MediaItem>, missing: List<MediaItem>, perRow: Int): List<Shelf> {
    val out = mutableListOf<Shelf>()
    members.chunked(perRow).forEachIndexed { i, chunk -> out += Shelf("$name (${members.size})", chunk, "all$i") }
    if (missing.isNotEmpty()) out += Shelf("Not in your library (${missing.size})", missing, "missing")
    return out
}

@Composable
private fun HeroBackdrop(shown: State<MediaItem>) {
    val item = shown.value
    val url = remember(item) { item.facts().fanartUrl }
    Backdrop(url)
}

/** Title, facts and summary of the poster in focus. */
@Composable
private fun Hero(shown: State<MediaItem>, modifier: Modifier = Modifier) {
    val item = shown.value
    val f = remember(item) { item.facts() }
    Column(modifier.fillMaxWidth().padding(start = TvDims.edge, top = 28.dp, end = TvDims.edge), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(item.title, style = MaterialTheme.typography.displaySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        val meta = listOfNotNull(
            item.year?.toString(),
            f.runtimeMinutes?.let { if (it >= 60) "${it / 60}h ${it % 60}m" else "${it}m" },
            f.certification, f.extra,
            f.rating?.let { "★ %.1f".format(it) },
            item.status.takeIf { it.isNotBlank() },
        )
        Text(meta.joinToString(" · "), style = MaterialTheme.typography.titleSmall, color = metaColor(MaterialTheme.colorScheme.primary), maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(
            item.overview?.ifBlank { null } ?: "No summary available.",
            style = MaterialTheme.typography.bodyMedium, color = softText(),
            maxLines = 3, overflow = TextOverflow.Ellipsis, modifier = Modifier.width(520.dp),
        )
        Spacer(Modifier.height(4.dp))
    }
}
