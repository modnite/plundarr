package dev.arrhub.jellyfin

import dev.arrhub.ui.TextButton

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.DownloadDone
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.*
import dev.arrhub.ui.AlertDialog
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.media3.exoplayer.scheduler.Requirements
import coil3.compose.AsyncImage
import dev.arrhub.AppGraph
import dev.arrhub.ui.ButtonLabel
import dev.arrhub.ui.TextButtonPadding
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** Offline downloads are offered here: a phone, signed in to Jellyfin as a user. */
@Composable
fun rememberOfflineUser(): String? {
    val ctx = LocalContext.current
    if (dev.arrhub.tv.LocalIsTv.current || !remember { Offline.supported(ctx) }) return null
    val config by AppGraph.jellyfinStore.config.collectAsState(initial = null)
    LaunchedEffect(Unit) { Offline.init(ctx) }
    return config?.takeIf { Offline.allowed(it) }?.userId
}

/** This user's downloads, newest first. */
@Composable
fun rememberOfflineEntries(userId: String?): List<OfflineEntry> {
    val all by Offline.entries.collectAsState()
    return remember(all, userId) {
        if (userId == null) emptyList() else all.values.filter { it.info.userId == userId }.sortedByDescending { it.info.addedAt }
    }
}

private fun statusLine(e: OfflineEntry): String = when {
    e.done -> sizeText(e.bytes.takeIf { it > 0 } ?: e.info.sizeBytes ?: 0) + if (e.info.converted) " · smaller copy" else ""
    e.failed -> "Download failed"
    e.waitingFor and Requirements.NETWORK_UNMETERED != 0 -> "Waiting for Wi-Fi"
    e.waitingFor != 0 -> "Waiting for a connection"
    e.percent != null && e.percent > 0f -> "Downloading ${e.percent.toInt()}%" +
        (e.info.sizeBytes?.let { " of ${sizeText(it)}" } ?: "")
    else -> "Waiting to download"
}

/**
 * Download button for a movie or episode (phone only). Opens a small menu: the original file or a smaller copy,
 * with their sizes; once started it shows progress, and then lets you remove the download.
 */
@Composable
fun DownloadButton(client: JellyfinClient, jf: JfItem, size: Dp = 48.dp, plain: Boolean = false) {
    val userId = rememberOfflineUser() ?: return
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val entries by Offline.entries.collectAsState()
    val entry = entries[jf.id]?.takeIf { it.info.userId == userId }
    var open by remember { mutableStateOf(false) }
    var choices by remember { mutableStateOf<List<DownloadChoice>?>(null) }
    var problem by remember { mutableStateOf<String?>(null) }
    var message by remember { mutableStateOf<String?>(null) }

    val accent = playerAccent
    val icon: @Composable () -> Unit = {
        when {
            entry == null -> Icon(Icons.Filled.FileDownload, "Download", Modifier.size(22.dp))
            entry.done -> Icon(Icons.Filled.DownloadDone, "Downloaded", Modifier.size(22.dp), tint = accent)
            entry.failed -> Icon(Icons.Filled.ErrorOutline, "Download failed", Modifier.size(22.dp), tint = MaterialTheme.colorScheme.error)
            else -> Box(contentAlignment = Alignment.Center) {
                val p = entry.percent
                if (p != null && p > 0f) CircularProgressIndicator(progress = { p / 100f }, Modifier.size(size * 0.62f), color = accent, strokeWidth = 2.5.dp)
                else CircularProgressIndicator(Modifier.size(size * 0.62f), color = accent, strokeWidth = 2.5.dp)
                Icon(Icons.Filled.FileDownload, "Downloading", Modifier.size(14.dp))
            }
        }
    }
    val onClick = {
        open = true; problem = null
        if (entry == null) {
            choices = null
            scope.launch {
                try {
                    choices = Offline.choices(client, userId, jf)
                } catch (e: CancellationException) { throw e } catch (e: Exception) {
                    problem = e.message ?: "Couldn't reach Jellyfin."
                }
            }
        }
    }
    Box {
        if (plain) IconButton(onClick = onClick, Modifier.size(size)) { icon() }
        else dev.arrhub.ui.RoundIconButton(Icons.Filled.FileDownload, "Download", onClick = onClick, size = size, content = icon)
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            when {
                entry != null -> {
                    DropdownMenuItem(text = { Text(statusLine(entry)) }, onClick = {}, enabled = false)
                    DropdownMenuItem(
                        text = { Text(if (entry.done || entry.failed) "Remove download" else "Cancel download") },
                        leadingIcon = { Icon(Icons.Filled.DeleteOutline, null) },
                        onClick = { open = false; Offline.remove(ctx, jf.id) },
                    )
                }
                problem != null -> DropdownMenuItem(text = { Text(problem!!) }, onClick = {}, enabled = false)
                choices == null -> DropdownMenuItem(text = { Text("Checking sizes…") }, onClick = {}, enabled = false)
                else -> choices!!.forEach { c ->
                    val label = (if (c.converted) "Smaller" else "Original") +
                        when {
                            !c.playable -> " · won't play here"
                            c.sizeBytes != null -> (if (c.converted) " · about " else " · ") + sizeText(c.sizeBytes)
                            else -> ""
                        }
                    DropdownMenuItem(
                        text = { Text(label, maxLines = 1) },
                        enabled = c.playable,
                        onClick = {
                            open = false
                            scope.launch {
                                message = try {
                                    Offline.start(ctx, client, jf, c)
                                    "Downloading " + (jf.episodeLabel?.let { "$it " } ?: "") + jf.name
                                } catch (e: CancellationException) { throw e } catch (e: Exception) {
                                    e.message ?: "Couldn't start the download."
                                }
                            }
                        },
                    )
                }
            }
        }
    }
    LaunchedEffect(message) {
        message?.let { android.widget.Toast.makeText(ctx, it, android.widget.Toast.LENGTH_SHORT).show(); message = null }
    }
}

/** Everything downloaded on this phone: play it offline, follow progress, or delete it. */
@Composable
fun DownloadsScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val userId = rememberOfflineUser()
    val list = rememberOfflineEntries(userId)
    LaunchedEffect(Unit) {
        Offline.manager(ctx)
        Offline.reload()
        // Resume points from offline viewing go to Jellyfin when it can be reached.
        AppGraph.jellyfinStore.current()?.takeIf { Offline.allowed(it) }?.let { runCatching { Offline.syncPending(JellyfinClient(it)) } }
    }
    var confirm by remember { mutableStateOf<OfflineEntry?>(null) }
    Column(Modifier.fillMaxSize()) {
        dev.arrhub.ui.BackHeader("Downloads", onBack)
        val used = list.sumOf { it.bytes }
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item {
                Text(
                    "Using ${sizeText(used)} · ${sizeText(Offline.freeBytes())} free",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (list.isEmpty()) item {
                Text(
                    "Nothing downloaded yet. Use the download button next to Play on a movie or episode.",
                    style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 24.dp),
                )
            }
            items(list, key = { it.info.itemId }) { e -> DownloadRow(e, onDelete = { confirm = e }) }
        }
    }
    confirm?.let { e ->
        AlertDialog(
            onDismissRequest = { confirm = null },
            title = { Text(if (e.done) "Delete download?" else "Cancel download?") },
            text = { Text("${DownloadNotices.title(e.info)} is removed from this phone. It stays in Jellyfin.") },
            confirmButton = {
                TextButton(onClick = { Offline.remove(ctx, e.info.itemId); confirm = null }, contentPadding = TextButtonPadding) {
                    ButtonLabel("Delete", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { confirm = null }, contentPadding = TextButtonPadding) { ButtonLabel("Keep") } },
        )
    }
}

@Composable
private fun DownloadRow(e: OfflineEntry, onDelete: () -> Unit) {
    val ctx = LocalContext.current
    val info = e.info
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
            .clickable(enabled = e.done) { JellyfinPlayerActivity.start(ctx, info.itemId) },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val shape = RoundedCornerShape(10.dp)
        val thumb = if (info.isEpisode) Modifier.width(112.dp).aspectRatio(16f / 9f) else Modifier.width(56.dp).aspectRatio(2f / 3f)
        Box(thumb.clip(shape).background(MaterialTheme.colorScheme.surfaceVariant)) {
            AsyncImage(
                model = Offline.posterFile(info.itemId), contentDescription = null,
                contentScale = ContentScale.Crop, modifier = Modifier.matchParentSize(),
            )
            if (e.done) Icon(Icons.Filled.PlayArrow, null, Modifier.align(Alignment.Center).size(26.dp), tint = Color.White)
            val run = info.runTimeTicks ?: 0L
            if (e.done && run > 0 && info.positionTicks > 0) {
                Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(3.dp).background(Color.Black.copy(alpha = 0.5f))) {
                    Box(Modifier.fillMaxHeight().fillMaxWidth((info.positionTicks.toFloat() / run).coerceIn(0f, 1f)).background(playerAccent))
                }
            }
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                if (info.isEpisode) info.seriesName ?: info.name else info.name,
                style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            val second = if (info.isEpisode) listOfNotNull(info.episodeLabel, info.name).joinToString(" · ") else info.year?.toString()
            second?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Text(
                statusLine(e), style = MaterialTheme.typography.bodySmall,
                color = if (e.failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (e.active) {
                Spacer(Modifier.height(4.dp))
                val p = e.percent
                if (p != null && p > 0f) dev.arrhub.ui.ThinProgress(p / 100f, playerAccent)
                else dev.arrhub.ui.ProgressBar(Modifier.fillMaxWidth(), color = playerAccent)
            }
        }
        IconButton(onClick = onDelete) { Icon(Icons.Filled.DeleteOutline, if (e.done) "Delete download" else "Cancel download") }
    }
}
