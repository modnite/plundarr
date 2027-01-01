package dev.arrhub.tv.ui

import androidx.compose.ui.graphics.graphicsLayer
import dev.arrhub.ui.glass
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.focusable
import androidx.compose.foundation.focusGroup
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.key.key
import dev.arrhub.ui.GlassPanel
import dev.arrhub.ui.PanelItem
import dev.arrhub.ui.Prose
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import dev.arrhub.jellyfin.findNow
import dev.arrhub.jellyfin.searchTitle
import dev.arrhub.api.ArrClient
import dev.arrhub.api.MediaItem
import dev.arrhub.api.RadarrClient
import dev.arrhub.api.nothingToSearch
import dev.arrhub.api.facts
import dev.arrhub.api.lowQuality
import dev.arrhub.auth.ArrService
import dev.arrhub.jellyfin.JellyfinMatches
import dev.arrhub.jellyfin.JfItem
import dev.arrhub.jellyfin.clock
import dev.arrhub.jellyfin.leftText
import dev.arrhub.jellyfin.playJellyfin
import dev.arrhub.ui.fitWidth
import dev.arrhub.ui.AddTitleDialog
import dev.arrhub.ui.AppSheet
import dev.arrhub.ui.CastSheet
import dev.arrhub.ui.EpisodeRow
import dev.arrhub.ui.pickKey
import dev.arrhub.ui.Glyph
import dev.arrhub.ui.Load
import dev.arrhub.ui.PickSheet
import dev.arrhub.ui.ShowEpisodes
import dev.arrhub.ui.SlimBar
import dev.arrhub.ui.SlimRow
import dev.arrhub.ui.SlimSwitchRow
import dev.arrhub.ui.SlimText
import dev.arrhub.ui.castLine
import dev.arrhub.ui.fileFact
import dev.arrhub.ui.metaLine
import dev.arrhub.ui.rememberLoader
import dev.arrhub.ui.rememberShowEpisodes
import dev.arrhub.ui.seasonName
import dev.arrhub.ui.statusWords
import dev.arrhub.ui.subText
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private enum class TvSheet { CAST, RELEASES, FILES, EPISODE }

/**
 * Full-screen details for a movie or show. The remote starts on the main button (Play or Resume when Jellyfin
 * has it, Search for a missing title, Add for a search result). A show has its episodes underneath.
 */
@Composable
fun TvDetails(
    client: ArrClient, item: MediaItem, matches: JellyfinMatches?,
    onAdded: () -> Unit = {}, onSetupJellyfin: () -> Unit = {},
    /** True when Jellyfin is set up and signed in on this device (so a missing match means it can't be reached). */
    jellyfinSignedIn: Boolean = false,
    /** The title was taken out of the library. */
    onRemoved: () -> Unit = {},
    /** Opens the queue, for a title on its way. */
    onQueue: () -> Unit = {},
) {
    val facts = remember(item) { item.facts() }
    val cs = MaterialTheme.colorScheme
    val ctx = LocalContext.current
    val service = client.service
    val radarr = client as? RadarrClient
    val jf = if (item.inLibrary) matches?.forItem(service, item) else null
    val isShow = service == ArrService.SONARR && item.inLibrary && item.id != null
    val low = item.lowQuality?.takeIf { radarr != null && item.inLibrary }
    var added by remember { mutableStateOf(false) }
    var adding by remember { mutableStateOf(false) }
    var sheet by remember(item.id) { mutableStateOf<TvSheet?>(null) }
    val limited = dev.arrhub.auth.OwnKey.limited
    val monitoring = dev.arrhub.ui.rememberMonitoring(client, item, "Monitoring on.", "Monitoring off.")
    val monitored = monitoring.on
    var searching by remember(item.id) { mutableStateOf(false) }
    val upgrading = dev.arrhub.ui.Upgrades.running(item)
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    // What a search or an upgrade came to: at the foot of the page while it is open, as a message once it is closed.
    val toast = dev.arrhub.ui.rememberSay()
    val here = remember { booleanArrayOf(true) }
    androidx.compose.runtime.DisposableEffect(Unit) { onDispose { here[0] = false } }
    val tell: (String) -> Unit = { if (here[0]) scope.launch { snackbar.currentSnackbarData?.dismiss(); snackbar.showSnackbar(it) } else toast(it) }
    val cast = rememberLoader(client, item.id ?: item.title) { client.cast(item) }
    val people = (cast.state as? Load.Ok)?.value.orEmpty()

    // What Play plays: the movie itself, or the show's half-watched or next episode.
    val nextUp = rememberLoader(jf?.id, matches) { if (isShow && jf != null) matches?.episodeToPlay(jf) else null }
    val playable: JfItem? = if (isShow) (nextUp.state as? Load.Ok<JfItem?>)?.value else jf
    val show = if (isShow) rememberShowEpisodes(client, item.id!!, matches, jf, dev.arrhub.ui.fileCount(item, service)) else null
    var pickedSeason by androidx.compose.runtime.saveable.rememberSaveable(item.id) { mutableStateOf<Int?>(null) }
    val season = show?.let { s -> pickedSeason?.takeIf { it in s.seasons } ?: s.start(playable?.season) }

    val search: () -> Unit = {
        if (item.nothingToSearch(service)) tell(dev.arrhub.ui.NOTHING_MONITORED)
        else if (!searching) {
            searching = true
            tell("Searching for ${item.title}")
            dev.arrhub.jellyfin.AppScope.launch {
                val msg = try {
                    client.searchTitle(item)
                } catch (e: Exception) { "Couldn't start a search: ${e.message ?: "unknown error"}" }
                searching = false
                tell(msg)
            }
        }
    }
    // A torrent on its way: it can be watched before it is complete.
    val arriving = dev.arrhub.jellyfin.rememberArriving(client, item.id, matches != null && (isShow || item.missing), tell)
    val coming = if (playable == null) arriving.first else null
    val canPlayNow = coming?.ready == true && !arriving.starting
    // The remote waits on the button below the grey one, and goes to Play now once that can be pressed.
    val waiting = remember { booleanArrayOf(false, false) } // the button was grey, the one below it has the focus
    val setMonitored: () -> Unit = { monitoring.set(!monitoring.on, tell) }
    val upgrade: () -> Unit = { if (radarr != null) dev.arrhub.ui.Upgrades.start(radarr, item, tell) }
    // Quality, Watched and Remove: the same questions as after Select in the library.
    val manage = if (item.inLibrary && item.id != null) dev.arrhub.ui.titleActions(client, listOf(item), matches, removed = onRemoved) else null
    var episode by remember(item.id) { mutableStateOf<EpisodeRow?>(null) }
    var choosing by remember(item.id) { mutableStateOf<EpisodeRow?>(null) }

    val first = remember { FocusRequester() }
    var buttonsFocused by remember { mutableStateOf(false) }
    val untouched = remember { booleanArrayOf(true) } // no key pressed on this page yet
    val inEpisodes = remember { booleanArrayOf(false) }
    // The one line that says where this title stands; the dot takes the accent when there is something to watch.
    val status: Pair<String, Boolean>? = if (low != null) "This copy is a $low." to true else statusWords(item, service, monitored, null)
    val problem = dev.arrhub.jellyfin.jellyfinProblem(matches)
    /** Why there is no Play button, when that isn't obvious. */
    val noPlay = when {
        !item.inLibrary || playable != null || (radarr != null && item.missing) -> null
        matches == null && problem != null -> problem
        matches == null -> if (jellyfinSignedIn) "Can't reach Jellyfin. Check its address in Settings." else "Sign in to Jellyfin to play here."
        jf == null -> "Jellyfin doesn't have this yet."
        jf.played && nextUp.state is Load.Ok -> "All watched"
        else -> null
    }

    val about = item.overview?.ifBlank { null } ?: "No summary available."
    val light = if (cs.background.luminance() < 0.5f) Color(0xFFE2E2E6) else cs.subText
    val height = if (isShow) 52.dp else 56.dp
    /** Play (or what stands in for it), then what goes with watching it. */
    val mainButtons: @Composable () -> Unit = {
        val main = Modifier.focusRequester(first)
        val looking = isShow && jf != null && nextUp.state is Load.Loading
        val signIn = matches == null && !(radarr != null && item.missing)
        when {
            !item.inLibrary && !added -> TvButton("Add to ${service.displayName}", { adding = true }, main, icon = Glyph.Download, primary = true, height = height)
            !item.inLibrary -> TvButton("Added", {}, main, icon = Glyph.Check, height = height)
            coming != null -> {
                // Not ready yet: the remote starts on the button beside it.
                TvButton(if (arriving.starting) "Starting" else if (coming.ready) "Play now" + coming.episode?.let { ", episode ${it.episode}" }.orEmpty() else coming.whyNot, { arriving.play(coming) }, if (canPlayNow) main else Modifier, icon = Glyph.Play, primary = true, height = height, enabled = canPlayNow)
                TvButton("See the download", onQueue, Modifier.onFocusChanged { waiting[1] = it.isFocused }.then(if (canPlayNow) Modifier else main), icon = Glyph.Activity, height = height)
            }
            playable != null -> TvButton(
                when {
                    isShow -> (if (playable.canResume) "Resume" else "Play") + (playable.episode?.let { " episode $it" } ?: "")
                    playable.canResume -> "Resume from ${clock(playable.positionTicks)}"
                    else -> if (playable.played) "Play again" else "Play"
                },
                { playJellyfin(ctx, playable, resume = isShow || playable.canResume) }, main, icon = Glyph.Play, primary = true, height = height,
            )
            looking -> TvButton("Loading", {}, main, height = height)
            // Jellyfin isn't connected on this device: offer the setup.
            signIn -> TvButton(if (jellyfinSignedIn) "Jellyfin settings" else "Sign in to Jellyfin", onSetupJellyfin, main, height = height)
            else -> {
                TvButton(if (searching) "Searching" else "Search", search, main, icon = Glyph.Search, primary = true, height = height)
                if (manage != null && !limited) TvButton("Choose a release", { sheet = TvSheet.RELEASES }, icon = Glyph.ListView, height = height)
            }
        }
        if (low != null && !limited) TvButton(if (upgrading) "Looking for a better copy" else "Look for a better copy", upgrade, icon = Glyph.Upgrade, height = height, enabled = !upgrading)
        if (playable != null && playable.canResume) TvButton("Start over", { playJellyfin(ctx, playable, resume = false) }, icon = Glyph.Restart, height = height)
        if (playable != null) manage?.watched?.let { TvButton("Watched", it, icon = Glyph.Eye, height = height) }
        if (manage == null && people.isNotEmpty()) TvButton("Actors", { sheet = TvSheet.CAST }, icon = Glyph.People, height = height)
    }
    /** Search is already the main button when there is nothing to play. */
    val searchIsMain = playable == null && coming == null && !(isShow && jf != null && nextUp.state is Load.Loading) && !(matches == null && !(radarr != null && item.missing))
    /** Looking after the title itself. Settings has a switch that hides these. */
    val care = if (manage == null || !dev.arrhub.ui.rememberManageShown()) emptyList() else listOfNotNull(
        if (limited) null else PanelItem(if (monitored) "Monitored" else "Monitor", if (monitored) Glyph.BookmarkFilled else Glyph.Bookmark, onClick = setMonitored),
        if (!searchIsMain) PanelItem(if (searching) "Searching" else "Search", Glyph.Search, onClick = search) else null,
        if (radarr != null && !limited && !item.missing && low == null) PanelItem(if (upgrading) "Searching" else "Upgrade", Glyph.Upgrade, onClick = upgrade) else null,
        if (!searchIsMain && !limited) PanelItem("Releases", Glyph.ListView) { sheet = TvSheet.RELEASES } else null,
        if (limited) null else PanelItem("Quality", Glyph.Film, onClick = manage.quality),
        if (playable == null) manage.watched?.let { PanelItem("Watched", Glyph.Eye, onClick = it) } else null,
        if (!limited && dev.arrhub.ui.fileCount(item, service) > 0) PanelItem("Files", Glyph.Folder) { sheet = TvSheet.FILES } else null,
        if (people.isNotEmpty() || isShow) PanelItem(if (people.isNotEmpty()) "Actors" else "About", Glyph.People) { sheet = TvSheet.CAST } else null,
        if (limited) null else PanelItem("Remove", Glyph.Trash, onClick = manage.remove),
    )
    val buttonRow = Modifier.onFocusChanged { buttonsFocused = it.hasFocus }.onPreviewKeyEvent { if (it.type == KeyEventType.KeyDown) untouched[0] = false; false }
    // A show's episodes have a page of their own; its top shows on the show's page, and moving down onto it opens it.
    var inside by androidx.compose.runtime.saveable.rememberSaveable(item.id) { mutableStateOf(false) }
    val leave = { inside = false; inEpisodes[0] = false; buttonsFocused = false }
    val wasInside = remember { booleanArrayOf(inside) }
    LaunchedEffect(inside) { if (!inside && wasInside[0]) { delay(60); runCatching { first.requestFocus() } }; wasInside[0] = inside; if (inside) inEpisodes[0] = true }

    Box(Modifier.fillMaxSize().background(cs.background)) {
        if (inside && show != null && season != null) EpisodesPage(client, item.title, show, season, playable, matches, arriving, facts.fanartUrl, { episode = it; sheet = TvSheet.EPISODE }, leave) { pickedSeason = it }
        else TvArt(facts.fanartUrl ?: item.posterUrl, if (isShow) ArtFade.SHOW else ArtFade.TITLE) {
            Box(Modifier.fillMaxSize()) {
                if (!isShow) Column(Modifier.padding(start = TvDims.edge, end = TvDims.edge, top = if (care.isEmpty()) 150.dp else 64.dp).then(buttonRow)) {
                    dev.arrhub.ui.BigTitle(item.title, Modifier.width(620.dp).padding(bottom = 3.dp), 48f)
                    val wide = Modifier.width(620.dp).padding(top = 4.dp)
                    metaLine(item, facts).takeIf { it.isNotEmpty() }?.let { SlimText(it, 16.5.sp, FontWeight.Normal, light, wide, fit = true) }
                    val words = if (coming != null) coming.words else listOfNotNull(status?.first, fileFact(item, service)?.first).joinToString(" \u00B7 ")
                    if (words.isNotEmpty()) SlimText(words, 16.5.sp, FontWeight.Medium, modifier = wide, fit = true)
                    if (coming != null) SlimBar(coming.progress, Modifier.padding(top = 10.dp).width(440.dp), 6.dp)
                    val notes = listOfNotNull(noPlay)
                    Prose(
                        if (coming != null) "You can start watching while the rest arrives. It is ready in a few seconds." else about,
                        Modifier.width(440.dp).padding(top = 10.dp), 16.5.sp, light, maxLines = if (notes.isEmpty()) 4 else 3,
                    )
                    notes.forEach { SlimText(it, 16.5.sp, FontWeight.Medium, modifier = wide.padding(top = 5.dp), fit = true) }
                    Row(Modifier.padding(top = 17.dp).fitWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) { mainButtons() }
                } else Column(Modifier.padding(start = TvDims.edge, end = TvDims.edge, top = 40.dp).then(buttonRow)) {
                    dev.arrhub.ui.BigTitle(item.title, Modifier.width(620.dp), 44f)
                    val next = when {
                        coming != null -> coming.words
                        playable != null -> "Next: " + listOfNotNull(playable.episode?.let { "episode $it" }, playable.name.ifBlank { null }).joinToString(", ")
                        dev.arrhub.ui.Percents.of[service]?.get(item.id) == null -> noPlay
                        else -> null
                    }
                    SlimText(listOfNotNull(status?.first, next).joinToString(" \u00B7 "), 16.5.sp, FontWeight.Normal, light, Modifier.padding(top = 4.dp, bottom = 16.dp), fit = true)
                    Row(Modifier.fitWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) { mainButtons() }
                    if (care.isNotEmpty()) GlassPanel(care, Modifier.padding(top = 14.dp), columns = care.size, cell = 66.dp, pad = 6.dp, icon = 23.dp, fontSize = 14.5.sp)
                    else Prose(about, Modifier.width(520.dp).padding(top = 14.dp), 15.5.sp, light, maxLines = 3)
                }
                if (!isShow && care.isNotEmpty()) Column(Modifier.align(Alignment.BottomStart).padding(start = TvDims.edge, end = TvDims.edge, bottom = 26.dp).then(buttonRow)) {
                    SlimText("Manage", 15.5.sp, FontWeight.Medium, light, Modifier.padding(bottom = 9.dp))
                    GlassPanel(care, columns = care.size, cell = 76.dp, pad = 8.dp, icon = 25.dp, fontSize = 15.sp)
                }
                if (show != null) Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().height(540.dp - 300.dp)) { EpisodesTop(show, season, playable, matches, facts.fanartUrl, show.reload) { inside = true } }
            }
        }
        // Over the picture, clear of every button.
        SnackbarHost(snackbar, Modifier.align(Alignment.TopEnd).padding(top = 28.dp, end = TvDims.edge)) {
            Box(Modifier.background(if (cs.background.luminance() < 0.5f) Color(0xF22C2C2F) else Color(0xF2FFFFFF), RoundedCornerShape(16.dp)).padding(horizontal = 20.dp, vertical = 14.dp).widthIn(max = 420.dp)) { SlimText(it.visuals.message, 16.sp, FontWeight.Medium, maxLines = 4) }
        }
    }

    // The main button can change once Jellyfin answers (Loading, then Play), which drops focus with the old
    // button. Put it back on the new one; also retry in case the first request came too early.
    LaunchedEffect(playable?.id, matches != null, nextUp.state is Load.Loading, coming != null, canPlayNow) {
        val now = canPlayNow && waiting[0] && waiting[1]
        waiting[0] = coming != null && !canPlayNow
        repeat(3) { attempt ->
            delay(if (attempt == 0) 80 else 300)
            // Not once the remote has been among the episodes: marking some as watched reloads them, and it stays there.
            if ((!buttonsFocused && !inEpisodes[0] || untouched[0] || now && attempt == 0) && sheet == null) runCatching { first.requestFocus() }
        }
    }

    val close = { sheet = null }
    when (sheet) {
        TvSheet.CAST -> CastSheet(people, if (isShow) listOfNotNull(listOfNotNull(metaLine(item, facts).ifBlank { null }, facts.studioOrNetwork?.takeIf { it.isNotBlank() }).joinToString(" \u00B7 "), about) else emptyList(), close)
        TvSheet.RELEASES -> dev.arrhub.ui.ReleaseChooser(client, item, show, season, close)
        TvSheet.FILES -> dev.arrhub.ui.MediaFilesDialog(client, item, season, close)
        // An episode there is nothing to play of: look for it instead.
        TvSheet.EPISODE -> episode?.let { e -> AppSheet(close, listOfNotNull(e.number?.toString(), e.title).joinToString(". ")) { s ->
            val now = arriving.episode(e.sonarr?.id)
            SlimText(now?.let { if (it.ready) it.words else it.words + ". " + it.whyNot } ?: e.line, 14.sp, FontWeight.Medium, cs.onSurfaceVariant, Modifier.padding(horizontal = 14.dp).padding(bottom = 8.dp))
            val id = e.sonarr?.id
            if (now?.ready == true) SlimRow("Play now", { s.close { arriving.play(now) } }, glyph = Glyph.Play)
            if (id != null) {
                SlimRow("Search", { s.close { tell("Searching for ${e.title}"); dev.arrhub.jellyfin.AppScope.launch {
                    tell(try { client.findNow(dev.arrhub.api.ReleaseTarget.Episode(id), e.title) } catch (x: Exception) { "Couldn't start a search: ${x.message ?: "unknown error"}" })
                } } }, glyph = Glyph.Search)
                SlimRow("Choose a release", { s.close { choosing = e } }, glyph = Glyph.Download)
            }
        } }
        null -> {}
    }
    choosing?.let { e -> dev.arrhub.ui.ReleaseSheet(client, dev.arrhub.api.ReleaseTarget.Episode(e.sonarr!!.id), "${item.title}, ${e.sonarr.label}") { choosing = null } }
    if (adding) AddTitleDialog(client, item, onDismiss = { adding = false }) { msg ->
        adding = false; added = true; onAdded(); scope.launch { snackbar.showSnackbar(msg) }
    }
}

/** The seasons as words and the first few episodes from where you are. Moving down onto it opens [EpisodesPage]. */
@Composable
private fun EpisodesTop(show: ShowEpisodes, season: Int?, next: JfItem?, matches: JellyfinMatches?, picture: String?, onRetry: () -> Unit, onEnter: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    if (season == null) {
        Column(Modifier.padding(start = TvDims.edge, end = TvDims.edge, top = 14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            SlimText(when { show.loading -> "Loading episodes"; show.error != null -> "Couldn't load the episodes: ${show.error}"; else -> "No episodes listed yet." }, 17.sp, FontWeight.Medium, maxLines = 3)
            if (show.error != null && !show.loading) TvButton("Try again", onRetry, icon = Glyph.Restart)
        }
        return
    }
    val rows = show.seasons.getValue(season)
    val numbers = show.seasons.keys.toList()
    Column(Modifier.onFocusChanged { if (it.isFocused) onEnter() }.focusable().padding(horizontal = TvDims.edge)) {
        Row(Modifier.fillMaxWidth().height(42.dp), verticalAlignment = Alignment.CenterVertically) {
            val at = numbers.indexOf(season)
            Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(28.dp)) {
                numbers.drop((at - 2).coerceIn(0, (numbers.size - 6).coerceAtLeast(0))).take(6).forEach { n -> SlimText(seasonName(n), 17.sp, if (n == season) FontWeight.SemiBold else FontWeight.Medium, if (n == season) cs.onSurface else cs.onSurfaceVariant) }
            }
            Row(Modifier.height(40.dp).glass(RoundedCornerShape(13.dp)).padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                androidx.compose.material3.Icon(Glyph.Check, null, Modifier.size(17.dp))
                SlimText("Select", 15.5.sp, FontWeight.SemiBold)
            }
        }
        val at = rows.indexOfFirst { next != null && it.jf?.id == next.id }
        Row(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(14.6.dp)) {
            rows.drop((at - 2).coerceIn(0, (rows.size - 4).coerceAtLeast(0))).take(4).forEach { e ->
                Column(Modifier.width(205.dp)) {
                    Box {
                        EpisodePicture(e, matches, 205.dp, 115.dp, 14.dp, picture)
                        e.jf?.takeIf { it.canResume }?.progress?.let { SlimBar(it, Modifier.align(Alignment.BottomCenter).padding(horizontal = 10.dp, vertical = 8.dp), 4.dp) }
                    }
                    SlimText(e.name, 17.sp, FontWeight.Medium, modifier = Modifier.padding(top = 9.dp), fit = true)
                    SlimText(e.jf?.leftText ?: e.line, 15.sp, FontWeight.Normal, if (e.missing || e.jf?.canResume == true) cs.onSurface else cs.onSurfaceVariant, fit = true)
                }
            }
        }
    }
}

private val EpisodeRow.name get() = listOfNotNull(number?.toString(), title).joinToString(". ")

/** An episode that isn't there yet has the show's picture, dimmed. */
@Composable
private fun EpisodePicture(e: EpisodeRow, matches: JellyfinMatches?, w: Dp, h: Dp, corner: Dp, show: String?) {
    val own = e.jf?.takeIf { it.hasPrimary }?.let { matches?.client?.imageUrl(it.id, 400) }
    Box(if (own == null) Modifier.graphicsLayer { alpha = 0.45f } else Modifier) { BakedImage(own ?: show, w, h, corner, e.number?.toString().orEmpty()) }
}

/** Every episode of a season, one to a line, with what it is about beside the one the remote is on. Back, or up past the top, returns to the show. */
@Composable
private fun EpisodesPage(
    client: ArrClient, title: String, show: ShowEpisodes, season: Int, next: JfItem?, matches: JellyfinMatches?, arriving: dev.arrhub.jellyfin.ArrivingTitle, picture: String?,
    onNothingToPlay: (EpisodeRow) -> Unit, onLeave: () -> Unit, onSeason: (Int) -> Unit,
) {
    BackHandler(onBack = onLeave)
    val cs = MaterialTheme.colorScheme
    val ctx = LocalContext.current
    val rows = show.seasons.getValue(season)
    val numbers = show.seasons.keys.toList()
    // Another season starts afresh.
    val picks = remember(season) { dev.arrhub.ui.Picks() }
    val start = remember { FocusRequester() }
    val tab = remember { FocusRequester() }
    if (picks.on) dev.arrhub.ui.EpisodeBulk(client, rows, picks, matches, false, show.reload)
    val at = remember(season, next?.id) { rows.indexOfFirst { next != null && it.jf?.id == next.id }.coerceAtLeast(0) }
    val list = remember(season) { androidx.compose.foundation.lazy.LazyListState((at - 2).coerceAtLeast(0)) }
    var landed by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { repeat(3) { delay(if (it == 0) 40 else 200); if (!landed) runCatching { start.requestFocus() } } }
    Column(Modifier.fillMaxSize()) {
        if (picks.on) dev.arrhub.ui.TvBulkRow(picks, Modifier.padding(start = TvDims.edge, end = TvDims.edge, top = 24.dp, bottom = 23.dp))
        else {
            Row(
                Modifier.fillMaxWidth().padding(start = TvDims.edge, end = TvDims.edge, top = 30.dp).onPreviewKeyEvent { if (it.type == KeyEventType.KeyDown && it.key == androidx.compose.ui.input.key.Key.DirectionUp) { onLeave(); true } else false },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SlimText(title, 28.sp, FontWeight.Normal, modifier = Modifier.weight(1f).padding(end = 20.dp), fit = true)
                dev.arrhub.ui.TvSelectButton(picks) { start.requestFocus() }
            }
            // The words carry 14dp of their own on both sides, for the highlight.
            LazyRow(
                Modifier.padding(top = 3.dp).focusProperties { @OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class) run { enter = { tab } } }.focusGroup(),
                state = rememberLazyListState((numbers.indexOf(season) - 3).coerceAtLeast(0)), contentPadding = PaddingValues(horizontal = TvDims.edge - 14.dp),
            ) {
                items(numbers.size, key = { numbers[it] }) { i -> TvTab(seasonName(numbers[i]), numbers[i] == season, { onSeason(numbers[i]) }, if (numbers[i] == season) Modifier.focusRequester(tab) else Modifier, size = 18.sp) }
            }
        }
        LazyColumn(Modifier.fillMaxSize(), state = list, contentPadding = PaddingValues(start = 41.dp, end = 41.dp, top = 5.dp, bottom = 30.dp)) {
            itemsIndexed(rows, key = { i, e -> e.sonarr?.id ?: e.jf?.id ?: i }) { i, e ->
                EpisodeLine(e, matches, picks, picture, arriving.episode(e.sonarr?.id), (if (i == at) Modifier.focusRequester(start) else Modifier).onFocusChanged { if (it.isFocused) landed = true }) {
                    if (picks.on) picks.toggle(e.pickKey) else if (e.jf != null) playJellyfin(ctx, e.jf, resume = true) else if (e.sonarr != null) onNothingToPlay(e)
                }
            }
        }
    }
}

@Composable
private fun EpisodeLine(e: EpisodeRow, matches: JellyfinMatches?, picks: dev.arrhub.ui.Picks, picture: String?, coming: dev.arrhub.jellyfin.Arriving?, modifier: Modifier, onClick: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    val fill = dev.arrhub.tv.tvHighlight(cs)
    val dark = fill.luminance() > 0.5f
    FocusBox(onClick, modifier.fillMaxWidth().height(82.dp), shape = RoundedCornerShape(16.dp), clipContent = false, plain = true) { focused ->
        val ink = if (!focused) cs.onSurface else if (dark) Color(0xFF0A0A0A) else Color.White
        val quiet = if (!focused) cs.onSurfaceVariant else if (dark) Color(0xFF444444) else Color(0xFFD2D2D6)
        Row(Modifier.fillMaxSize().then(if (focused) Modifier.background(fill, RoundedCornerShape(16.dp)) else Modifier).padding(horizontal = 7.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.clip(RoundedCornerShape(10.dp))) {
                EpisodePicture(e, matches, 122.dp, 68.dp, if (focused) 0.dp else 10.dp, picture)
                (e.jf?.progress?.takeIf { e.jf.canResume } ?: coming?.progress)?.let { SlimBar(it, Modifier.align(Alignment.BottomCenter).padding(horizontal = 7.dp, vertical = 6.dp).width(108.dp), 4.dp) }
            }
            val words = e.jf?.overview?.takeIf { focused && !picks.on && it.isNotBlank() }
            Column(Modifier.padding(start = 18.dp).then(if (words != null) Modifier.width(300.dp) else Modifier.weight(1f)), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                dev.arrhub.ui.SlidingName(e.name, 19.sp, color = ink, weight = FontWeight.Medium, run = focused)
                SlimText(e.jf?.leftText ?: coming?.words ?: e.line, 15.5.sp, FontWeight.Normal, if (!focused && (e.missing || e.jf?.canResume == true)) cs.onSurface else quiet, fit = true)
            }
            if (words != null) Text(words, Modifier.weight(1f).padding(start = 18.dp, end = 13.dp), color = if (dark) Color(0xFF333333) else Color.White, maxLines = 3, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium.copy(fontSize = 15.5.sp, lineHeight = 21.sp))
            if (picks.on) dev.arrhub.ui.TvTick(e.pickKey in picks, Modifier.padding(end = 7.dp), onPicture = false, inverse = focused && dark)
        }
    }
}
