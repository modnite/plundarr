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
    var service by mutableStateOf<ArrService?>(null)
    var term by mutableStateOf("")
    var submitted by mutableStateOf("")
    /** Key of the result last opened; focus returns there. Plain field: only read when the page opens. */
    var openedKey: String? = null
    private var cache: Triple<ArrService, String, List<MediaItem>>? = null
    fun cached(s: ArrService, q: String) = cache?.takeIf { it.first == s && it.second == q }?.third
    fun store(s: ArrService, q: String, list: List<MediaItem>) { cache = Triple(s, q, list) }
}

private fun resultKey(m: MediaItem) = "${m.id ?: 0}:${m.title}:${m.year ?: 0}"

/** Search to add: voice first (big mic button), or type with the on-screen keyboard. */
@Composable
fun TvSearch(
    clients: Map<ArrService, ArrClient>,
    state: TvSearchState = remember { TvSearchState() },
    takeFocus: Boolean = true,
    onOpen: (ArrClient, MediaItem) -> Unit,
) {
    val service = state.service?.takeIf { it in clients } ?: clients.keys.first()
    val client = clients.getValue(service)
    val focus = LocalFocusManager.current
    val micFocus = remember { FocusRequester() }
    val restore = remember { FocusRequester() }
    val isMovies = service == ArrService.RADARR

    val voice = rememberVoiceInput(if (isMovies) "Say a movie name" else "Say a show name") { text ->
        state.term = text; state.submitted = text.trim(); state.openedKey = null; focus.clearFocus()
    }
    val pending by PendingSearch.request.collectAsState()
    LaunchedEffect(pending) {
        when (val r = pending) {
            is SearchRequest.Query -> { PendingSearch.consume(); state.term = r.text; state.submitted = r.text.trim(); state.openedKey = null }
            SearchRequest.Listen -> { PendingSearch.consume(); voice.start?.invoke() }
            null -> {}
        }
    }
    VoiceListeningDialog(voice)

    // Top and sides inside the TV-safe area (about 5% of the screen).
    Column(Modifier.fillMaxSize().padding(top = 27.dp)) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = TvDims.edge),
            horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically,
        ) {
            voice.start?.let { start -> TvButton("Speak", start, Modifier.focusRequester(micFocus), icon = Icons.Filled.Mic) }
            PillSearchField(
                value = state.term, onValueChange = { state.term = it },
                placeholder = if (isMovies) "Type a movie name" else "Type a show name",
                // Takes the room left over, so the Movies and Shows buttons always fit beside it.
                modifier = Modifier.weight(1f),
                onSearch = { state.submitted = state.term.trim(); state.openedKey = null; focus.clearFocus() },
            )
            if (clients.size > 1) {
                // The one being searched shows a tick.
                TvButton("Movies", { state.service = ArrService.RADARR; state.openedKey = null }, icon = if (isMovies) Icons.Filled.Check else Icons.Filled.Movie)
                TvButton("Shows", { state.service = ArrService.SONARR; state.openedKey = null }, icon = if (!isMovies) Icons.Filled.Check else Icons.Filled.Tv)
            }
        }
        val where = if (isMovies) "movies" else "shows"
        val submitted = state.submitted
        if (submitted.isBlank()) {
            EmptyBox("Press Speak and say a title, or type one. Searching $where.", androidx.compose.material.icons.Icons.Filled.Mic)
        } else {
            val loader = rememberLoader(client, submitted) {
                state.cached(service, submitted) ?: client.lookup(submitted).also { state.store(service, submitted, it) }
            }
            LoadContent(loader) { results ->
                if (results.isEmpty()) EmptyBox("No $where found for \"$submitted\".", androidx.compose.material.icons.Icons.Filled.SearchOff)
                else BoxWithConstraints(Modifier.fillMaxSize()) {
                    val perRow = ((maxWidth - TvDims.edge * 2 + TvDims.rowGap) / (TvDims.posterW + TvDims.rowGap)).toInt().coerceAtLeast(3)
                    val rows = results.chunked(perRow)
                    val back = state.openedKey
                    val list = androidx.compose.foundation.lazy.rememberLazyListState(
                        initialFirstVisibleItemIndex = back?.let { k -> rows.indexOfFirst { r -> r.any { resultKey(it) == k } } }?.coerceAtLeast(0) ?: 0,
                    )
                    LazyColumn(state = list, contentPadding = PaddingValues(top = 24.dp, bottom = 48.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
                        itemsIndexed(rows) { _, row ->
                            Row(Modifier.padding(horizontal = TvDims.edge), horizontalArrangement = TvRowArrangement) {
                                row.forEach { m ->
                                    val key = resultKey(m)
                                    PosterCard(
                                        m,
                                        onClick = { state.openedKey = key; onOpen(client, m) },
                                        modifier = if (key == back) Modifier.focusRequester(restore) else Modifier,
                                        badge = if (m.inLibrary) ({ TvInLibraryBadge() }) else null,
                                    )
                                }
                            }
                        }
                    }
                    // Back from a title: the remote lands on the poster that was opened.
                    LaunchedEffect(Unit) {
                        if (takeFocus && back != null) { kotlinx.coroutines.delay(80); runCatching { restore.requestFocus() } }
                    }
                }
            }
        }
    }
    // Only when opened by the remote's search button, not while browsing the menu or when coming back to a result.
    LaunchedEffect(Unit) { if (takeFocus && state.openedKey == null) runCatching { micFocus.requestFocus() } }
}

/** On a search result you already have: a pill across the bottom of the poster, so it stands apart. */
@Composable
private fun TvInLibraryBadge() {
    val cs = MaterialTheme.colorScheme
    Box(Modifier.fillMaxSize().padding(6.dp), contentAlignment = Alignment.BottomCenter) {
        Row(
            Modifier.background(cs.primary, androidx.compose.foundation.shape.CircleShape).padding(horizontal = 8.dp, vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Filled.Check, null, Modifier.size(14.dp), tint = cs.onPrimary)
            Spacer(Modifier.width(3.dp))
            Text("In library", style = MaterialTheme.typography.labelSmall, color = cs.onPrimary, maxLines = 1, softWrap = false)
        }
    }
}
