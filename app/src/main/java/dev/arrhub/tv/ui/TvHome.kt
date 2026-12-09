package dev.arrhub.tv.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.arrhub.api.ArrClient
import dev.arrhub.api.MediaItem
import dev.arrhub.api.facts
import dev.arrhub.api.obj
import dev.arrhub.api.str
import dev.arrhub.auth.ArrService
import dev.arrhub.jellyfin.JellyfinMatches
import dev.arrhub.jellyfin.nextUpFor
import dev.arrhub.jellyfin.playJellyfin
import dev.arrhub.ui.Load
import dev.arrhub.ui.Loader
import dev.arrhub.ui.StatusColors
import dev.arrhub.ui.ThinProgress
import dev.arrhub.ui.runtimeText
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/** A title together with the server it belongs to (Home mixes movies and shows). */
data class Titled(val service: ArrService, val item: MediaItem)

private data class HomeShelf(val title: String, val items: List<Titled>, val key: String)

/**
 * TV Home: a full-bleed backdrop on the right with the focused title's name, facts and Resume/Details
 * on the left, and poster rows along the bottom (Continue watching, Recently added movies and shows,
 * Not downloaded yet). The backdrop follows the poster in focus.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun TvHomeScreen(
    clients: Map<ArrService, ArrClient>,
    movies: Loader<List<MediaItem>>?,
    shows: Loader<List<MediaItem>>?,
    matches: JellyfinMatches?,
    place: LibraryPlace,
    takeFocus: Boolean,
    onOpen: (ArrClient, MediaItem) -> Unit,
) {
    val movieList = (movies?.state as? Load.Ok<List<MediaItem>>)?.value
    val showList = (shows?.state as? Load.Ok<List<MediaItem>>)?.value
    val loading = (movies != null && movieList == null && movies.state is Load.Loading) || (shows != null && showList == null && shows.state is Load.Loading)
    val shelves = remember(movieList, showList, matches) { homeShelves(movieList.orEmpty(), showList.orEmpty(), matches) }
    if (shelves.isEmpty()) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            if (loading) CircularProgressIndicator()
            else Text("Nothing to show yet. Use Search to add movies and shows.", style = MaterialTheme.typography.titleMedium, color = softText())
        }
        return
    }
    val resumeKeys = remember(shelves) { shelves.firstOrNull { it.key == "resume" }?.items.orEmpty().map { it.service.name + keyOf(it.item) }.toSet() }
    val first = shelves.first().items.first()
    val byKey = remember(shelves) { shelves.flatMap { sh -> sh.items.map { sh.key + ":" + it.service.name + keyOf(it.item) to it } }.toMap() }
    val hero = remember(shelves) { mutableStateOf(place.focusedKey?.let { byKey[it] } ?: first) }
    val heroShown = remember(shelves) { mutableStateOf(hero.value) }
    LaunchedEffect(shelves) { snapshotFlow { hero.value }.collectLatest { delay(350); heroShown.value = it } }
    val primary = remember { FocusRequester() }
    val restore = remember { FocusRequester() }
    val rowsFocused = remember { mutableStateOf(false) }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val heroH = maxHeight * 0.55f
        HomeBackdrop(heroShown)
        Column(Modifier.fillMaxSize()) {
            val scope = rememberCoroutineScope()
            // On the hero's buttons the first row shows underneath.
            HomeHero(heroShown, resumeKeys, matches, clients, primary, onOpen, Modifier.height(heroH).onFocusChanged {
                if (it.hasFocus && place.list.firstVisibleItemIndex != 0) scope.launch { place.list.animateScrollToItem(0) }
            })
            // Rows can arrive late (Continue watching once Jellyfin answers): keep the first row in view unless you're in the rows.
            LaunchedEffect(shelves.first().key) { if (!rowsFocused.value) place.list.scrollToItem(0) }
            val rowSpec = LocalBringIntoViewSpec.current
            CompositionLocalProvider(LocalBringIntoViewSpec provides NoAutoScroll) {
                LazyColumn(
                    state = place.list,
                    modifier = Modifier.fillMaxSize().onFocusChanged { rowsFocused.value = it.hasFocus },
                    contentPadding = PaddingValues(top = 4.dp, bottom = 300.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    itemsIndexed(shelves, key = { _, sh -> sh.key }) { index, shelf ->
                        Column(Modifier.onFocusChanged { if (it.hasFocus) scope.launch { place.list.animateScrollToItem(index) } }) {
                            RowTitle(shelf.title, Modifier.padding(top = 6.dp))
                            CompositionLocalProvider(LocalBringIntoViewSpec provides rowSpec) {
                                LazyRow(
                                    contentPadding = PaddingValues(horizontal = TvDims.edge, vertical = 6.dp),
                                    horizontalArrangement = TvRowArrangement,
                                ) {
                                    items(shelf.items, key = { it.service.name + keyOf(it.item) }) { t ->
                                        val key = shelf.key + ":" + t.service.name + keyOf(t.item)
                                        PosterCard(
                                            t.item,
                                            onClick = { place.focusedKey = key; clients[t.service]?.let { onOpen(it, t.item) } },
                                            modifier = if (place.focusedKey == key) Modifier.focusRequester(restore) else Modifier,
                                            onFocused = { place.focusedKey = key; hero.value = t },
                                            badge = { StatusDot(t.item) },
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        // Start on Resume/Play; coming back from a title, on its poster. Not while you browse the side menu.
        LaunchedEffect(Unit) {
            if (!takeFocus) return@LaunchedEffect
            delay(80)
            runCatching { if (place.focusedKey != null) restore.requestFocus() else primary.requestFocus() }
                .onFailure { runCatching { primary.requestFocus() } }
        }
    }
}

private fun homeShelves(movies: List<MediaItem>, shows: List<MediaItem>, matches: JellyfinMatches?): List<HomeShelf> {
    val out = mutableListOf<HomeShelf>()
    if (matches != null) {
        val resume = (movies.map { Titled(ArrService.RADARR, it) } + shows.map { Titled(ArrService.SONARR, it) })
            .filter { matches.inProgress(matches.forItem(it.service, it.item)) }
            .sortedBy { matches.progressRank(matches.forItem(it.service, it.item)) }
        if (resume.isNotEmpty()) out += HomeShelf("Continue watching", resume.take(30), "resume")
    }
    val newMovies = movies.filter { !it.missing }.sortedByDescending { it.raw.obj("movieFile")?.str("dateAdded") ?: it.raw.str("added") ?: "" }.take(30)
    if (newMovies.isNotEmpty()) out += HomeShelf("Recently added movies", newMovies.map { Titled(ArrService.RADARR, it) }, "movies")
    val newShows = shows.sortedByDescending { it.raw.str("added") ?: "" }.take(30)
    if (newShows.isNotEmpty()) out += HomeShelf("Recently added shows", newShows.map { Titled(ArrService.SONARR, it) }, "shows")
    val missing = movies.filter { it.missing && it.monitored && !it.status.startsWith("Not yet") }.map { Titled(ArrService.RADARR, it) }
    if (missing.isNotEmpty()) out += HomeShelf("Not downloaded yet", missing.take(40), "missing")
    return out
}

@Composable
private fun HomeBackdrop(shown: State<Titled>) {
    val item = shown.value.item
    val url = remember(item) { item.facts().fanartUrl }
    Backdrop(url)
}

@Composable
private fun HomeHero(
    shown: State<Titled>, resumeKeys: Set<String>, matches: JellyfinMatches?, clients: Map<ArrService, ArrClient>,
    primary: FocusRequester, onOpen: (ArrClient, MediaItem) -> Unit, modifier: Modifier,
) {
    val (service, item) = shown.value
    val f = remember(item) { item.facts() }
    val jf = matches?.forItem(service, item)
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val resuming = (service.name + keyOf(item)) in resumeKeys
    Column(
        modifier.fillMaxWidth().padding(start = TvDims.edge, top = 30.dp, end = TvDims.edge),
        verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.Bottom),
    ) {
        Text(
            (if (resuming) "Continue watching" else if (service == ArrService.RADARR) "Movie" else "Show").uppercase(),
            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold, letterSpacing = 1.5.sp),
            color = if (dev.arrhub.ui.LocalIsDark.current) StatusColors.warn else MaterialTheme.colorScheme.primary,
        )
        Text(item.title, style = MaterialTheme.typography.displaySmall, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.width(620.dp))
        val left = jf?.takeIf { it.canResume }?.runTimeTicks?.let { (it - jf.positionTicks) / 10_000 / 60_000 }?.takeIf { it > 0 }
        val meta = listOfNotNull(
            item.year?.toString(),
            f.runtimeMinutes?.let(::runtimeText),
            f.certification, f.extra,
            dev.arrhub.ui.qualityName(item),
            f.rating?.let { "★ %.1f".format(it) },
            left?.let { "${runtimeText(it.toInt())} left" },
        )
        Text(meta.joinToString(" · "), style = MaterialTheme.typography.titleSmall, color = softText(), maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(
            item.overview?.ifBlank { null } ?: "No summary available.",
            style = MaterialTheme.typography.bodyLarge, color = softText(),
            maxLines = 3, overflow = TextOverflow.Ellipsis, modifier = Modifier.width(560.dp),
        )
        jf?.progress?.let { ThinProgress(it, MaterialTheme.colorScheme.onSurface, Modifier.width(260.dp).padding(top = 2.dp), height = 4.dp) }
        Row(Modifier.padding(top = 8.dp, bottom = 6.dp), horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
            val open = { clients[service]?.let { onOpen(it, item) }; Unit }
            val playable = jf != null && (jf.isPlayable || matches?.inProgress(jf) == true)
            // One call site for the main button whatever it says, so the remote's focus stays on it when it changes.
            TvButton(
                when {
                    !playable -> "Details"
                    jf!!.canResume || matches?.inProgress(jf) == true -> "Resume"
                    else -> "Play"
                },
                {
                    val m = matches
                    when {
                        !playable -> open()
                        jf!!.isPlayable -> playJellyfin(ctx, jf, resume = true)
                        m != null -> scope.launch {
                            val next = runCatching { m.client.nextUpFor(m.userId, jf.id) }.getOrNull()
                            if (next != null) playJellyfin(ctx, next, resume = true) else open()
                        }
                    }
                },
                Modifier.focusRequester(primary), icon = if (playable) Icons.Filled.PlayArrow else Icons.Filled.Info, primary = true,
            )
            if (playable) TvButton("Details", open, icon = Icons.Filled.Info)
        }
    }
}
