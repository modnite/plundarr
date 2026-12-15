package dev.arrhub.ui

import androidx.compose.material.icons.filled.SearchOff
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Search
import dev.arrhub.ui.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import dev.arrhub.ui.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.arrhub.api.AddOptions
import dev.arrhub.api.ArrClient
import dev.arrhub.api.RadarrClient
import dev.arrhub.api.addWithCollection
import dev.arrhub.api.obj
import dev.arrhub.api.str
import dev.arrhub.api.MediaItem
import dev.arrhub.api.QualityProfile
import dev.arrhub.api.RootFolder
import dev.arrhub.tv.PendingSearch
import dev.arrhub.tv.SearchRequest
import dev.arrhub.tv.VoiceListeningDialog
import dev.arrhub.tv.rememberVoiceInput
import kotlinx.coroutines.launch

@Composable
fun SearchScreen(
    client: ArrClient,
    /** Phone: the bottom bar, given the search field to put in it (the field then lives there, not on top). */
    bottomBar: (@Composable (field: @Composable (Modifier) -> Unit) -> Unit)? = null,
) {
    var term by rememberSaveable(client.service) { mutableStateOf("") }
    var submitted by rememberSaveable(client.service) { mutableStateOf("") }
    val added = remember(client) { mutableStateListOf<String>() }
    var adding by remember(client) { mutableStateOf<MediaItem?>(null) }
    var details by remember(client) { mutableStateOf<MediaItem?>(null) }
    val snackbar = remember { SnackbarHostState() }
    val focus = LocalFocusManager.current
    val isMovies = client.service.name == "RADARR"
    // Results are refreshed after an add, so movies added with a collection get ticked straight away.
    val results = rememberLoader(client, submitted) { if (submitted.isBlank()) emptyList() else client.lookup(submitted) }

    // Voice search: the mic in the field, the TV remote's search button, or "search Plundarr for …".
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
    val mic: (@Composable () -> Unit)? = voice.start?.let { start ->
        @Composable { IconButton(onClick = start) { Icon(dev.arrhub.ui.Glyph.Mic, "Voice search", tint = MaterialTheme.colorScheme.onSurfaceVariant) } }
    }

    val fieldFocus = remember { androidx.compose.ui.focus.FocusRequester() }
    // Opened from the bar's field: straight to the keyboard (not when it opened to listen, or to show results).
    LaunchedEffect(Unit) {
        if (bottomBar != null && term.isEmpty() && pending == null) runCatching { fieldFocus.requestFocus() }
    }
    val resultList: @Composable () -> Unit = {
        SnackbarHost(snackbar)
        if (submitted.isBlank()) {
            EmptyBox("Search by name. Results come from the server's own lookup (TMDb for movies, TheTVDB for shows).", dev.arrhub.ui.Glyph.Search)
        } else {
            LoadContent(results) { list ->
                if (list.isEmpty()) EmptyBox("No results for \"$submitted\".", dev.arrhub.ui.Glyph.Search)
                else LazyColumn(contentPadding = androidx.compose.foundation.layout.PaddingValues(vertical = 8.dp)) {
                    itemsIndexed(list) { _, item ->
                        val already = item.inLibrary || item.title + item.year in added
                        MediaRow(item, onClick = { details = item }, onPosterClick = { details = item }, compact = true) {
                            if (already) {
                                InLibraryPill()
                            } else {
                                Button(onClick = { adding = item }, contentPadding = ButtonPadding, shape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp)) { ButtonLabel("Add") }
                            }
                        }
                    }
                }
            }
        }
    }

    if (bottomBar != null) {
        // imePadding keeps the bar (and the field being typed in) above the keyboard.
        Column(Modifier.imePadding()) {
            Column(Modifier.weight(1f)) { resultList() }
            bottomBar { m ->
                BarSearchField(
                    term, { term = it }, m,
                    placeholder = if (isMovies) "Search for a movie" else "Search for a show",
                    onSearch = { submitted = term.trim(); focus.clearFocus() },
                    onMic = voice.start, focusRequester = fieldFocus,
                )
            }
        }
    } else Column {
        PillSearchField(
            value = term, onValueChange = { term = it },
            placeholder = if (isMovies) "Search for a movie" else "Search for a show",
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            onSearch = { submitted = term.trim(); focus.clearFocus() },
            trailing = mic,
        )
        resultList()
    }

    details?.let { item ->
        val already = item.inLibrary || item.title + item.year in added
        MediaDetailsDialog(
            client = client,
            item = item,
            onDismiss = { details = null },
            action = if (already) null else ("Add" to { details = null; adding = item }),
        )
    }

    adding?.let { item ->
        val scope = rememberCoroutineScope()
        val radarr = client as? RadarrClient
        val collection = item.raw.obj("collection")
        val collectionTitle = collection?.let { it.str("title") ?: it.str("name") }
        var withCollection by remember(item) { mutableStateOf(false) }
        AddOptionsDialog(
            client = client,
            title = "Add ${item.title}",
            subtitle = listOfNotNull(if (isMovies) "Movie" else "Show", item.year?.takeIf { it > 0 }?.toString()).joinToString(" · "),
            extra = if (radarr != null && collectionTitle != null) {
                { dev.arrhub.ui.SwitchLine("Also add the rest of $collectionTitle", withCollection, { withCollection = it }) }
            } else null,
            onDismiss = { adding = null },
            onConfirm = { opts ->
                if (radarr != null && withCollection) radarr.addWithCollection(item, opts)
                else { client.add(item, opts); "Added ${item.title}" }
            },
            onDone = { message ->
                added += item.title + item.year
                adding = null
                results.reload()
                scope.launch { snackbar.showSnackbar(message) }
            },
        )
    }
}

/** Marks a search result you already have, so it stands apart from the ones you can add: plain grey text. */
@Composable
fun InLibraryPill(modifier: Modifier = Modifier) {
    Text(
        "In library", modifier = modifier.padding(horizontal = 4.dp), maxLines = 1, softWrap = false,
        style = MaterialTheme.typography.labelLarge.copy(fontSize = 13.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}
