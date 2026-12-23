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

private enum class TvSheet { MORE, CAST, SEASON }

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

    val buttons: @Composable () -> Unit = {
        Row(Modifier.onFocusChanged { buttonsFocused = it.hasFocus }.onPreviewKeyEvent { if (it.type == KeyEventType.KeyDown) untouched[0] = false; false }, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            val main = Modifier.focusRequester(first)
            when {
                !item.inLibrary && !added -> TvButton("Add to ${service.displayName}", { adding = true }, main, icon = Glyph.Plus, primary = true)
                !item.inLibrary -> TvButton("Added", {}, main, icon = Glyph.Check)
                playable != null -> TvButton(
                    when {
                        isShow -> (if (playable.canResume) "Resume " else "Play ") + (playable.episodeLabel ?: "next")
                        playable.canResume -> "Resume ${clock(playable.positionTicks)}"
                        else -> if (playable.played) "Play again" else "Play"
                    },
                    { playJellyfin(ctx, playable, resume = isShow || playable.canResume) }, main, icon = Glyph.Play, primary = true,
                )
                isShow && jf != null && nextUp.state is Load.Loading -> TvButton("Loading", {}, main)
                // Jellyfin isn't connected on this device: offer the setup.
                matches == null && !(radarr != null && item.missing) -> TvButton(if (jellyfinSignedIn) "Jellyfin settings" else "Sign in to Jellyfin", onSetupJellyfin, main)
                else -> TvButton(if (searching) "Searching" else "Search", search, main, icon = Glyph.Search, primary = true)
            }
            if (item.inLibrary && item.id != null) {
                if (low != null) TvButton(if (upgrading) "Searching" else "Upgrade", upgrade)
                if (isShow && season != null && show != null) TvButton(seasonName(season), { sheet = TvSheet.SEASON }, icon = Glyph.ChevronDown)
                if (radarr != null && item.missing) TvButton(if (monitored) "Monitored" else "Monitor", setMonitored, icon = if (monitored) Glyph.Check else Glyph.Bookmark)
                else TvButton("More", { sheet = TvSheet.MORE }, icon = Glyph.MoreHorizontal)
            }
        }
    }
    val factsRow: @Composable () -> Unit = {
        Facts(
            listOfNotNull(
                fileFact(item, service)?.let { Triple(if (radarr != null) "File" else "Files", it.first, null) },
                if (people.isNotEmpty()) Triple("Cast", castLine(people)) { sheet = TvSheet.CAST } else null,
                facts.studioOrNetwork?.takeIf { it.isNotBlank() }?.let { Triple(if (radarr != null) "Studio" else "Network", it, null) },
            ),
        )
    }

    Box(Modifier.fillMaxSize()) {
        if (!isShow) Row(Modifier.fillMaxSize().padding(horizontal = TvDims.edge), verticalAlignment = Alignment.CenterVertically) {
            BakedImage(item.posterUrl, 255.dp, 382.5.dp, 12.dp, item.title)
            Spacer(Modifier.width(54.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.5.dp)) {
                BigTitle(item.title, 42.sp, 48.sp)
                SlimText(metaLine(item, facts), 15.sp, FontWeight.Medium, cs.onSurfaceVariant)
                status?.let { (words, good) -> TvDotLine(words, good) }
                Text(
                    item.overview?.ifBlank { null } ?: "No summary available.",
                    Modifier.padding(top = 7.5.dp, bottom = 10.5.dp).widthIn(max = 465.dp),
                    style = MaterialTheme.typography.bodyLarge.copy(fontSize = 15.sp, lineHeight = 22.5.sp), color = cs.subText,
                    maxLines = 4, overflow = TextOverflow.Ellipsis,
                )
                buttons()
                playable?.progress?.takeIf { playable.canResume }?.let { SlimBar(it, Modifier.padding(top = 1.5.dp).width(157.5.dp), 3.dp) }
                noPlay?.let { SlimText(it, 12.75.sp, FontWeight.Medium, cs.onSurfaceVariant) }
                // Under the bar or the note the line has room already; straight under the buttons it needs its own.
                Box(Modifier.padding(top = if (playable?.canResume == true || noPlay != null) 0.dp else 12.dp)) { factsRow() }
            }
        } else Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(top = 48.dp, bottom = 36.dp)) {
            Row(Modifier.padding(horizontal = TvDims.edge).heightIn(min = 193.5.dp), verticalAlignment = Alignment.CenterVertically) {
                BakedImage(item.posterUrl, 129.dp, 193.5.dp, 9.dp, item.title)
                Spacer(Modifier.width(30.dp))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                    BigTitle(item.title, 36.sp, 40.5.sp)
                    SlimText(metaLine(item, facts), 14.25.sp, FontWeight.Medium, cs.onSurfaceVariant)
                    SlimText(listOfNotNull(status?.first, noPlay).joinToString(" · "), 14.25.sp, FontWeight.SemiBold)
                    Box(Modifier.padding(top = 10.5.dp)) { buttons() }
                }
            }
            if (show != null) Episodes(show, season, playable, matches, Modifier.padding(top = 33.dp))
            Text(
                item.overview?.ifBlank { null } ?: "No summary available.",
                Modifier.padding(start = TvDims.edge, end = TvDims.edge, top = 24.dp, bottom = 16.dp).widthIn(max = 620.dp),
                style = MaterialTheme.typography.bodyLarge.copy(fontSize = 15.sp, lineHeight = 22.5.sp), color = cs.subText,
                maxLines = 5, overflow = TextOverflow.Ellipsis,
            )
            Box(Modifier.padding(horizontal = TvDims.edge)) { factsRow() }
        }
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).padding(bottom = 27.dp).widthIn(max = 560.dp))
    }

    // The main button can change once Jellyfin answers (Loading, then Play), which drops focus with the old
    // button. Put it back on the new one; also retry in case the first request came too early.
    LaunchedEffect(playable?.id, matches != null, nextUp.state is Load.Loading) {
        repeat(3) { attempt ->
            delay(if (attempt == 0) 80 else 300)
            if ((!buttonsFocused || untouched[0]) && sheet == null) runCatching { first.requestFocus() }
        }
    }

    when (sheet) {
        TvSheet.MORE -> AppSheet({ if (sheet == TvSheet.MORE) sheet = null }, item.title) { s ->
            val rows = buildList<@Composable (Boolean) -> Unit> {
                if (playable != null && (playable.canResume || isShow)) add { d ->
                    SlimRow(if (isShow) "Play ${playable.episodeLabel ?: "it"} from the start" else "Restart", { s.close { playJellyfin(ctx, playable, resume = false) } }, glyph = Glyph.Restart, height = 60.dp, divider = d)
                }
                add { d -> SlimSwitchRow("Monitored", monitored, { setMonitored() }, glyph = Glyph.Bookmark, height = 60.dp, divider = d) }
                add { d -> SlimRow(if (searching) "Searching" else "Search", { s.close(search) }, glyph = Glyph.Search, height = 60.dp, divider = d, enabled = !searching) }
                // A cam copy has its own Upgrade button on the page.
                if (radarr != null && low == null && !item.missing) add { d -> SlimRow(if (upgrading) "Looking for an upgrade" else "Upgrade", { s.close(upgrade) }, glyph = Glyph.Upgrade, height = 60.dp, divider = d, enabled = !upgrading) }
            }
            rows.forEachIndexed { i, row -> row(i < rows.lastIndex) }
        }
        TvSheet.CAST -> CastSheet(people) { sheet = null }
        TvSheet.SEASON -> if (show != null) {
            val numbers = show.seasons.keys.toList()
            PickSheet("Season", numbers.map(::seasonName), numbers.indexOf(season), { sheet = null }, numbers.map { show.seasons.getValue(it).onDiskText() }) { pickedSeason = numbers[it] }
        }
        null -> {}
    }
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

/** File, Cast and Studio side by side under a hairline. Cast opens the list with photos and roles. */
@Composable
private fun Facts(facts: List<Triple<String, String, (() -> Unit)?>>) {
    if (facts.isEmpty()) return
    val cs = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth()) {
        HorizontalDivider(thickness = 1.dp, color = cs.outlineVariant)
        Row(Modifier.padding(top = 13.5.dp), horizontalArrangement = Arrangement.spacedBy(42.dp)) {
            facts.forEach { (name, value, open) ->
                val words: @Composable () -> Unit = {
                    Column(verticalArrangement = Arrangement.spacedBy(4.5.dp)) {
                        SlimText(name, 12.sp, FontWeight.Medium, cs.onSurfaceVariant)
                        SlimText(value, 14.25.sp, FontWeight.SemiBold)
                    }
                }
                // The names can be long: they give way first.
                val box = if (open != null) Modifier.weight(1f, fill = false) else Modifier.widthIn(max = 200.dp)
                if (open != null) FocusBox(open, box, shape = RoundedCornerShape(6.dp), clipContent = false) { words() }
                else Box(box) { words() }
            }
        }
    }
}

/** "Season 2 · 7 of 8 on disk" and its episodes; the row opens at the one you are on. */
@Composable
private fun Episodes(show: ShowEpisodes, season: Int?, next: JfItem?, matches: JellyfinMatches?, modifier: Modifier) {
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
    Column(modifier) {
        TvLabel("${seasonName(season)} · ${rows.onDiskText()}", Modifier.padding(start = TvDims.edge))
        androidx.compose.runtime.key(season, next?.id) {
            val at = rows.indexOfFirst { next != null && it.jf?.id == next.id }
            val list = rememberLazyListState(initialFirstVisibleItemIndex = (at - 1).coerceAtLeast(0))
            LazyRow(
                state = list, contentPadding = PaddingValues(start = TvDims.edge, end = TvDims.edge, top = 11.dp, bottom = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(18.dp),
            ) {
                itemsIndexed(rows, key = { i, e -> e.sonarr?.id ?: e.jf?.id ?: i }) { _, e -> EpisodeCard(e, matches) { e.jf?.let { playJellyfin(ctx, it, resume = true) } } }
            }
        }
    }
}

@Composable
private fun EpisodeCard(e: EpisodeRow, matches: JellyfinMatches?, onClick: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    val w = 202.5.dp
    Column(Modifier.width(w)) {
        FocusBox(onClick, Modifier.width(w).height(114.dp), shape = RoundedCornerShape(9.dp), clipContent = false) {
            val jf = e.jf
            BakedImage(if (jf != null && jf.hasPrimary) matches?.client?.imageUrl(jf.id, 300) else null, w, 114.dp, 9.dp, e.number?.toString().orEmpty(), big = true)
        }
        Spacer(Modifier.height(11.dp))
        SlimText(listOfNotNull(e.number?.toString(), e.title).joinToString(". "), 13.5.sp, FontWeight.SemiBold)
        Spacer(Modifier.height(3.dp))
        SlimText(e.jf?.leftText ?: e.line, 11.25.sp, FontWeight.Medium, if (e.missing) cs.primary else cs.onSurfaceVariant)
        e.jf?.takeIf { it.canResume }?.progress?.let { SlimBar(it, Modifier.padding(top = 6.dp), 3.dp) }
    }
}
