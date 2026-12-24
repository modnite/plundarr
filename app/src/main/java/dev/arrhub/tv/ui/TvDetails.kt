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
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import dev.arrhub.api.ArrClient
import dev.arrhub.api.MediaItem
import dev.arrhub.api.RadarrClient
import dev.arrhub.api.describe
import dev.arrhub.api.facts
import dev.arrhub.api.lowQuality
import dev.arrhub.api.upgrade
import dev.arrhub.auth.ArrService
import dev.arrhub.jellyfin.JellyfinMatches
import dev.arrhub.jellyfin.JfItem
import dev.arrhub.jellyfin.clock
import dev.arrhub.jellyfin.leftText
import dev.arrhub.jellyfin.playJellyfin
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

private enum class TvSheet { CAST }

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
    var monitored by remember(item.id) { mutableStateOf(item.monitored) }
    var searching by remember(item.id) { mutableStateOf(false) }
    var upgrading by remember(item.id) { mutableStateOf(false) }
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val cast = rememberLoader(client, item.raw) { client.cast(item) }
    val people = (cast.state as? Load.Ok)?.value.orEmpty()

    // What Play plays: the movie itself, or the show's half-watched or next episode.
    val nextUp = rememberLoader(jf?.id, matches) { if (isShow && jf != null) matches?.episodeFor(jf) else null }
    val playable: JfItem? = if (isShow) (nextUp.state as? Load.Ok<JfItem?>)?.value else jf
    val show = if (isShow) rememberShowEpisodes(client, item.id!!, matches, jf) else null
    var pickedSeason by androidx.compose.runtime.saveable.rememberSaveable(item.id) { mutableStateOf<Int?>(null) }
    val season = show?.let { s -> pickedSeason?.takeIf { it in s.seasons } ?: s.start(playable?.season) }

    val search: () -> Unit = {
        if (!searching) {
            searching = true
            scope.launch {
                val msg = try {
                    if (client.searchNow(item) != null) "Search started. It shows in Activity if a release is found." else "Couldn't start a search."
                } catch (e: Exception) { "Couldn't start a search: ${e.message ?: "unknown error"}" }
                searching = false
                snackbar.showSnackbar(msg)
            }
        }
    }
    val setMonitored: () -> Unit = {
        val want = !monitored
        monitored = want
        scope.launch {
            val msg = try {
                client.setMonitored(item, want)
                if (want) "Monitoring on." else "Monitoring off."
            } catch (e: Exception) { monitored = !want; "Couldn't change monitoring: ${e.message ?: "unknown error"}" }
            snackbar.showSnackbar(msg)
        }
    }
    val upgrade: () -> Unit = {
        if (!upgrading && radarr != null) {
            upgrading = true
            scope.launch {
                val msg = try { radarr.upgrade(item).describe(item.title) }
                catch (e: Exception) { "Couldn't search for an upgrade: ${e.message ?: "unknown error"}" }
                upgrading = false
                snackbar.showSnackbar(msg)
            }
        }
    }

    val first = remember { FocusRequester() }
    var buttonsFocused by remember { mutableStateOf(false) }
    val untouched = remember { booleanArrayOf(true) } // no key pressed on this page yet
    val inEpisodes = remember { booleanArrayOf(false) }
    // The one line that says where this title stands; the dot takes the accent when there is something to watch.
    val status: Pair<String, Boolean>? = if (low != null) "This copy is a $low." to true else statusWords(item, service, monitored, null)
    /** Why there is no Play button, when that isn't obvious. */
    val noPlay = when {
        !item.inLibrary || playable != null || (radarr != null && item.missing) -> null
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
    val searchIsMain = playable == null && !(isShow && jf != null && nextUp.state is Load.Loading) && !(matches == null && !(radarr != null && item.missing))
    /** Everything else you can do with this title, all on the page. */
    val sideButtons: @Composable () -> Unit = {
        if (item.inLibrary && item.id != null) {
            TvButton(if (monitored) "Monitored" else "Monitor", setMonitored, icon = if (monitored) Glyph.Check else Glyph.Bookmark)
            if (!searchIsMain) TvButton(if (searching) "Searching" else "Search", search, icon = Glyph.Search)
            if (radarr != null && !item.missing) TvButton(if (upgrading) "Searching" else "Upgrade", upgrade, icon = Glyph.Upgrade)
        }
        if (people.isNotEmpty()) TvButton("Actors", { sheet = TvSheet.CAST }, icon = Glyph.People)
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
                    status?.let { (words, good) -> TvDotLine(listOfNotNull(words, fileFact(item, service)?.first).joinToString(" · "), good) }
                    studio?.let { SlimText(it, 15.sp, FontWeight.Medium, cs.onSurfaceVariant, Modifier.weight(1f, fill = false)) }
                }
                Text(
                    item.overview?.ifBlank { null } ?: "No summary available.",
                    Modifier.padding(top = 4.dp, bottom = 8.dp).widthIn(max = 520.dp),
                    style = MaterialTheme.typography.bodyLarge.copy(fontSize = 16.sp, lineHeight = 23.5.sp), color = cs.subText,
                    maxLines = 4, overflow = TextOverflow.Ellipsis,
                )
                Column(buttonRow) {
                    Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) { mainButtons() }
                    playable?.progress?.takeIf { playable.canResume }?.let { SlimBar(it, Modifier.padding(top = 11.dp).width(216.dp)) }
                    noPlay?.let { SlimText(it, 14.sp, FontWeight.Medium, cs.onSurfaceVariant, Modifier.padding(top = 11.dp)) }
                    Row(Modifier.padding(top = 19.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) { sideButtons() }
                }
            }
        } else Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(top = 40.dp, bottom = 36.dp)) {
            Row(Modifier.padding(start = TvDims.edge, end = 20.dp).heightIn(min = 193.5.dp), verticalAlignment = Alignment.CenterVertically) {
                BakedImage(item.posterUrl, 129.dp, 193.5.dp, 9.dp, item.title)
                Spacer(Modifier.width(30.dp))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                    BigTitle(item.title, 36.sp, 40.5.sp)
                    SlimText(listOfNotNull(metaLine(item, facts).ifBlank { null }, studio).joinToString(" · "), 15.5.sp, FontWeight.Medium, cs.onSurfaceVariant)
                    SlimText(listOfNotNull(status?.first, fileFact(item, service)?.first, noPlay).joinToString(" · "), 15.5.sp, FontWeight.SemiBold)
                    Row(buttonRow.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) { mainButtons(); sideButtons() }
                }
            }
            if (show != null) Episodes(client, show, season, playable, matches, Modifier.padding(top = 22.dp).onFocusChanged { if (it.hasFocus) inEpisodes[0] = true }) { pickedSeason = it }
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
    LaunchedEffect(playable?.id, matches != null, nextUp.state is Load.Loading) {
        repeat(3) { attempt ->
            delay(if (attempt == 0) 80 else 300)
            // Not once the remote has been among the episodes: marking some as watched reloads them, and it stays there.
            if ((!buttonsFocused && !inEpisodes[0] || untouched[0]) && sheet == null) runCatching { first.requestFocus() }
        }
    }

    if (sheet == TvSheet.CAST) CastSheet(people) { sheet = null }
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
private fun Episodes(client: ArrClient, show: ShowEpisodes, season: Int?, next: JfItem?, matches: JellyfinMatches?, modifier: Modifier, onSeason: (Int) -> Unit) {
    val cs = MaterialTheme.colorScheme
    val ctx = LocalContext.current
    if (season == null) {
        SlimText(
            when { show.loading -> "Loading episodes"; show.error != null -> "Couldn't load episodes: ${show.error}"; else -> "No episodes listed yet." },
            13.5.sp, FontWeight.SemiBold, if (show.error != null && !show.loading) cs.error else cs.onSurfaceVariant, modifier.padding(horizontal = TvDims.edge), maxLines = 3,
        )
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
                    EpisodeCard(e, matches, picks, if (i == first) Modifier.focusRequester(firstCard) else Modifier) {
                        if (picks.on) picks.toggle(e.pickKey) else e.jf?.let { playJellyfin(ctx, it, resume = true) }
                    }
                }
            }
        }
    }
}

@Composable
private fun EpisodeCard(e: EpisodeRow, matches: JellyfinMatches?, picks: dev.arrhub.ui.Picks, modifier: Modifier, onClick: () -> Unit) {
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
        SlimText(e.jf?.leftText ?: e.line, 12.5.sp, FontWeight.Medium, if (e.missing) cs.primary else cs.onSurfaceVariant)
        e.jf?.takeIf { it.canResume }?.progress?.let { SlimBar(it, Modifier.padding(top = 6.dp)) }
    } }
}
