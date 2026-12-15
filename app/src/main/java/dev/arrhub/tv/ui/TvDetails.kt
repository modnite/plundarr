package dev.arrhub.tv.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.BookmarkBorder
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Upgrade
import dev.arrhub.api.lowQuality
import dev.arrhub.api.upgrade
import dev.arrhub.api.describe
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.material3.Icon
import androidx.compose.material.icons.filled.Person
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.size
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.border
import dev.arrhub.api.ArrClient
import dev.arrhub.api.EpisodeRef
import dev.arrhub.api.MediaItem
import dev.arrhub.api.facts
import dev.arrhub.auth.ArrService
import dev.arrhub.jellyfin.JellyfinAccent
import dev.arrhub.jellyfin.JellyfinMatches
import dev.arrhub.jellyfin.JfItem
import dev.arrhub.jellyfin.clock
import dev.arrhub.jellyfin.episodes
import dev.arrhub.jellyfin.nextUpFor
import dev.arrhub.jellyfin.TICKS_PER_MS
import dev.arrhub.jellyfin.playJellyfin
import dev.arrhub.jellyfin.seasons
import dev.arrhub.ui.AddOptionsDialog
import dev.arrhub.ui.Load
import dev.arrhub.ui.ProgressBar
import dev.arrhub.ui.accent
import dev.arrhub.ui.rememberLoader
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Full-screen details for a movie or show. The remote starts on the main button (Play/Resume when
 * Jellyfin has it, Add for search results). Shows get season tabs and episode cards underneath.
 */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun TvDetails(
    client: ArrClient, item: MediaItem, matches: JellyfinMatches?,
    onAdded: () -> Unit = {}, onSetupJellyfin: () -> Unit = {},
    /** True when Jellyfin is set up and signed in on this device (so a missing match means it can't be reached). */
    jellyfinSignedIn: Boolean = false,
) {
    val f = remember(item) { item.facts() }
    val service = client.service
    val jf = if (item.inLibrary) matches?.forItem(service, item) else null
    val first = remember { FocusRequester() }
    val tabs = remember { FocusRequester() }
    var adding by remember { mutableStateOf(false) }
    var buttonsFocused by remember { mutableStateOf(false) }
    var added by remember { mutableStateOf(false) }
    var monitored by remember(item.id) { mutableStateOf(item.monitored) }
    var searching by remember(item.id) { mutableStateOf(false) }
    var upgrading by remember(item.id) { mutableStateOf(false) }
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    // Flat page (no backdrop): the poster carries the colour.
    Box(Modifier.fillMaxSize()) {
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(top = 28.dp, bottom = 36.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(Modifier.padding(horizontal = TvDims.edge), horizontalArrangement = Arrangement.spacedBy(36.dp), verticalAlignment = Alignment.Top) {
                dev.arrhub.ui.PosterImage(item, Modifier.width(180.dp).height(270.dp))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        item.title, maxLines = 2, overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.displaySmall.copy(fontSize = 40.sp, lineHeight = 43.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.8).sp),
                    )
                    val meta = listOfNotNull(
                        item.year?.toString(),
                        f.runtimeMinutes?.let { dev.arrhub.ui.runtimeText(it) },
                        f.certification, f.extra, f.studioOrNetwork,
                    )
                    Text(meta.joinToString(" · "), style = MaterialTheme.typography.titleSmall.copy(fontSize = 15.sp, fontWeight = FontWeight.Normal), color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    // Status line: a dot in the status colour, then status · quality · rating.
                    val status: Pair<String, Color>? = if (!item.inLibrary) null else when {
                        service == ArrService.RADARR && !item.missing -> "Downloaded" to dev.arrhub.ui.StatusColors.good
                        service == ArrService.RADARR && item.monitored -> "Missing" to dev.arrhub.ui.StatusColors.bad
                        service == ArrService.SONARR && item.status.isNotBlank() -> item.status.substringBefore(" ·") to (if (item.missing) dev.arrhub.ui.StatusColors.warn else dev.arrhub.ui.StatusColors.good)
                        else -> null
                    }
                    val parts = listOfNotNull(
                        status?.first, dev.arrhub.ui.qualityName(item), f.rating?.let { "★ %.1f".format(it) },
                        if (item.inLibrary && !monitored) "Unmonitored" else null,
                    )
                    if (parts.isNotEmpty()) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Box(Modifier.size(8.dp).clip(androidx.compose.foundation.shape.CircleShape).background(status?.second ?: dev.arrhub.ui.LocalAccent.current))
                        Text(parts.joinToString(" · "), style = MaterialTheme.typography.titleSmall.copy(fontSize = 15.sp, fontWeight = FontWeight.Medium), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    if (f.genres.isNotEmpty()) Text(f.genres.take(4).joinToString(" · "), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(
                        item.overview?.ifBlank { null } ?: "No summary available.",
                        style = MaterialTheme.typography.bodyLarge.copy(fontSize = 15.sp, lineHeight = 22.sp), color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 3, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 520.dp),
                    )
                    Spacer(Modifier.height(4.dp))
            // Buttons: the main one filled with the accent, the rest outlined.
            androidx.compose.foundation.layout.FlowRow(Modifier.onFocusChanged { buttonsFocused = it.hasFocus }, horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                when {
                    !item.inLibrary && !added -> TvButton("Add to ${service.displayName}", { adding = true }, Modifier.focusRequester(first), icon = Icons.Filled.Add, primary = true)
                    !item.inLibrary -> TvButton("Added", {}, Modifier.focusRequester(first))
                    jf != null && service == ArrService.RADARR -> MoviePlay(jf, first)
                    jf != null && matches != null -> NextUpButton(matches, jf, first)
                    // Jellyfin isn't connected on this device: say so, and offer the setup.
                    item.inLibrary && matches == null && !(service == ArrService.RADARR && item.missing) ->
                        TvButton(if (jellyfinSignedIn) "Can't reach Jellyfin" else "Jellyfin not signed in", onSetupJellyfin, Modifier.focusRequester(first))
                    // Shows without a Jellyfin match: jump to the season and episode list.
                    service == ArrService.SONARR -> TvButton("Episodes", { runCatching { tabs.requestFocus() } }, Modifier.focusRequester(first))
                    service == ArrService.RADARR && item.missing -> TvButton("Not downloaded yet", {}, Modifier.focusRequester(first))
                    else -> TvButton("Not in Jellyfin yet", {}, Modifier.focusRequester(first))
                }
                if (item.inLibrary && item.id != null) {
                    // A cam or telesync copy: swap it for a proper release (the quality chip above says which).
                    val radarr = client as? dev.arrhub.api.RadarrClient
                    if (radarr != null && item.lowQuality != null) TvButton(if (upgrading) "Searching…" else "Upgrade", {
                        if (!upgrading) {
                            upgrading = true
                            scope.launch {
                                val msg = try { radarr.upgrade(item).describe(item.title) }
                                catch (e: Exception) { "Couldn't search for an upgrade: ${e.message ?: "unknown error"}" }
                                upgrading = false
                                snackbar.showSnackbar(msg)
                            }
                        }
                    }, icon = Icons.Filled.Upgrade)
                    TvButton(if (searching) "Searching…" else "Search", {
                        if (!searching) {
                            searching = true
                            scope.launch {
                                val msg = try {
                                    if (client.searchNow(item) != null) "Search started. It shows in the Queue if a release is found." else "Couldn't start a search."
                                } catch (e: Exception) { "Couldn't start a search: ${e.message ?: "unknown error"}" }
                                searching = false
                                snackbar.showSnackbar(msg)
                            }
                        }
                    }, icon = Icons.Filled.Search)
                    TvButton(if (monitored) "Monitored" else "Monitor", {
                        val want = !monitored
                        monitored = want
                        scope.launch {
                            val msg = try {
                                client.setMonitored(item, want)
                                if (want) "Monitoring on." else "Monitoring off."
                            } catch (e: Exception) { monitored = !want; "Couldn't change monitoring: ${e.message ?: "unknown error"}" }
                            snackbar.showSnackbar(msg)
                        }
                    }, icon = if (monitored) Icons.Filled.Bookmark else Icons.Filled.BookmarkBorder)
                }
                if (item.inLibrary && jf == null && !(service == ArrService.RADARR && item.missing)) {
                    Text(
                        when {
                            matches != null -> "Jellyfin doesn't have this yet."
                            jellyfinSignedIn -> "Check the Jellyfin address in Settings."
                            else -> "Press to sign in to Jellyfin and play here."
                        },
                        style = MaterialTheme.typography.bodyMedium, color = softText(),
                        modifier = Modifier.align(Alignment.CenterVertically),
                    )
                }
            }
                }
            }
            if (item.inLibrary && service == ArrService.SONARR) {
                if (jf != null && matches != null) JellyfinSeasons(matches, jf, tabs)
                else item.id?.let { SonarrSeasons(client, it, tabs) }
            }
            CastShelf(client, item)
        }
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter))
    }
    // The main button can swap once Jellyfin answers (e.g. "Loading…" -> Play), which drops focus with
    // the old button. Put it back on the new one; also retry once in case the first request came too early.
    LaunchedEffect(jf?.id, matches != null) {
        repeat(2) { attempt ->
            delay(if (attempt == 0) 80 else 350)
            if (!buttonsFocused) runCatching { first.requestFocus() }
        }
    }

    if (adding) {
        AddOptionsDialog(
            client = client,
            title = "Add ${item.title}",
            onDismiss = { adding = false },
            onConfirm = { opts -> client.add(item, opts); "Added ${item.title}" },
            onDone = { msg -> adding = false; added = true; onAdded(); scope.launch { snackbar.showSnackbar(msg) } },
        )
    }
}

@Composable
private fun MoviePlay(jf: JfItem, first: FocusRequester) {
    val ctx = LocalContext.current
    TvButton(
        if (jf.canResume) "Resume ${clock(jf.positionTicks)}" else if (jf.played) "Play again" else "Play",
        { playJellyfin(ctx, jf, resume = jf.canResume) }, Modifier.focusRequester(first),
        icon = Icons.Filled.PlayArrow, primary = true,
    )
    if (jf.canResume) TvButton("Restart", { playJellyfin(ctx, jf, resume = false) }, icon = Icons.Filled.Replay)
    // Time left reads better from the sofa than a loose progress line between the buttons.
    if (jf.canResume) jf.runTimeTicks?.let { run ->
        val leftMin = ((run - jf.positionTicks).coerceAtLeast(0) / TICKS_PER_MS / 60_000).toInt()
        Text(
            if (leftMin >= 60) "${leftMin / 60} h ${leftMin % 60} min left" else "$leftMin min left",
            style = MaterialTheme.typography.bodyMedium, color = softText(), maxLines = 1, softWrap = false,
            modifier = Modifier.padding(horizontal = 4.dp),
        )
    }
}

@Composable
private fun NextUpButton(matches: JellyfinMatches, series: JfItem, first: FocusRequester) {
    val ctx = LocalContext.current
    val next = rememberLoader(series.id) { matches.client.nextUpFor(matches.userId, series.id) }
    val ep = (next.state as? Load.Ok<JfItem?>)?.value
    if (ep != null) {
        TvButton(
            (if (ep.canResume) "Resume " else "Play ") + (ep.episodeLabel ?: "next"),
            { playJellyfin(ctx, ep, resume = true) }, Modifier.focusRequester(first),
            icon = Icons.Filled.PlayArrow, primary = true,
        )
    } else {
        // Keep something focusable while loading, or when everything is watched.
        TvButton(if (next.state is Load.Ok<*>) "All watched" else "Loading…", {}, Modifier.focusRequester(first))
    }
}

/** Season tabs and episode cards from Jellyfin, each playable. */
@Composable
private fun JellyfinSeasons(matches: JellyfinMatches, series: JfItem, tabs: FocusRequester) {
    val ctx = LocalContext.current
    val seasons = rememberLoader(series.id) { matches.client.seasons(matches.userId, series.id) }
    val list = (seasons.state as? Load.Ok)?.value.orEmpty()
    if (list.isEmpty()) return
    var selected by remember(list) { mutableStateOf(list.firstOrNull { !it.played } ?: list.first()) }
    SeasonTabs(list.map { it.name }, list.indexOf(selected), tabs) { selected = list[it] }
    val eps = rememberLoader(selected.id) { matches.client.episodes(matches.userId, series.id, selected.id) }
    when (val s = eps.state) {
        is Load.Ok -> LazyRow(contentPadding = PaddingValues(horizontal = TvDims.edge, vertical = 8.dp), horizontalArrangement = TvRowArrangement) {
            items(s.value, key = { it.id }) { ep ->
                EpisodeCard(
                    label = listOfNotNull(ep.episodeLabel, when {
                        ep.played -> "watched ✓"
                        ep.canResume -> "${clock(ep.positionTicks)} in"
                        else -> null
                    }).joinToString(" · "),
                    title = ep.name,
                    imageUrl = if (ep.hasPrimary) matches.client.imageUrl(ep.id, 240) else null,
                    progress = ep.progress,
                    onClick = { playJellyfin(ctx, ep, resume = ep.canResume) },
                )
            }
        }
        Load.Loading -> Text("Loading episodes…", Modifier.padding(horizontal = TvDims.edge), color = softText())
        is Load.Failed -> Text("Couldn't load episodes: ${s.message}", Modifier.padding(horizontal = TvDims.edge), color = MaterialTheme.colorScheme.error)
    }
}

/** Without Jellyfin: Sonarr's own episode list, showing what's downloaded. */
@Composable
private fun SonarrSeasons(client: ArrClient, seriesId: Int, tabs: FocusRequester) {
    val eps = rememberLoader(seriesId) { client.episodes(seriesId) }
    val all = (eps.state as? Load.Ok<List<EpisodeRef>>)?.value.orEmpty()
    if (all.isEmpty()) return
    val bySeason = remember(all) { all.groupBy { it.season }.toSortedMap().filterKeys { it > 0 }.ifEmpty { all.groupBy { it.season } } }
    val seasons = bySeason.keys.toList()
    var selected by remember(all) { mutableStateOf(seasons.last()) }
    SeasonTabs(seasons.map { "Season $it" }, seasons.indexOf(selected), tabs) { selected = seasons[it] }
    LazyRow(contentPadding = PaddingValues(horizontal = TvDims.edge, vertical = 8.dp), horizontalArrangement = TvRowArrangement) {
        items(bySeason[selected].orEmpty().sortedBy { it.number }, key = { it.id }) { ep ->
            EpisodeCard(
                label = "S%02dE%02d".format(ep.season, ep.number) + if (ep.hasFile) " · on disk" else " · not downloaded",
                title = ep.title, imageUrl = null, progress = null, onClick = {},
            )
        }
    }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun SeasonTabs(names: List<String>, selected: Int, tabs: FocusRequester, onSelect: (Int) -> Unit) {
    // Moving up or down into the tabs lands on the open season, so passing through doesn't switch seasons.
    // A plain scrolling Row (not lazy) keeps every tab composed, so the open one can always take focus.
    Row(
        Modifier.focusProperties { enter = { tabs } }.focusGroup()
            .horizontalScroll(rememberScrollState()).padding(horizontal = TvDims.edge, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        names.indices.forEach { i ->
            val on = i == selected
            FocusBox(onClick = { onSelect(i) }, modifier = if (on) Modifier.focusRequester(tabs) else Modifier, shape = CircleShape, focusedScale = 1.05f, onFocused = { onSelect(i) }) {
                Text(
                    names[i], maxLines = 1, softWrap = false,
                    color = if (on) MaterialTheme.colorScheme.surface else MaterialTheme.colorScheme.onSurface,
                    style = MaterialTheme.typography.labelLarge,
                    // Like the filter chips: the open season inverted, the others a hairline outline.
                    modifier = (if (on) Modifier.background(MaterialTheme.colorScheme.onSurface) else Modifier.border(1.dp, MaterialTheme.colorScheme.outlineVariant, CircleShape))
                        .padding(horizontal = 18.dp, vertical = 8.dp),
                )
            }
        }
    }
}

@Composable
private fun EpisodeCard(label: String, title: String, imageUrl: String?, progress: Float?, onClick: () -> Unit) {
    Column(Modifier.width(220.dp)) {
        FocusBox(onClick, Modifier.fillMaxWidth().aspectRatio(16f / 9f), focusedScale = 1.05f) {
            Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceContainerHigh)) {
                if (imageUrl != null) AsyncImage(imageUrl, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                else Text(label.substringBefore(" ·"), Modifier.align(Alignment.Center), style = MaterialTheme.typography.titleLarge, color = softText())
                progress?.let {
                    Box(Modifier.align(Alignment.BottomStart).fillMaxWidth(it).height(4.dp).background(JellyfinAccent))
                }
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(label, style = MaterialTheme.typography.labelMedium, color = softText(), maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(title, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}


/** Cast from Radarr/Sonarr (TMDB/TVDB data), the same source as the phone details card. Focusable so the D-pad reaches it. */
@Composable
private fun CastShelf(client: ArrClient, item: MediaItem) {
    val cast = rememberLoader(client, item.raw) { client.cast(item) }
    val list = (cast.state as? Load.Ok)?.value.orEmpty()
    if (list.isEmpty()) return
    Column(Modifier.padding(top = 14.dp)) {
        RowTitle("Cast")
        LazyRow(
            contentPadding = PaddingValues(horizontal = TvDims.edge),
            horizontalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            items(list, key = { it.name + (it.character ?: "") }) { c ->
                Column(Modifier.width(112.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    FocusBox(onClick = {}, Modifier.size(96.dp), shape = CircleShape) {
                        Box(Modifier.fillMaxSize().clip(CircleShape).background(MaterialTheme.colorScheme.surfaceVariant), contentAlignment = Alignment.Center) {
                            if (c.photoUrl != null) AsyncImage(
                                model = dev.arrhub.api.sizedImageUrl(c.photoUrl, 185), contentDescription = null,
                                contentScale = ContentScale.Crop, modifier = Modifier.matchParentSize(),
                            ) else Icon(Icons.Filled.Person, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(c.name, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
                    c.character?.let {
                        Text(it, style = MaterialTheme.typography.labelMedium, color = softText(), maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
                    }
                }
            }
        }
    }
}
