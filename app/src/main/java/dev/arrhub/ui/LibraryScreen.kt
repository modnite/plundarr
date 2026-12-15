package dev.arrhub.ui

import androidx.compose.material.icons.filled.VideoLibrary
import androidx.compose.material.icons.filled.SearchOff
import kotlinx.coroutines.launch
import dev.arrhub.jellyfin.nextUpFor
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.height
import androidx.compose.material.icons.filled.Close
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import dev.arrhub.ui.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import dev.arrhub.ui.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.arrhub.api.facts
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.ui.draw.clip
import dev.arrhub.api.ArrClient
import dev.arrhub.api.MediaItem
import dev.arrhub.api.int
import dev.arrhub.api.str
import dev.arrhub.api.CollectionGroups
import dev.arrhub.api.MovieCollection
import dev.arrhub.api.asItem
import dev.arrhub.api.collectionTmdbId
import dev.arrhub.api.collectionsFor
import dev.arrhub.api.collectionEntries
import dev.arrhub.api.groupId
import dev.arrhub.api.obj
import dev.arrhub.api.lowQuality
import dev.arrhub.api.upgradeAll
import androidx.compose.ui.draw.alpha
import androidx.compose.material.icons.automirrored.filled.ArrowBack

/** LOW: cam, telesync and similar copies (movies only; its chip shows only when there are some). */
private enum class LibFilter(val label: String) { ALL("All"), MISSING("Missing"), HAVE("On disk"), LOW("Cam/TS") }

@Composable
fun LibraryScreen(client: ArrClient, shared: Loader<List<MediaItem>>? = null) {
    val own = if (shared == null) rememberLoader(client) { client.library() } else null
    val loader = shared ?: own!!
    var query by rememberSaveable(client.service) { mutableStateOf("") }
    var filter by rememberSaveable(client.service) { mutableStateOf(LibFilter.ALL) }
    var showCollections by rememberSaveable(client.service) { mutableStateOf(false) }
    var unwatchedOnly by rememberSaveable(client.service) { mutableStateOf(false) }
    // The name filter opens from the layout menu (or stays open while it holds text).
    var filterOpen by rememberSaveable(client.service) { mutableStateOf(false) }
    val radarr = client as? dev.arrhub.api.RadarrClient
    // The collection opened from the library (its TMDb id), when movies are grouped by collection.
    var openCol by rememberSaveable(client.service) { mutableStateOf<Int?>(null) }
    var managing by remember(client) { mutableStateOf<MovieCollection?>(null) }
    var open by remember(client) { mutableStateOf<MediaItem?>(null) }
    // Jellyfin-style library: null unless Jellyfin playback is set up.
    val matches = dev.arrhub.jellyfin.rememberJellyfinMatches()
    val ctx = androidx.compose.ui.platform.LocalContext.current
    fun jfFor(item: MediaItem) = matches?.forItem(client.service, item)
    val playScope = androidx.compose.runtime.rememberCoroutineScope()
    // When the page moves by itself (the "Continue watching" shelf appearing or reordering after you
    // watch something, a title joining the library) the poster under your finger changes just as you tap.
    // That used to start the wrong title, most often the one you'd just watched. Taps on posters are
    // ignored for a moment after such a move.
    val settleUntil = remember { longArrayOf(0L) }
    fun settling() = android.os.SystemClock.uptimeMillis() < settleUntil[0]
    fun play(item: MediaItem) {
        if (settling()) return
        val jf = jfFor(item) ?: return
        val m = matches ?: return
        when {
            jf.isPlayable -> dev.arrhub.jellyfin.playJellyfin(ctx, jf, resume = true)
            // A show you're partway through: straight to the next (or half-watched) episode.
            m.inProgress(jf) -> playScope.launch {
                val next = runCatching { with(m.client) { nextUpFor(m.userId, jf.id) } }.getOrNull()
                if (next != null) dev.arrhub.jellyfin.playJellyfin(ctx, next, resume = true) else open = item
            }
            else -> open = item   // shows: pick an episode in details
        }
    }
    /** In-progress titles, most recently watched shows first. */
    fun continueWatching(list: List<MediaItem>): List<MediaItem> {
        val m = matches ?: return emptyList()
        return list.filter { m.inProgress(jfFor(it)) }.sortedBy { m.progressRank(jfFor(it)) }
    }
    val layoutPrefs = rememberLibraryLayoutPrefs()
    var layout by remember { mutableStateOf(layoutPrefs.load()) }
    // Selection mode (long-press a poster or row) for removing several at once.
    var selecting by remember(client) { mutableStateOf(false) }
    val picked = remember(client) { androidx.compose.runtime.mutableStateListOf<Int>() }
    var deleting by remember(client) { mutableStateOf<List<MediaItem>?>(null) }
    var filesFor by remember(client) { mutableStateOf<MediaItem?>(null) }
    var notice by remember(client) { mutableStateOf<String?>(null) }
    // "Upgrade all" progress, e.g. "2 of 5"; null when not running.
    var upgrading by remember(client) { mutableStateOf<String?>(null) }
    val all = (loader.state as? Load.Ok<List<MediaItem>>)?.value.orEmpty()
    val lowItems = remember(all) { if (radarr != null) all.filter { it.lowQuality != null } else emptyList() }
    // Collection names, posters and the movies not in the library yet, from Radarr's collection list.
    val colInfo by androidx.compose.runtime.produceState(emptyMap<Int, MovieCollection>(), radarr, all) {
        if (radarr != null && all.isNotEmpty()) value = radarr.collectionsFor(all)
    }
    // Diagnostics: how much of the library has a Jellyfin match, and which on-disk titles don't (logcat PlundarrJF).
    androidx.compose.runtime.LaunchedEffect(matches, all.size) {
        if (matches == null || all.isEmpty()) return@LaunchedEffect
        val onDisk = all.filter { it.inLibrary && !it.missing }
        val missing = onDisk.filter { matches.forItem(client.service, it) == null }
        android.util.Log.i(dev.arrhub.jellyfin.LOG_TAG,
            "${client.service} library: ${all.size} items, ${onDisk.size} on disk, " +
                "${all.count { matches.forItem(client.service, it) != null }} matched, ${missing.size} on disk without a match")
        missing.take(60).forEach {
            android.util.Log.i(dev.arrhub.jellyfin.LOG_TAG, "  unmatched: ${it.title} (${it.year}) tmdb=${it.raw.int("tmdbId")} tvdb=${it.raw.int("tvdbId")} imdb=${it.raw.str("imdbId")}; Jellyfin has: ${matches.describeNear(client.service, it.title)}")
        }
    }
    fun toggle(item: MediaItem) { if (item.groupId != null) return; val id = item.id ?: return; if (id in picked) picked.remove(id) else picked.add(id); if (picked.isEmpty()) selecting = false }
    fun startSelect(item: MediaItem) { if (item.groupId != null) return; selecting = true; picked.clear(); item.id?.let { picked.add(it) } }
    androidx.activity.compose.BackHandler(enabled = selecting) { selecting = false; picked.clear() }
    androidx.activity.compose.BackHandler(enabled = openCol != null && !selecting) { openCol = null }
    /** A tap on a poster or row: a collection opens to its movies, a title to its details. */
    fun tap(item: MediaItem) {
        if (settling() && !selecting) return
        val g = item.groupId
        when {
            selecting -> toggle(item)
            g != null -> openCol = g
            else -> open = item
        }
    }

    // Phones held sideways (and split-screen) leave little height: the search row and filter chips then
    // scroll away with the posters instead of taking most of the screen.
    val compact = androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp < 480
    val chipScroll = rememberScrollState()
    val header: @Composable (androidx.compose.ui.unit.Dp) -> Unit = { edge ->
        Column {
            if (selecting) {
                Row(Modifier.padding(horizontal = edge, vertical = 8.dp).height(52.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { selecting = false; picked.clear() }) { Icon(Icons.Filled.Close, "Cancel selection") }
                    Text("${picked.size} selected", style = androidx.compose.material3.MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                    TextButton(onClick = {
                        val ids = all.mapNotNull { it.id }
                        if (picked.size == ids.size) picked.clear() else { picked.clear(); picked.addAll(ids) }
                    }, contentPadding = TextButtonPadding) { ButtonLabel(if (picked.size == all.size) "None" else "All") }
                    dev.arrhub.ui.Button(
                        enabled = picked.isNotEmpty(),
                        onClick = { deleting = all.filter { it.id in picked } },
                        contentPadding = ButtonPadding,
                        colors = androidx.compose.material3.ButtonDefaults.buttonColors(
                            containerColor = androidx.compose.material3.MaterialTheme.colorScheme.error,
                            contentColor = androidx.compose.material3.MaterialTheme.colorScheme.onError,
                        ),
                    ) { ButtonLabel("Remove") }
                }
            } else if (openCol != null) {
                val c = colInfo[openCol]
                val name = c?.title ?: all.firstOrNull { it.collectionTmdbId == openCol }?.raw?.obj("collection")?.str("title") ?: "Collection"
                Row(Modifier.padding(horizontal = edge, vertical = 8.dp).height(52.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { openCol = null }) { Icon(androidx.compose.material.icons.Icons.AutoMirrored.Filled.ArrowBack, "Back") }
                    Text(name, style = androidx.compose.material3.MaterialTheme.typography.titleMedium, maxLines = 1,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                    if (c != null) TextButton(onClick = { managing = c }, contentPadding = TextButtonPadding) { ButtonLabel("Manage") }
                }
            } else if (filterOpen || query.isNotEmpty()) Row(Modifier.padding(start = edge, end = edge, top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                val filterFocus = remember { androidx.compose.ui.focus.FocusRequester() }
                PillSearchField(
                    value = query, onValueChange = { query = it },
                    placeholder = "Filter ${client.service.label().lowercase()}",
                    modifier = Modifier.weight(1f).focusRequester(filterFocus),
                )
                IconButton(onClick = { query = ""; filterOpen = false }) { Icon(Icons.Filled.Close, "Close filter") }
                androidx.compose.runtime.LaunchedEffect(Unit) { if (query.isEmpty()) runCatching { filterFocus.requestFocus() } }
            }
            notice?.let {
                Text(it, style = androidx.compose.material3.MaterialTheme.typography.labelMedium, color = androidx.compose.material3.MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(horizontal = edge, vertical = 2.dp).padding(top = 8.dp))
            }
            // Filter chips, then the layout button (list or grid, item size, filter by name, refresh).
            if (openCol == null && !selecting) Row(Modifier.fillMaxWidth().padding(top = 14.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Row(
                    Modifier.weight(1f).horizontalScroll(chipScroll).padding(start = edge, end = 8.dp),
                    horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp),
                ) {
                    LibFilter.entries.filter { it != LibFilter.LOW }.forEach { f ->
                        PillChip(f.label, !showCollections && filter == f, { filter = f; showCollections = false })
                    }
                    if (matches != null) {
                        PillChip("Unwatched", !showCollections && unwatchedOnly, { unwatchedOnly = !unwatchedOnly; showCollections = false })
                    }
                    if (lowItems.isNotEmpty() || filter == LibFilter.LOW) {
                        PillChip(LibFilter.LOW.label, !showCollections && filter == LibFilter.LOW, { filter = LibFilter.LOW; showCollections = false })
                    }
                    if (radarr != null) {
                        PillChip("Collections", showCollections, { showCollections = !showCollections })
                    }
                }
                LayoutMenuButton(
                    layout, layoutPrefs, { layout = it; layoutPrefs.save(it) },
                    onFilter = { filterOpen = true }, onRefresh = loader.reload,
                    modifier = Modifier.padding(end = edge),
                )
            }
            if (openCol == null && !showCollections && filter == LibFilter.LOW && radarr != null && lowItems.isNotEmpty() && !selecting) {
                Row(Modifier.fillMaxWidth().padding(horizontal = edge + 4.dp).padding(bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "${lowItems.size} cam or telesync ${if (lowItems.size == 1) "copy" else "copies"}. Upgrade grabs a proper release where one exists.",
                        style = androidx.compose.material3.MaterialTheme.typography.bodySmall,
                        color = androidx.compose.material3.MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f),
                    )
                    dev.arrhub.ui.Button(
                        enabled = upgrading == null,
                        onClick = {
                            upgrading = "1 of ${lowItems.size}"
                            playScope.launch {
                                notice = radarr.upgradeAll(lowItems) { n, total -> upgrading = "$n of $total" }
                                upgrading = null
                            }
                        },
                        contentPadding = ButtonPadding,
                    ) { ButtonLabel(upgrading?.let { "Upgrading $it" } ?: "Upgrade all") }
                }
            }
        }
    }
    fun visible(list: List<MediaItem>) = list.filter { item ->
        (query.isBlank() || item.title.contains(query, ignoreCase = true)) &&
            (!unwatchedOnly || matches == null || jfFor(item)?.let { j -> if (j.isSeries) (j.unplayed ?: 0) > 0 else !j.played } == true) &&
            when (filter) {
                LibFilter.ALL -> true
                LibFilter.MISSING -> item.missing
                LibFilter.HAVE -> !item.missing
                LibFilter.LOW -> item.lowQuality != null
            }
    }
    val inline = compact && all.isNotEmpty()
    val gridState = androidx.compose.foundation.lazy.grid.rememberLazyGridState()
    val listState = androidx.compose.foundation.lazy.rememberLazyListState()
    // A collection scrolls on its own, so the library keeps its place underneath.
    val colGrid = remember(openCol) { androidx.compose.foundation.lazy.grid.LazyGridState() }
    val colList = remember(openCol) { androidx.compose.foundation.lazy.LazyListState() }
    // The Collections view keeps its own place too.
    val colsGrid = androidx.compose.foundation.lazy.grid.rememberLazyGridState()
    val colsList = androidx.compose.foundation.lazy.rememberLazyListState()
    val inCollections = radarr != null && showCollections

    Column {
        if (!inline) header(20.dp)

        LoadContent(loader) { all ->
            // Filtered once per change of library, filter or Jellyfin state, not on every recomposition
            // (selection taps, notices): a whole-library pass is noticeable on slower phones.
            val shown = remember(all, query, filter, unwatchedOnly, matches) { visible(all) }
            val resume = remember(shown, query, matches, openCol, inCollections) {
                if (query.isBlank() && openCol == null && !inCollections) continueWatching(shown) else emptyList()
            }
            // The Collections view: one entry per collection with a movie in the library, filtered by name.
            val groups = remember(all, shown, inCollections, colInfo, query) {
                if (inCollections) collectionEntries(all, colInfo).let { g -> CollectionGroups(g.entries.filter { query.isBlank() || it.title.contains(query, true) }, g.members) }
                else CollectionGroups.none(shown)
            }
            val colMembers = remember(all, openCol) {
                openCol?.let { id -> all.filter { it.collectionTmdbId == id }.sortedWith(compareBy({ it.year ?: 9999 }, { it.title.lowercase() })) }
            }
            val colMissing = remember(colInfo, openCol) { openCol?.let { id -> colInfo[id]?.missing?.map { it.asItem() } }.orEmpty() }
            if (colMembers != null && colMembers.isEmpty()) androidx.compose.runtime.LaunchedEffect(Unit) { openCol = null }
            val entries = colMembers ?: groups.entries
            fun countOf(item: MediaItem) = item.groupId?.let { groups.members[it]?.size }
            // "Continue watching" arrives a moment after the library (once Jellyfin answers). The list keeps
            // its place by item, so the shelf would appear above the top, out of sight: if you were at the top,
            // stay at the very top so it shows.
            // Taps wait a moment after the shelf or the list changes under them (see settleUntil).
            val resumeOrder = remember(resume) { resume.map { it.id ?: it.title.hashCode() } }
            val entryOrder = remember(entries) { entries.map { it.id ?: it.title.hashCode() } }
            androidx.compose.runtime.LaunchedEffect(resumeOrder, entryOrder) {
                settleUntil[0] = android.os.SystemClock.uptimeMillis() + 700
            }
            val hasResume = resume.isNotEmpty()
            androidx.compose.runtime.LaunchedEffect(hasResume, layout.view) {
                if (!hasResume) return@LaunchedEffect
                val top = if (inline) 2 else 1
                if (layout.view == LibraryView.GRID) { if (gridState.firstVisibleItemIndex <= top) gridState.scrollToItem(0) }
                else if (listState.firstVisibleItemIndex <= top) listState.scrollToItem(0)
            }
            if (entries.isEmpty() && !inline) {
                EmptyBox(
                    when {
                        all.isEmpty() -> "Nothing in the library yet. Use Add to find something."
                        inCollections && groups.members.isEmpty() -> "No collections yet. Radarr lists a collection once a movie from it is in your library (Radarr v4.3 or newer)."
                        else -> "No matches."
                    },
                    if (all.isEmpty()) androidx.compose.material.icons.Icons.Filled.VideoLibrary else androidx.compose.material.icons.Icons.Filled.SearchOff,
                )
            } else if (layout.view == LibraryView.GRID) {
                LazyVerticalGrid(
                    state = if (openCol != null) colGrid else if (inCollections) colsGrid else gridState,
                    columns = GridCells.Adaptive(layout.size.gridMin),
                    modifier = Modifier.fillMaxWidth(),
                    // Posters with their title and status underneath, 20 dp from the edges (2 columns at Large on phones).
                    contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 10.dp, bottom = 20.dp),
                    horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(layout.size.gridGap),
                    verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(14.dp),
                ) {
                    if (inline) {
                        item(span = { androidx.compose.foundation.lazy.grid.GridItemSpan(maxLineSpan) }) { header(0.dp) }
                        if (entries.isEmpty()) item(span = { androidx.compose.foundation.lazy.grid.GridItemSpan(maxLineSpan) }) { NoMatches() }
                    }
                    if (resume.isNotEmpty()) {
                        item(span = { androidx.compose.foundation.lazy.grid.GridItemSpan(maxLineSpan) }, contentType = "resume") {
                            ContinueWatching(resume, ::jfFor, onPlay = ::play, onOpen = { if (!settling()) open = it }, inGrid = true)
                        }
                    }
                    // contentType: a tile leaving the screen is reused for the next one instead of built from scratch.
                    gridItems(entries, key = { it.id ?: it.title.hashCode() }, contentType = { "tile" }) { item ->
                        val jf = jfFor(item)
                        MediaTile(
                            item, layout.size, onClick = { tap(item) }, jf = jf,
                            onPlay = if (selecting) null else jf?.let { { play(item) } },
                            onLongClick = { if (selecting) toggle(item) else startSelect(item) },
                            selected = if (selecting && item.groupId == null) item.id in picked else null,
                            count = countOf(item),
                        )
                    }
                    if (colMissing.isNotEmpty()) {
                        item(span = { androidx.compose.foundation.lazy.grid.GridItemSpan(maxLineSpan) }) { SectionTitle("Not in your library (${colMissing.size})", 0.dp) }
                        gridItems(colMissing, key = { "missing" + it.raw.int("tmdbId") }, contentType = { "tile" }) { m ->
                            Box(Modifier.alpha(0.6f)) { MediaTile(m, layout.size, onClick = { managing = colInfo[openCol] }) }
                        }
                    }
                }
            } else {
                LazyColumn(Modifier.fillMaxWidth(), state = if (openCol != null) colList else if (inCollections) colsList else listState) {
                    if (inline) {
                        item { header(20.dp) }
                        if (entries.isEmpty()) item { NoMatches() }
                    }
                    if (resume.isNotEmpty()) {
                        item(contentType = "resume") { ContinueWatching(resume, ::jfFor, onPlay = ::play, onOpen = { if (!settling()) open = it }) }
                    }
                    items(entries, key = { it.id ?: it.title.hashCode() }, contentType = { "row" }) { item ->
                        val jf = jfFor(item)
                        MediaRow(
                            item, onClick = { tap(item) }, size = layout.size, jf = jf,
                            onLongClick = { if (selecting) toggle(item) else startSelect(item) },
                            selected = if (selecting && item.groupId == null) item.id in picked else null,
                        ) {
                            if (jf != null && !selecting) {
                                IconButton(onClick = { play(item) }) {
                                    Icon(androidx.compose.material.icons.Icons.Filled.PlayArrow, "Play")
                                }
                            }
                        }
                        HorizontalDivider(Modifier.padding(horizontal = 20.dp))
                    }
                    if (colMissing.isNotEmpty()) {
                        item { SectionTitle("Not in your library (${colMissing.size})", 20.dp) }
                        items(colMissing, key = { "missing" + it.raw.int("tmdbId") }, contentType = { "row" }) { m ->
                            Box(Modifier.alpha(0.6f)) { MediaRow(m, onClick = { managing = colInfo[openCol] }, size = layout.size) }
                            HorizontalDivider(Modifier.padding(horizontal = 20.dp))
                        }
                    }
                }
            }
        }
    }
    managing?.let { c ->
        if (radarr != null) CollectionDialog(
            radarr, c,
            onDismiss = { managing = null },
            onChanged = { msg -> managing = null; notice = msg; loader.reload() },
        )
    }

    open?.let { item ->
        MediaDetailsDialog(
            client = client, item = item, onDismiss = { open = null },
            onFiles = { filesFor = item },
            onDelete = { deleting = listOf(item) },
        )
    }
    filesFor?.let { item -> MediaFilesDialog(client, item, onDismiss = { filesFor = null; loader.reload() }) }
    deleting?.let { list ->
        DeleteMediaDialog(
            client, list, onDismiss = { deleting = null },
            onDeleted = { ok, failed ->
                deleting = null; open = null; selecting = false; picked.clear()
                notice = "Removed $ok" + (if (failed > 0) ", $failed couldn't be removed" else "") + "."
                loader.reload()
            },
        )
    }
}

@Composable
private fun NoMatches() = Text(
    "No matches.", style = androidx.compose.material3.MaterialTheme.typography.bodyMedium,
    color = androidx.compose.material3.MaterialTheme.colorScheme.onSurfaceVariant,
    modifier = Modifier.fillMaxWidth().padding(24.dp), textAlign = androidx.compose.ui.text.style.TextAlign.Center,
)

/**
 * "Continue watching": one flat card per title in progress (picture, title, progress line and a round accent
 * play button). One card fills the width; several scroll sideways. Tap the card for details, the button to resume.
 */
@Composable
private fun ContinueWatching(
    list: List<MediaItem>,
    jfFor: (MediaItem) -> dev.arrhub.jellyfin.JfItem?,
    onPlay: (MediaItem) -> Unit,
    onOpen: (MediaItem) -> Unit,
    /** In the poster grid the shelf already sits inside the grid's own 20 dp padding. */
    inGrid: Boolean = false,
) {
    val edge = if (inGrid) 0.dp else 20.dp
    if (list.size == 1) {
        ResumeCard(list[0], jfFor(list[0]), { onPlay(list[0]) }, { onOpen(list[0]) },
            Modifier.padding(horizontal = edge).padding(top = 4.dp, bottom = if (inGrid) 4.dp else 10.dp).fillMaxWidth())
        return
    }
    androidx.compose.foundation.lazy.LazyRow(
        Modifier.padding(top = 4.dp, bottom = if (inGrid) 4.dp else 10.dp),
        contentPadding = PaddingValues(horizontal = edge),
        horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(10.dp),
    ) {
        items(list, key = { "cw" + (it.id ?: it.title.hashCode()) }) { item ->
            ResumeCard(item, jfFor(item), { onPlay(item) }, { onOpen(item) }, Modifier.width(300.dp))
        }
    }
}

@Composable
private fun ResumeCard(item: MediaItem, jf: dev.arrhub.jellyfin.JfItem?, onPlay: () -> Unit, onOpen: () -> Unit, modifier: Modifier) {
    val cs = androidx.compose.material3.MaterialTheme.colorScheme
    val accent = LocalAccent.current
    val shape = androidx.compose.foundation.shape.RoundedCornerShape(14.dp)
    val picture = remember(item) { item.facts().fanartUrl ?: item.posterUrl }
    Row(
        modifier.height(64.dp).clip(shape).background(cs.surfaceContainer).clickable(onClick = onOpen),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(96.dp).height(64.dp).background(cs.surfaceContainerHigh)) {
            if (picture != null) coil3.compose.AsyncImage(picture, null, contentScale = androidx.compose.ui.layout.ContentScale.Crop, modifier = Modifier.matchParentSize())
        }
        Column(Modifier.weight(1f).padding(horizontal = 12.dp), verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(4.dp)) {
            Text("Continue watching", style = androidx.compose.material3.MaterialTheme.typography.labelMedium.copy(fontSize = 12.sp), color = cs.onSurfaceVariant, maxLines = 1)
            Text(item.title, style = androidx.compose.material3.MaterialTheme.typography.titleSmall.copy(fontSize = 15.sp), maxLines = 1,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            val p = jf?.progress
            if (p != null) Box(Modifier.fillMaxWidth().height(4.dp).background(cs.outlineVariant, androidx.compose.foundation.shape.RoundedCornerShape(2.dp))) {
                Box(Modifier.fillMaxWidth(p).height(4.dp).background(accent, androidx.compose.foundation.shape.RoundedCornerShape(2.dp)))
            }
        }
        Box(
            Modifier.padding(end = 12.dp).size(36.dp).background(accent, androidx.compose.foundation.shape.CircleShape)
                .clickable(role = androidx.compose.ui.semantics.Role.Button, onClickLabel = "Play", onClick = onPlay),
            contentAlignment = Alignment.Center,
        ) { Icon(Icons.Filled.PlayArrow, "Play", Modifier.size(20.dp), tint = androidx.compose.ui.graphics.Color(0xFF0B0B10)) }
    }
}


@Composable
private fun SectionTitle(text: String, edge: androidx.compose.ui.unit.Dp) = Text(
    text, style = androidx.compose.material3.MaterialTheme.typography.titleMedium, maxLines = 1,
    modifier = Modifier.padding(start = edge, end = edge, top = 16.dp, bottom = 6.dp),
)
