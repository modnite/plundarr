package dev.arrhub.tv.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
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
import androidx.compose.runtime.saveable.rememberSaveable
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

/** Search to add: voice first (big mic button), or type with the on-screen keyboard. */
@Composable
fun TvSearch(clients: Map<ArrService, ArrClient>, takeFocus: Boolean = true, onOpen: (ArrClient, MediaItem) -> Unit) {
    var serviceName by rememberSaveable { mutableStateOf(clients.keys.first().name) }
    val service = ArrService.valueOf(serviceName).takeIf { it in clients } ?: clients.keys.first()
    val client = clients.getValue(service)
    var term by rememberSaveable { mutableStateOf("") }
    var submitted by rememberSaveable { mutableStateOf("") }
    val focus = LocalFocusManager.current
    val micFocus = remember { FocusRequester() }
    val isMovies = service == ArrService.RADARR

    val voice = rememberVoiceInput(if (isMovies) "Say a movie name" else "Say a show name") { text ->
        term = text; submitted = text.trim(); focus.clearFocus()
    }
    val pending by PendingSearch.request.collectAsState()
    LaunchedEffect(pending) {
        when (val r = pending) {
            is SearchRequest.Query -> { PendingSearch.consume(); term = r.text; submitted = r.text.trim() }
            SearchRequest.Listen -> { PendingSearch.consume(); voice.start?.invoke() }
            null -> {}
        }
    }
    VoiceListeningDialog(voice)

    Column(Modifier.fillMaxSize().padding(top = 28.dp)) {
        Row(
            Modifier.padding(horizontal = TvDims.edge),
            horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically,
        ) {
            voice.start?.let { start -> TvButton("Speak", start, Modifier.focusRequester(micFocus), icon = Icons.Filled.Mic) }
            PillSearchField(
                value = term, onValueChange = { term = it },
                placeholder = if (isMovies) "Type a movie name" else "Type a show name",
                modifier = Modifier.width(420.dp),
                onSearch = { submitted = term.trim(); focus.clearFocus() },
            )
            if (clients.size > 1) {
                // The one being searched shows a tick.
                TvButton("Movies", { serviceName = ArrService.RADARR.name }, icon = if (isMovies) Icons.Filled.Check else Icons.Filled.Movie)
                TvButton("Shows", { serviceName = ArrService.SONARR.name }, icon = if (!isMovies) Icons.Filled.Check else Icons.Filled.Tv)
            }
        }
        val where = if (isMovies) "movies" else "shows"
        if (submitted.isBlank()) {
            EmptyBox("Press Speak and say a title, or type one. Searching $where.")
        } else {
            val loader = rememberLoader(client, submitted) { client.lookup(submitted) }
            LoadContent(loader) { results ->
                if (results.isEmpty()) EmptyBox("No $where found for \"$submitted\".")
                else BoxWithConstraints(Modifier.fillMaxSize()) {
                    val perRow = ((maxWidth - TvDims.edge * 2 + TvDims.rowGap) / (TvDims.posterW + TvDims.rowGap)).toInt().coerceAtLeast(3)
                    LazyColumn(contentPadding = PaddingValues(top = 24.dp, bottom = 48.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
                        itemsIndexed(results.chunked(perRow)) { _, row ->
                            Row(Modifier.padding(horizontal = TvDims.edge), horizontalArrangement = TvRowArrangement) {
                                row.forEach { m -> PosterCard(m, onClick = { onOpen(client, m) }) }
                            }
                        }
                    }
                }
            }
        }
    }
    // Only when opened by the remote's search button or coming back from a title, not while browsing the menu.
    LaunchedEffect(Unit) { if (takeFocus) runCatching { micFocus.requestFocus() } }
}
