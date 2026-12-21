package dev.arrhub.jellyfin

import dev.arrhub.ui.DropdownMenuItem
import dev.arrhub.ui.softTap
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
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
    e.done -> sizeText(e.bytes.takeIf { it > 0 } ?: e.info.sizeBytes ?: 0) + " · Downloaded"
    e.failed -> "Download failed"
    e.waitingFor and Requirements.NETWORK_UNMETERED != 0 -> "Waiting for Wi-Fi"
    e.waitingFor != 0 -> "Waiting for a connection"
    e.percent != null && e.percent > 0f -> "Downloading ${e.percent.toInt()}%"
    else -> "Waiting to download"
}

/**
 * Download button for a movie or episode (phone only). Opens a small menu: the original file or a smaller copy,
 * with their sizes; once started it shows progress, and then lets you remove the download.
 */
@Composable
fun DownloadButton(
    client: JellyfinClient, jf: JfItem, size: Dp = 48.dp, plain: Boolean = false,
    /** Told when the menu opens and closes (the player keeps its controls up meanwhile). */
    onOpenChange: (Boolean) -> Unit = {},
) {
    val userId = rememberOfflineUser() ?: return
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val entries by Offline.entries.collectAsState()
    val entry = entries[jf.id]?.takeIf { it.info.userId == userId }
    var open by remember { mutableStateOf(false) }
    var choices by remember { mutableStateOf<List<DownloadChoice>?>(null) }
    var problem by remember { mutableStateOf<String?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(open) { onOpenChange(open) }

    val accent = playerAccent
    val icon: @Composable () -> Unit = {
        when {
            entry == null -> Icon(dev.arrhub.ui.Glyph.Downloads, "Download", Modifier.size(22.dp))
            entry.done -> Icon(dev.arrhub.ui.Glyph.Downloaded, "Downloaded", Modifier.size(22.dp), tint = accent)
            entry.failed -> Icon(dev.arrhub.ui.Glyph.Warning, "Download failed", Modifier.size(22.dp), tint = MaterialTheme.colorScheme.error)
            else -> Box(contentAlignment = Alignment.Center) {
                val p = entry.percent
                if (p != null && p > 0f) CircularProgressIndicator(progress = { p / 100f }, Modifier.size(size * 0.62f), color = accent, strokeWidth = 2.5.dp)
                else CircularProgressIndicator(Modifier.size(size * 0.62f), color = accent, strokeWidth = 2.5.dp)
                Icon(dev.arrhub.ui.Glyph.Downloads, "Downloading", Modifier.size(14.dp))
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
        else dev.arrhub.ui.RoundIconButton(dev.arrhub.ui.Glyph.Downloads, "Download", onClick = onClick, size = size, content = icon)
        DropdownMenu(
            expanded = open, onDismissRequest = { open = false },
            shape = androidx.compose.foundation.shape.RoundedCornerShape(14.dp), containerColor = MaterialTheme.colorScheme.surfaceContainer,
            tonalElevation = 0.dp, shadowElevation = 0.dp, border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        ) {
            when {
                entry != null -> {
                    DropdownMenuItem(text = { Text(statusLine(entry)) }, onClick = {}, enabled = false)
                    DropdownMenuItem(
                        text = { Text(if (entry.done || entry.failed) "Remove download" else "Cancel download") },
                        leadingIcon = { Icon(dev.arrhub.ui.Glyph.Trash, null) },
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
    val config by AppGraph.jellyfinStore.config.collectAsState(initial = null)
    val scope = rememberCoroutineScope()
    val cs = MaterialTheme.colorScheme
    Column(Modifier.fillMaxSize()) {
        dev.arrhub.ui.BackHeader("Downloads", onBack)
        val used = list.sumOf { it.bytes }
        LazyColumn(
            Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 16.dp),
        ) {
            item {
                Text(
                    "Saved on this phone to watch without a connection. Using ${sizeText(used)}, ${sizeText(Offline.freeBytes())} free.",
                    style = MaterialTheme.typography.bodyLarge.copy(fontSize = 15.sp, lineHeight = 22.sp), color = cs.onSurfaceVariant,
                    modifier = Modifier.padding(bottom = 12.dp),
                )
            }
            if (list.isEmpty()) item {
                Text(
                    "Nothing downloaded yet. Use the download button next to Play on a movie or episode.",
                    style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 12.dp),
                )
            }
            itemsIndexed(list, key = { _, it -> it.info.itemId }) { i, e -> DownloadRow(e, onDelete = { confirm = e }, divider = i < list.lastIndex) }
        }
        config?.let { c ->
            Row(
                Modifier.navigationBarsPadding().padding(horizontal = 20.dp, vertical = 12.dp).fillMaxWidth().height(56.dp)
                    .softTap(Modifier.toggleable(value = c.downloadWifiOnly, role = androidx.compose.ui.semantics.Role.Switch) { on ->
                        val next = c.copy(downloadWifiOnly = on)
                        scope.launch { AppGraph.jellyfinStore.save(next) }
                        Offline.applyRequirements(ctx, next)
                    }),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Download on Wi-Fi only", style = MaterialTheme.typography.bodyLarge.copy(fontSize = 16.sp, fontWeight = FontWeight.Medium), modifier = Modifier.weight(1f))
                dev.arrhub.ui.AppSwitch(checked = c.downloadWifiOnly, onCheckedChange = null)
            }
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
private fun DownloadRow(e: OfflineEntry, onDelete: () -> Unit, divider: Boolean) {
    val ctx = LocalContext.current
    val info = e.info
    val cs = MaterialTheme.colorScheme
    Column {
        Row(
            Modifier.fillMaxWidth().softTap(Modifier.clickable(enabled = e.done) { JellyfinPlayerActivity.start(ctx, info.itemId) }).padding(vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val shape = RoundedCornerShape(8.dp)
            Box(Modifier.width(44.dp).aspectRatio(2f / 3f).clip(shape).background(cs.surfaceContainer)) {
                AsyncImage(
                    model = Offline.posterFile(info.itemId), contentDescription = null,
                    contentScale = ContentScale.Crop, modifier = Modifier.matchParentSize(),
                )
                val run = info.runTimeTicks ?: 0L
                if (e.done && run > 0 && info.positionTicks > 0) {
                    Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(3.dp).background(Color.Black.copy(alpha = 0.5f))) {
                        Box(Modifier.fillMaxHeight().fillMaxWidth((info.positionTicks.toFloat() / run).coerceIn(0f, 1f)).background(playerAccent))
                    }
                }
            }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(
                    if (info.isEpisode) listOfNotNull(info.seriesName ?: info.name, info.episodeLabel).joinToString(" ") else info.name,
                    style = MaterialTheme.typography.bodyLarge.copy(fontSize = 16.sp, fontWeight = FontWeight.SemiBold), maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                Text(
                    (if (info.converted) "Smaller · " else "Original · ") + statusLine(e),
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp, fontWeight = FontWeight.Medium),
                    color = if (e.failed) cs.error else cs.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                if (e.active) {
                    Spacer(Modifier.height(3.dp))
                    val p = e.percent
                    if (p != null && p > 0f) dev.arrhub.ui.ThinProgress(p / 100f, dev.arrhub.ui.LocalAccent.current, height = 4.dp)
                    else dev.arrhub.ui.ProgressBar(Modifier.fillMaxWidth(), color = dev.arrhub.ui.LocalAccent.current)
                }
            }
            // Removing stays one tap away, quieter than in the old list.
            IconButton(onClick = onDelete) { Icon(dev.arrhub.ui.Glyph.Close, if (e.done) "Delete download" else "Cancel download", Modifier.size(18.dp), tint = cs.onSurfaceVariant) }
        }
        if (divider) HorizontalDivider(thickness = 1.dp, color = cs.outlineVariant)
    }
}
