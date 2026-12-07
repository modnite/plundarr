package dev.arrhub.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil3.compose.AsyncImage
import dev.arrhub.api.ArrClient
import dev.arrhub.api.CastMember
import dev.arrhub.api.MediaItem
import dev.arrhub.api.facts
import kotlinx.coroutines.launch
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

/**
 * Expanded card for a movie or show: big artwork, full summary, facts and cast.
 * Closes with the X or by tapping anywhere outside the card.
 */
@Composable
fun MediaDetailsDialog(
    client: ArrClient,
    item: MediaItem,
    onDismiss: () -> Unit,
    action: Pair<String, () -> Unit>? = null,
    /** Library items only: open the files list / remove from the library. */
    onFiles: (() -> Unit)? = null,
    onDelete: (() -> Unit)? = null,
) {
    val facts = remember(item) { item.facts() }
    val cast = rememberLoader(client, item.raw) { client.cast(item) }
    val jf = dev.arrhub.jellyfin.rememberJellyfinMatches()?.forItem(client.service, item)

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        // Full-screen scrim: a tap outside the card closes it.
        Box(
            Modifier.fillMaxSize().clickable(
                interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onDismiss,
            ),
            contentAlignment = Alignment.Center,
        ) {
            Card(
                Modifier.padding(16.dp).widthIn(max = 560.dp).fillMaxWidth().heightIn(max = 720.dp)
                    // Swallow taps on the card itself so they don't close it.
                    .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {},
            ) {
                Box {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        Header(item, facts.fanartUrl)
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            val meta = listOfNotNull(
                                facts.runtimeMinutes?.let { if (it >= 60) "${it / 60}h ${it % 60}m" else "${it}m" },
                                facts.certification,
                                facts.studioOrNetwork,
                                facts.extra,
                            )
                            if (meta.isNotEmpty() || facts.rating != null) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    facts.rating?.let {
                                        Icon(Icons.Filled.Star, null, Modifier.size(16.dp), tint = Color(0xFFFFC230))
                                        Text("%.1f".format(it), style = MaterialTheme.typography.labelLarge)
                                    }
                                    Text(meta.joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                            if (facts.genres.isNotEmpty()) {
                                Text(facts.genres.take(5).joinToString(" · "), style = MaterialTheme.typography.labelMedium, color = client.service.accent())
                            }
                            if (item.inLibrary && item.status.isNotBlank()) {
                                Text(item.status, style = MaterialTheme.typography.bodySmall)
                            }
                            if (jf != null) dev.arrhub.jellyfin.JellyfinPlaySection(client.service, item, jf)
                            Text(item.overview?.ifBlank { null } ?: "No summary available.", style = MaterialTheme.typography.bodyMedium)

                            when (val s = cast.state) {
                                is Load.Ok -> if (s.value.isNotEmpty()) CastRow(s.value)
                                Load.Loading -> Text("Loading cast…", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                is Load.Failed -> {}
                            }
                            action?.let { (label, onClick) ->
                                Button(onClick = onClick, modifier = Modifier.fillMaxWidth(), contentPadding = ButtonPadding) { ButtonLabel(label) }
                            }
                            if (item.inLibrary && item.id != null) SearchNowButton(client, item)
                            if (onFiles != null || onDelete != null) {
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    if (onFiles != null) androidx.compose.material3.FilledTonalButton(
                                        onClick = onFiles, modifier = Modifier.weight(1f), contentPadding = ButtonPadding,
                                    ) { ButtonLabel("Files") }
                                    if (onDelete != null) androidx.compose.material3.OutlinedButton(
                                        onClick = onDelete, modifier = Modifier.weight(1f), contentPadding = ButtonPadding,
                                        colors = androidx.compose.material3.ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                                        border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.6f)),
                                    ) { ButtonLabel("Remove") }
                                }
                            }
                        }
                    }
                    FilledTonalIconButton(onClick = onDismiss, modifier = Modifier.align(Alignment.TopEnd).padding(8.dp)) {
                        Icon(Icons.Filled.Close, "Close")
                    }
                }
            }
        }
    }
}

/** Starts a server search for this movie, or a series' missing episodes, and says when it's been queued. */
@Composable
private fun SearchNowButton(client: ArrClient, item: MediaItem) {
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var state by androidx.compose.runtime.remember(item.id) { androidx.compose.runtime.mutableStateOf<String?>(null) }
    var busy by androidx.compose.runtime.remember(item.id) { androidx.compose.runtime.mutableStateOf(false) }
    val label = if (client.service == dev.arrhub.auth.ArrService.SONARR) "Search missing" else "Search"
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        androidx.compose.material3.FilledTonalButton(
            onClick = {
                busy = true
                scope.launch {
                    state = try {
                        if (client.searchNow(item) != null) "Search started. It shows in the Queue if a release is found." else "Couldn't start a search."
                    } catch (e: Exception) { "Couldn't start a search: ${e.message ?: "unknown error"}" }
                    busy = false
                }
            },
            enabled = !busy, modifier = Modifier.fillMaxWidth(), contentPadding = ButtonPadding,
        ) { ButtonLabel(if (busy) "Searching…" else label) }
        state?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
}

@Composable
private fun Header(item: MediaItem, fanartUrl: String?) {
    Box(Modifier.fillMaxWidth()) {
        if (fanartUrl != null) {
            AsyncImage(
                model = fanartUrl, contentDescription = null, contentScale = ContentScale.Crop,
                modifier = Modifier.matchParentSize(),
            )
            Box(
                Modifier.matchParentSize().background(
                    Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.15f), MaterialTheme.colorScheme.surfaceContainerHighest)),
                ),
            )
        }
        Row(Modifier.padding(16.dp).padding(top = 40.dp), verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Box(
                Modifier.width(120.dp).heightIn(min = 180.dp).clip(RoundedCornerShape(10.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant),
            ) {
                if (item.posterUrl != null) {
                    AsyncImage(
                        model = item.posterUrl, contentDescription = null, contentScale = ContentScale.Crop,
                        modifier = Modifier.width(120.dp).heightIn(min = 180.dp).matchParentSize(),
                    )
                }
            }
            Column(Modifier.weight(1f)) {
                Text(item.title, style = MaterialTheme.typography.headlineSmall, maxLines = 3, overflow = TextOverflow.Ellipsis)
                item.year?.let { Text("$it", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
        }
    }
}

@Composable
private fun CastRow(cast: List<CastMember>) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("Cast", style = MaterialTheme.typography.titleSmall)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            items(cast) { c ->
                Column(Modifier.width(76.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(
                        Modifier.size(64.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceVariant),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (c.photoUrl != null) {
                            AsyncImage(model = c.photoUrl, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.matchParentSize())
                        } else {
                            Icon(Icons.Filled.Person, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    Text(c.name, style = MaterialTheme.typography.labelSmall, maxLines = 2, textAlign = TextAlign.Center, overflow = TextOverflow.Ellipsis)
                    c.character?.let {
                        Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, textAlign = TextAlign.Center, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}
