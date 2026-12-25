package dev.arrhub.tv.ui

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
import dev.arrhub.ui.LocalAccent
import dev.arrhub.ui.PickSheet
import dev.arrhub.ui.ShowEpisodes
import dev.arrhub.ui.SlimBar
import dev.arrhub.ui.SlimRow
import dev.arrhub.ui.SlimSwitchRow
import dev.arrhub.ui.SlimText
import dev.arrhub.ui.castLine
import dev.arrhub.ui.fileFact
import dev.arrhub.ui.metaLine
import dev.arrhub.ui.onDiskText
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

    val studio = facts.studioOrNetwork?.takeIf { it.isNotBlank() }
    val big = if (isShow) 40.dp else 48.dp
    /** Play (or what stands in for it) and Start over. */
    val mainButtons: @Composable () -> Unit = {
        val main = Modifier.focusRequester(first)
        when {
            !item.inLibrary && !added -> TvButton("Add to ${service.displayName}", { adding = true }, main, icon = Glyph.Plus, primary = true, height = big)
            !item.inLibrary -> TvButton("Added", {}, main, icon = Glyph.Check, height = big)
            coming != null && canPlayNow -> TvButton("Play now${coming.code}", { arriving.play(coming) }, main, icon = Glyph.Play, primary = true, height = big)
            // Not a button yet: the remote starts on the one below it.
            coming != null -> Box(Modifier.height(big).background(cs.surfaceVariant, RoundedCornerShape(10.dp)).padding(horizontal = 22.dp), contentAlignment = Alignment.Center) {
                SlimText(if (arriving.starting) "Starting" else coming.whyNot, if (isShow) 15.sp else 16.5.sp, FontWeight.SemiBold, cs.onSurfaceVariant)
            }
            playable != null -> TvButton(
                when {
                    isShow -> (if (playable.canResume) "Resume " else "Play ") + (playable.episodeLabel ?: "next")
                    playable.canResume -> "Resume from ${clock(playable.positionTicks)}"
                    else -> if (playable.played) "Play again" else "Play"
                },
                { playJellyfin(ctx, playable, resume = isShow || playable.canResume) }, main, icon = Glyph.Play, primary = true, height = big,
            )
            isShow && jf != null && nextUp.state is Load.Loading -> TvButton("Loading", {}, main, height = big)
            // Jellyfin isn't connected on this device: offer the setup.
            matches == null && !(radarr != null && item.missing) -> TvButton(if (jellyfinSignedIn) "Jellyfin settings" else "Sign in to Jellyfin", onSetupJellyfin, main, height = big)
            else -> TvButton(if (searching) "Searching" else "Search", search, main, icon = Glyph.Search, primary = true, height = big)
        }
        if (playable != null && playable.canResume) TvButton("Start over", { playJellyfin(ctx, playable, resume = false) }, icon = Glyph.Restart, height = big)
    }
    /** Search is already the main button when there is nothing to play. */
    val searchIsMain = playable == null && coming == null && !(isShow && jf != null && nextUp.state is Load.Loading) && !(matches == null && !(radarr != null && item.missing))
    /** Everything else you can do with this title, all on the page. */
    val sideButtons: @Composable () -> Unit = {
        if (item.inLibrary && item.id != null) {
            TvButton(if (monitored) "Monitored" else "Monitor", setMonitored, Modifier.onFocusChanged { waiting[1] = it.isFocused }.then(if (coming != null && !canPlayNow) Modifier.focusRequester(first) else Modifier), icon = if (monitored) Glyph.Check else Glyph.Bookmark)
            if (!searchIsMain) TvButton(if (searching) "Searching" else "Search", search, icon = Glyph.Search)
            if (radarr != null && !item.missing) TvButton(if (upgrading) "Searching" else "Upgrade", upgrade, icon = Glyph.Upgrade)
        }
        if (people.isNotEmpty()) TvButton("Actors", { sheet = TvSheet.CAST }, icon = Glyph.People)
    }
    /** Marking it as watched sits with Play on a movie, and with the other actions on a show. */
    val watchedButton: @Composable (Dp) -> Unit = { height ->
        manage?.watched?.let { TvButton("Watched", it, icon = Glyph.Eye, height = height) }
    }
    /** The row under that: looking after the title itself. Nothing is behind a menu. */
    val careButtons: @Composable () -> Unit = {
        if (manage != null) {
            TvButton("Quality", manage.quality, icon = Glyph.Film)
            TvButton("Releases", { sheet = TvSheet.RELEASES }, icon = Glyph.Download)
            if (dev.arrhub.ui.fileCount(item, service) > 0) TvButton("Files", { sheet = TvSheet.FILES }, icon = Glyph.Folder)
            TvButton("Remove", manage.remove, icon = Glyph.Trash)
        }
    }
    val buttonRow = Modifier.onFocusChanged { buttonsFocused = it.hasFocus }.onPreviewKeyEvent { if (it.type == KeyEventType.KeyDown) untouched[0] = false; false }

    Box(Modifier.fillMaxSize()) {
        if (!isShow) Row(Modifier.fillMaxSize().padding(horizontal = TvDims.edge), verticalAlignment = Alignment.CenterVertically) {
            BakedImage(item.posterUrl, 255.dp, 382.5.dp, 12.dp, item.title)
            Spacer(Modifier.width(46.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.5.dp)) {
                BigTitle(item.title, 40.sp, 46.sp)
                SlimText(metaLine(item, facts), 16.sp, FontWeight.Medium, cs.onSurfaceVariant)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    if (coming != null) TvDotLine(coming.words + " · " + dev.arrhub.api.formatBytes(coming.size), true) else status?.let { (words, good) -> TvDotLine(listOfNotNull(words, fileFact(item, service)?.first).joinToString(" · "), good) }
                    studio?.let { SlimText(it, 15.sp, FontWeight.Medium, cs.onSurfaceVariant, Modifier.weight(1f, fill = false)) }
                }
                Text(
                    item.overview?.ifBlank { null } ?: "No summary available.",
                    Modifier.padding(top = 4.dp, bottom = 8.dp).widthIn(max = 520.dp),
                    style = MaterialTheme.typography.bodyLarge.copy(fontSize = 16.sp, lineHeight = 23.5.sp), color = cs.subText,
                    maxLines = 4, overflow = TextOverflow.Ellipsis,
                )
                Column(buttonRow) {
                    Row(Modifier.fitWidth(), horizontalArrangement = Arrangement.spacedBy(14.dp)) { mainButtons(); watchedButton(big) }
                    (coming?.progress ?: playable?.progress?.takeIf { playable.canResume })?.let { SlimBar(it, Modifier.padding(top = 11.dp).width(216.dp)) }
                    noPlay?.let { SlimText(it, 14.sp, FontWeight.Medium, cs.onSurfaceVariant, Modifier.padding(top = 11.dp)) }
                    Row(Modifier.padding(top = 19.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) { sideButtons() }
                    if (manage != null) Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) { careButtons() }
                }
            }
        } else Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(top = 28.dp, bottom = 36.dp)) {
            Row(Modifier.padding(start = TvDims.edge, end = 20.dp).heightIn(min = 217.dp), verticalAlignment = Alignment.CenterVertically) {
                BakedImage(item.posterUrl, 145.dp, 217.dp, 9.dp, item.title)
                Spacer(Modifier.width(30.dp))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                    BigTitle(item.title, 36.sp, 40.5.sp)
                    SlimText(listOfNotNull(metaLine(item, facts).ifBlank { null }, studio).joinToString(" · "), 15.5.sp, FontWeight.Medium, cs.onSurfaceVariant)
                    SlimText(listOfNotNull(status?.first, coming?.words, noPlay.takeIf { coming == null && dev.arrhub.ui.Percents.of[service]?.get(item.id) == null }).joinToString(" · "), 15.5.sp, FontWeight.SemiBold)
                    Column(buttonRow.padding(top = 10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(Modifier.fitWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) { mainButtons(); sideButtons() }
                        if (manage != null) Row(Modifier.fitWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) { watchedButton(40.dp); careButtons() }
                    }
                }
            }
            if (show != null) Episodes(client, show, season, playable, matches, Modifier.padding(top = 16.dp).onFocusChanged { if (it.hasFocus) inEpisodes[0] = true }, arriving, { episode = it; sheet = TvSheet.EPISODE }) { pickedSeason = it }
            Text(
                item.overview?.ifBlank { null } ?: "No summary available.",
                Modifier.padding(start = TvDims.edge, end = TvDims.edge, top = 24.dp, bottom = 16.dp).widthIn(max = 620.dp),
                style = MaterialTheme.typography.bodyLarge.copy(fontSize = 15.sp, lineHeight = 22.5.sp), color = cs.subText,
                maxLines = 5, overflow = TextOverflow.Ellipsis,
            )
        }
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).padding(bottom = 27.dp).widthIn(max = 560.dp))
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
        TvSheet.CAST -> CastSheet(people, close)
        TvSheet.RELEASES -> dev.arrhub.ui.ReleaseChooser(client, item, show, season, close)
        TvSheet.FILES -> dev.arrhub.ui.MediaFilesDialog(client, item, close)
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

@Composable
private fun BigTitle(text: String, size: TextUnit, line: TextUnit) = Text(
    text, maxLines = 2, overflow = TextOverflow.Ellipsis,
    style = MaterialTheme.typography.displaySmall.copy(fontSize = size, lineHeight = line, fontWeight = FontWeight.Bold, letterSpacing = (-0.02).em),
)

@Composable
private fun TvDotLine(text: String, good: Boolean) = Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.5.dp)) {
    Box(Modifier.size(6.dp).background(if (good) LocalAccent.current else MaterialTheme.colorScheme.onSurfaceVariant, CircleShape))
    SlimText(text, 15.sp, FontWeight.SemiBold)
}

/** The seasons as words, how much of the current one is on disk, and its episodes; the row opens at the one you are on. */
@Composable
private fun Episodes(client: ArrClient, show: ShowEpisodes, season: Int?, next: JfItem?, matches: JellyfinMatches?, modifier: Modifier, arriving: dev.arrhub.jellyfin.ArrivingTitle, onNothingToPlay: (EpisodeRow) -> Unit, onSeason: (Int) -> Unit) {
    val cs = MaterialTheme.colorScheme
    val ctx = LocalContext.current
    if (season == null) {
        Column(modifier.padding(horizontal = TvDims.edge), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            SlimText(
                when { show.loading -> "Loading episodes"; show.error != null -> "Couldn't load episodes: ${show.error}"; else -> "No episodes listed yet." },
                13.5.sp, FontWeight.SemiBold, if (show.error != null && !show.loading) cs.error else cs.onSurfaceVariant, maxLines = 3,
            )
            if (show.error != null && !show.loading) TvButton("Try again", show.reload, height = 36.dp)
        }
        return
    }
    val rows = show.seasons.getValue(season)
    // Another season starts afresh.
    val picks = remember(season) { dev.arrhub.ui.Picks() }
    val firstCard = remember { FocusRequester() }
    if (picks.on) dev.arrhub.ui.EpisodeBulk(client, rows, picks, matches, false, show.reload)
    Column(modifier) {
        val numbers = show.seasons.keys.toList()
        // The words carry 12dp of their own on both sides, for the highlight.
        if (picks.on) dev.arrhub.ui.TvBulkRow(picks, Modifier.padding(start = TvDims.edge))
        else Row(Modifier.fillMaxWidth().padding(start = TvDims.edge - 12.dp, end = TvDims.edge), verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
            LazyRow(
                Modifier.weight(1f, fill = false), state = rememberLazyListState(initialFirstVisibleItemIndex = (numbers.indexOf(season) - 2).coerceAtLeast(0)),
            ) {
                items(numbers.size, key = { numbers[it] }) { i -> TvTab(seasonName(numbers[i]), numbers[i] == season, { onSeason(numbers[i]) }) }
            }
            SlimText(rows.onDiskText(), 15.sp, FontWeight.Medium, cs.onSurfaceVariant, Modifier.padding(start = 12.dp))
            }
            dev.arrhub.ui.TvSelectButton(picks) { firstCard.requestFocus() }
        }
        androidx.compose.runtime.key(season, next?.id) {
            val at = rows.indexOfFirst { next != null && it.jf?.id == next.id }
            val list = rememberLazyListState(initialFirstVisibleItemIndex = (at - 1).coerceAtLeast(0))
            LazyRow(
                state = list, contentPadding = PaddingValues(start = TvDims.edge, end = TvDims.edge, top = 16.dp, bottom = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(18.dp),
            ) {
                itemsIndexed(rows, key = { i, e -> e.sonarr?.id ?: e.jf?.id ?: i }) { i, e ->
                    val first by remember(list) { androidx.compose.runtime.derivedStateOf { list.firstVisibleItemIndex } }
                    EpisodeCard(e, matches, picks, arriving.episode(e.sonarr?.id), if (i == first) Modifier.focusRequester(firstCard) else Modifier) {
                        if (picks.on) picks.toggle(e.pickKey) else if (e.jf != null) playJellyfin(ctx, e.jf, resume = true) else if (e.sonarr != null) onNothingToPlay(e)
                    }
                }
            }
        }
    }
}

@Composable
private fun EpisodeCard(e: EpisodeRow, matches: JellyfinMatches?, picks: dev.arrhub.ui.Picks, coming: dev.arrhub.jellyfin.Arriving?, modifier: Modifier, onClick: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    val w = 198.dp
    FocusBox(onClick, modifier.width(w), shape = RoundedCornerShape(14.dp), clipContent = false, outset = TvDims.card) { Column {
        Box(Modifier.width(w).height(111.dp)) {
            val jf = e.jf
            BakedImage(if (jf != null && jf.hasPrimary) matches?.client?.imageUrl(jf.id, 300) else null, w, 111.dp, 9.dp, e.number?.toString().orEmpty(), big = true)
            dev.arrhub.ui.TvPickMark(picks, e.pickKey)
        }
        Spacer(Modifier.height(11.dp))
        SlimText(listOfNotNull(e.number?.toString(), e.title).joinToString(". "), 14.5.sp, FontWeight.SemiBold)
        Spacer(Modifier.height(3.dp))
        SlimText(e.jf?.leftText ?: coming?.words ?: e.line, 12.5.sp, FontWeight.Medium, if (e.missing) cs.primary else cs.onSurfaceVariant)
        e.jf?.takeIf { it.canResume }?.progress?.let { SlimBar(it, Modifier.padding(top = 6.dp)) }
    } }
}
