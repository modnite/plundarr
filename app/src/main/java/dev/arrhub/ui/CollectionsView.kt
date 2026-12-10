package dev.arrhub.ui

import androidx.compose.material.icons.filled.CollectionsBookmark
import androidx.compose.material.icons.filled.SearchOff
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import dev.arrhub.api.MovieCollection
import dev.arrhub.api.RadarrClient
import dev.arrhub.api.addMissing
import dev.arrhub.api.collections
import dev.arrhub.api.setCollectionMonitored
import kotlinx.coroutines.launch

/** Radarr collections: see what's missing, add the rest, or let Radarr follow the collection. */
@Composable
fun CollectionsView(client: RadarrClient, query: String) {
    val loader = rememberLoader(client) { client.collections() }
    var open by remember { mutableStateOf<MovieCollection?>(null) }
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    Column {
        SnackbarHost(snackbar)
        LoadContent(loader) { all ->
            val shown = all.filter { query.isBlank() || it.title.contains(query, true) }
            if (shown.isEmpty()) {
                EmptyBox(if (all.isEmpty()) "No collections yet. Radarr lists a collection once a movie from it is in your library (Radarr v4.3 or newer)." else "No matches.", if (all.isEmpty()) androidx.compose.material.icons.Icons.Filled.CollectionsBookmark else androidx.compose.material.icons.Icons.Filled.SearchOff)
            } else {
                LazyColumn {
                    items(shown, key = { it.id }) { c ->
                        Row(
                            Modifier.fillMaxWidth().clickable { open = c }.padding(horizontal = 16.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(Modifier.size(width = 56.dp, height = 84.dp).clip(RoundedCornerShape(6.dp)).background(MaterialTheme.colorScheme.surfaceVariant)) {
                                c.posterUrl?.let { AsyncImage(it, null, contentScale = ContentScale.Crop, modifier = Modifier.matchParentSize()) }
                            }
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(c.title, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                Text(
                                    "${c.have} of ${c.movies.size} in library" + if (c.monitored) " · Followed" else "",
                                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                if (c.movies.isNotEmpty()) {
                                    ProgressBar(progress = { c.have.toFloat() / c.movies.size }, modifier = Modifier.fillMaxWidth())
                                }
                            }
                        }
                        HorizontalDivider()
                    }
                }
            }
        }
    }

    open?.let { c ->
        CollectionDialog(
            client, c,
            onDismiss = { open = null },
            onChanged = { msg -> open = null; loader.reload(); scope.launch { snackbar.showSnackbar(msg) } },
        )
    }
}

@Composable
internal fun CollectionDialog(client: RadarrClient, c: MovieCollection, onDismiss: () -> Unit, onChanged: (String) -> Unit) {
    var addingMissing by remember { mutableStateOf(false) }
    var following by remember { mutableStateOf(false) }   // asking for options before turning "follow" on
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(c.title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                c.overview?.takeIf { it.isNotBlank() }?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, maxLines = 4, overflow = TextOverflow.Ellipsis)
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Follow collection", style = MaterialTheme.typography.bodyMedium)
                        Text("Radarr adds new movies in it automatically", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    dev.arrhub.ui.AppSwitch(
                        checked = c.monitored, enabled = !busy,
                        onCheckedChange = { on ->
                            if (on) following = true
                            else {
                                busy = true
                                scope.launch {
                                    runCatching { client.setCollectionMonitored(c, false, null) }
                                        .onSuccess { onChanged("Stopped following ${c.title}") }
                                        .onFailure { error = it.message; busy = false }
                                }
                            }
                        },
                    )
                }
                LazyColumn(Modifier.heightIn(max = 320.dp)) {
                    items(c.movies, key = { it.tmdbId }) { m ->
                        Row(Modifier.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Icon(
                                if (m.inLibrary) Icons.Filled.CheckCircle else Icons.Filled.RadioButtonUnchecked, null,
                                tint = if (m.inLibrary) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(titleWithYear(m.title, m.year), style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        // Nothing missing: just Close (the list above already shows everything ticked).
        confirmButton = {
            if (c.missing.isNotEmpty()) {
                Button(onClick = { addingMissing = true }, enabled = !busy, contentPadding = ButtonPadding) { ButtonLabel("Add ${c.missing.size} missing") }
            } else {
                TextButton(onClick = onDismiss, contentPadding = TextButtonPadding) { ButtonLabel("Close") }
            }
        },
        dismissButton = if (c.missing.isNotEmpty()) ({ TextButton(onClick = onDismiss, contentPadding = TextButtonPadding) { ButtonLabel("Close") } }) else null,
    )

    if (addingMissing) {
        AddOptionsDialog(
            client = client,
            title = "Add ${c.missing.size} from ${c.title}",
            confirmLabel = "Add ${c.missing.size}",
            onDismiss = { addingMissing = false },
            onConfirm = { opts ->
                val (n, failed) = client.addMissing(c, opts)
                "Added $n from ${c.title}" + if (failed.isNotEmpty()) " · ${failed.size} failed: ${failed.take(3).joinToString()}" else ""
            },
            onDone = { addingMissing = false; onChanged(it) },
        )
    }
    if (following) {
        AddOptionsDialog(
            client = client,
            title = "Follow ${c.title}",
            confirmLabel = "Follow",
            onDismiss = { following = false },
            onConfirm = { opts -> client.setCollectionMonitored(c, true, opts); "Following ${c.title}" },
            onDone = { following = false; onChanged(it) },
        )
    }
}
