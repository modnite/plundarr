package dev.arrhub.ui

import androidx.compose.material.icons.filled.SearchOff
import androidx.compose.foundation.clickable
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
import androidx.compose.material3.AlertDialog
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
import androidx.compose.material3.TextButton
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
fun SearchScreen(client: ArrClient) {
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
        @Composable { IconButton(onClick = start) { Icon(Icons.Filled.Mic, "Voice search", tint = MaterialTheme.colorScheme.onSurfaceVariant) } }
    }

    Column {
        PillSearchField(
            value = term, onValueChange = { term = it },
            placeholder = if (isMovies) "Search for a movie" else "Search for a show",
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            onSearch = { submitted = term.trim(); focus.clearFocus() },
            trailing = mic,
        )
        SnackbarHost(snackbar)
        if (submitted.isBlank()) {
            EmptyBox("Search by name. Results come from the server's own lookup (TMDb for movies, TheTVDB for shows).", androidx.compose.material.icons.Icons.Filled.Search)
        } else {
            LoadContent(results) { list ->
                if (list.isEmpty()) EmptyBox("No results for \"$submitted\".", androidx.compose.material.icons.Icons.Filled.SearchOff)
                else LazyColumn {
                    itemsIndexed(list) { _, item ->
                        val already = item.inLibrary || item.title + item.year in added
                        MediaRow(item, onClick = { details = item }, onPosterClick = { details = item }) {
                            if (already) {
                                InLibraryPill()
                            } else {
                                IconButton(onClick = { adding = item }) { Icon(Icons.Filled.Add, "Add") }
                            }
                        }
                        HorizontalDivider()
                    }
                }
            }
        }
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
            extra = if (radarr != null && collectionTitle != null) {
                { CheckRow("Also add the rest of $collectionTitle", withCollection) { withCollection = it } }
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

/** Marks a search result you already have, so it stands apart from the ones you can add. */
@Composable
fun InLibraryPill(modifier: Modifier = Modifier) {
    val cs = MaterialTheme.colorScheme
    androidx.compose.foundation.layout.Row(
        modifier.background(cs.primaryContainer, androidx.compose.foundation.shape.CircleShape).padding(start = 8.dp, end = 10.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Filled.CheckCircle, null, Modifier.size(16.dp), tint = cs.onPrimaryContainer)
        androidx.compose.foundation.layout.Spacer(Modifier.width(4.dp))
        Text("In library", style = MaterialTheme.typography.labelMedium, color = cs.onPrimaryContainer, maxLines = 1, softWrap = false)
    }
}
