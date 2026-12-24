package dev.arrhub.tv.ui

import androidx.compose.material.icons.filled.SearchOff
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.background
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.Tv
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.font.FontWeight
import dev.arrhub.ui.Glyph
import dev.arrhub.ui.Load
import dev.arrhub.ui.SlimText
import dev.arrhub.api.ArrClient
import dev.arrhub.api.MediaItem
import dev.arrhub.auth.ArrService
import dev.arrhub.tv.PendingSearch
import dev.arrhub.tv.SearchRequest
import dev.arrhub.tv.VoiceListeningDialog
import dev.arrhub.tv.rememberVoiceInput
import dev.arrhub.ui.EmptyBox
import dev.arrhub.ui.LoadContent
import dev.arrhub.ui.PillSearchField
import dev.arrhub.ui.rememberLoader

/**
 * What the Search page was showing. Kept by TvHome, not inside TvSearch: opening a result replaces the
 * page with the details screen, and coming back must show the same results with the remote on the
 * poster that was opened (rememberSaveable alone is dropped when the page leaves the screen).
 */
class TvSearchState {
    var term by mutableStateOf("")
    var submitted by mutableStateOf("")
    /** Key of the result last opened; focus returns there. Plain field: only read when the page opens. */
    var openedKey: String? = null
    /** Picking several results to add. */
    val picks = dev.arrhub.ui.Picks()
    internal val first = FocusRequester()
    /** The first result of all, and whether the remote should still go to it: a new search has just been asked for. */
    internal val top = FocusRequester()
    internal var landing = false
    private val cache = HashMap<ArrService, Pair<String, List<MediaItem>>>()
    fun cached(s: ArrService, q: String) = cache[s]?.takeIf { it.first == q }?.second
    fun store(s: ArrService, q: String, list: List<MediaItem>) { cache[s] = q to list }
    /** After an add: the next visit asks again, so the title says it is in the library. */
    fun forget(s: ArrService) { cache.remove(s) }
    fun search(text: String) { term = text; submitted = text.trim(); openedKey = null; landing = submitted.isNotEmpty() }
}

private fun resultKey(s: ArrService, m: MediaItem) = "$s:${m.id ?: 0}:${m.title}:${m.year ?: 0}"

/**
 * Search to add, over every server at once: voice first (the Speak button), or type with the on-screen
 * keyboard. Movies and Shows each get a row, what you already have first.
 */
@Composable
fun TvSearch(
    clients: Map<ArrService, ArrClient>,
    state: TvSearchState = remember { TvSearchState() },
    takeFocus: Boolean = true,
    onOpen: (ArrClient, MediaItem) -> Unit,
) {
    val focus = LocalFocusManager.current
    val micFocus = remember { FocusRequester() }
    val restore = remember { FocusRequester() }

    val picks = state.picks
    var adding by remember { mutableStateOf<List<Pair<ArrClient, List<MediaItem>>>>(emptyList()) }
    val voice = rememberVoiceInput("Say a title") { text -> state.search(text); focus.clearFocus() }
    val pending by PendingSearch.request.collectAsState()
    LaunchedEffect(pending) {
        when (val r = pending) {
            is SearchRequest.Query -> { PendingSearch.consume(); state.search(r.text) }
            SearchRequest.Listen -> { PendingSearch.consume(); voice.start?.invoke() }
            null -> {}
        }
    }
    VoiceListeningDialog(voice)

    // The page title and the search pill are in the top row above.
    Column(Modifier.fillMaxSize().padding(top = 11.dp)) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = TvDims.edge),
            horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
        ) {
            voice.start?.let { start -> TvButton("Speak", start, Modifier.focusRequester(micFocus), icon = Glyph.Mic) }
            PillSearchField(
                value = state.term, onValueChange = { state.term = it }, placeholder = "Type a title",
                modifier = Modifier.weight(1f),
                onSearch = { state.search(state.term); focus.clearFocus() },
            )
            if (!picks.on && picks.there.size > 1) dev.arrhub.ui.TvSelectButton(picks) { state.first.requestFocus() }
        }
        val submitted = state.submitted
        if (submitted.isBlank()) {
            EmptyBox("Press Speak and say a title, or type one.", Glyph.Mic)
            return@Column
        }
        val found = clients.map { (service, client) ->
            androidx.compose.runtime.key(service) {
                val l = rememberLoader(client, submitted) { state.cached(service, submitted) ?: client.lookup(submitted).also { state.store(service, submitted, it) } }
                Triple(client, l.state) { l.reload() }
            }
        }
        // What can be picked: everything found that isn't in the library yet.
        val free = found.flatMap { (c, st, _) -> (st as? Load.Ok)?.value.orEmpty().filter { !it.inLibrary }.map { c to it } }
        val chosen = free.filter { (c, m) -> resultKey(c.service, m) in picks }
        androidx.compose.runtime.SideEffect {
            val keys = free.map { (c, m) -> resultKey(c.service, m) as Any }
            if (picks.there != keys) picks.there = keys
            if (picks.on) picks.actions = listOf(dev.arrhub.ui.BulkAction(Glyph.Plus, if (chosen.isEmpty()) "Add" else "Add ${chosen.size}") {
                adding = chosen.groupBy({ it.first }, { it.second }).toList(); picks.stop()
            })
        }
        val firstFree = free.firstOrNull()?.let { (c, m) -> resultKey(c.service, m) }
        val topKey = found.firstNotNullOfOrNull { (c, st, _) -> (st as? Load.Ok)?.value?.sortedBy { !it.inLibrary }?.firstOrNull()?.let { resultKey(c.service, it) } }
        val answered = found.none { it.second is Load.Loading }
        // A new search ends on what it found, not up in the tabs where the closed keyboard leaves the remote.
        LaunchedEffect(submitted, answered) {
            if (answered && state.landing && topKey != null) { state.landing = false; kotlinx.coroutines.delay(80); runCatching { state.top.requestFocus() } }
        }
        dev.arrhub.ui.AddManyDialogs(adding, { adding = adding.drop(1) }) { c -> state.forget(c.service); found.firstOrNull { it.first == c }?.third?.invoke() }
        when {
            found.all { it.second is Load.Loading } -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { androidx.compose.material3.CircularProgressIndicator() }
            found.all { (it.second as? Load.Ok)?.value?.isEmpty() == true } -> EmptyBox("Nothing found for \"$submitted\".", Glyph.Search)
            else -> Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(top = 18.dp, bottom = 36.dp)) {
                found.forEach { (client, st, reload) ->
                    if ((st as? Load.Ok)?.value?.isEmpty() == true) return@forEach
                    RowTitle(if (client.service == ArrService.RADARR) "Movies" else "Shows")
                    when (st) {
                        Load.Loading -> SlimText("Searching", 13.5.sp, FontWeight.Medium, MaterialTheme.colorScheme.onSurfaceVariant, Modifier.padding(horizontal = TvDims.edge, vertical = 12.dp))
                        is Load.Failed -> Row(Modifier.padding(horizontal = TvDims.edge, vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                            SlimText("Can't search ${client.service.displayName}: ${st.message}", 13.5.sp, FontWeight.Medium, modifier = Modifier.weight(1f, fill = false), maxLines = 2)
                            TvButton("Try again", reload, height = 36.dp)
                        }
                        is Load.Ok -> Results(client, st.value, state, restore, firstFree, topKey, onOpen)
                    }
                }
                // Back from a title: the remote lands on the poster that was opened.
                LaunchedEffect(Unit) {
                    if (takeFocus && state.openedKey != null) { kotlinx.coroutines.delay(80); runCatching { restore.requestFocus() } }
                }
            }
        }
    }
    // Only when opened by the remote's search button, not while browsing the menu or when coming back to a result.
    LaunchedEffect(Unit) { if (takeFocus && state.openedKey == null) runCatching { micFocus.requestFocus() } }
}

@Composable
private fun Results(client: ArrClient, found: List<MediaItem>, state: TvSearchState, restore: FocusRequester, firstFree: String?, topKey: String?, onOpen: (ArrClient, MediaItem) -> Unit) {
    val picks = state.picks
    val results = remember(found) { found.sortedBy { !it.inLibrary } }
    val back = state.openedKey
    val at = remember(results) { results.indexOfFirst { resultKey(client.service, it) == back } }
    LazyRow(
        state = rememberLazyListState(initialFirstVisibleItemIndex = (at - 1).coerceAtLeast(0)),
        contentPadding = PaddingValues(start = TvDims.edge, end = TvDims.edge, top = 9.dp, bottom = 21.dp),
        horizontalArrangement = Arrangement.spacedBy(TvDims.rowGap),
    ) {
        items(results) { m ->
            val key = resultKey(client.service, m)
            PosterCard(
                m, onClick = { if (picks.on) { if (!m.inLibrary) picks.toggle(key) } else { state.openedKey = key; onOpen(client, m) } },
                modifier = (if (key == back) Modifier.focusRequester(restore) else Modifier).then(if (key == firstFree) Modifier.focusRequester(state.first) else Modifier)
                    .then(if (key == topKey) Modifier.focusRequester(state.top) else Modifier),
                badge = if (m.inLibrary) null else ({ dev.arrhub.ui.TvPickMark(picks, key) }),
                status = listOfNotNull(m.year?.takeIf { it > 0 }?.toString(), if (m.inLibrary) "In library" else "Add").joinToString(" · "),
                highlight = m.inLibrary,
            )
        }
    }
}
