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
import dev.arrhub.ui.DangerLabel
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

/** This title's download on this phone, or null. */
@Composable
fun rememberOfflineEntry(itemId: String): OfflineEntry? {
    val userId = rememberOfflineUser() ?: return null
    val entries by Offline.entries.collectAsState()
    return entries[itemId]?.takeIf { it.info.userId == userId }
}

/** The download button's words: "Download", "Downloading 41%", "Downloaded". */
fun downloadLabel(e: OfflineEntry?): String = when {
    e == null -> "Download"
    e.done -> "Downloaded"
    e.failed -> "Download failed"
    else -> statusLine(e)
}

/** The same for the half-width button on a details page, short enough to fit there; the sheet it opens says the rest. */
fun downloadLabelShort(e: OfflineEntry?): String = when {
    e == null -> "Download"
    e.done -> "Downloaded"
    e.failed -> "Failed"
    e.waitingFor != 0 -> "Waiting"
    e.percent != null && e.percent > 0f -> "${e.percent.toInt()}%"
    else -> "Waiting"
}

/** One thing that can be done about a download: start the original or a smaller copy, cancel it, remove it. */
class DownloadLine(val title: String, val sub: String?, val run: (() -> Unit)?)

/**
 * The choices for [jf]: Original and Smaller with their sizes, or Cancel / Remove once it is on the phone.
 * The details pages show them in a sheet, the player in its side panel.
 */
@Composable
fun rememberDownloadLines(client: JellyfinClient, jf: JfItem): List<DownloadLine> {
    val userId = rememberOfflineUser() ?: return listOf(DownloadLine("Downloads need a Jellyfin sign-in", "Sign in with a user in Settings, Servers.", null))
    val ctx = LocalContext.current.applicationContext
    val entry = rememberOfflineEntry(jf.id)
    val choices = dev.arrhub.ui.rememberLoader(jf.id, entry == null) { if (entry == null) Offline.choices(client, userId, jf) else emptyList() }
    if (entry != null) return listOf(
        DownloadLine(if (entry.done || entry.failed) "Remove download" else "Cancel download", statusLine(entry)) { Offline.remove(ctx, jf.id) },
    )
    return when (val st = choices.state) {
        dev.arrhub.ui.Load.Loading -> listOf(DownloadLine("Checking sizes", null, null))
        is dev.arrhub.ui.Load.Failed -> listOf(DownloadLine("Can't reach Jellyfin", st.message, null))
        is dev.arrhub.ui.Load.Ok -> st.value.map { c ->
            DownloadLine(
                if (c.converted) "Smaller" else "Original",
                when {
                    !c.playable -> "Won't play on this phone"
                    c.sizeBytes != null -> (if (c.converted) "About " else "") + sizeText(c.sizeBytes)
                    else -> null
                },
                if (!c.playable) null else ({
                    AppScope.launch {
                        val message = try {
                            Offline.start(ctx, client, jf, c)
                            "Downloading " + (jf.episodeLabel?.let { "$it " } ?: "") + jf.name
                        } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { e.message ?: "Couldn't start the download." }
                        android.widget.Toast.makeText(ctx, message, android.widget.Toast.LENGTH_SHORT).show()
                    }
                }),
            )
        }
    }
}

/** The download choices for a movie or an episode, from the bottom of a details page. */
@Composable
fun DownloadSheet(client: JellyfinClient, jf: JfItem, onDismiss: () -> Unit) {
    val lines = rememberDownloadLines(client, jf)
    dev.arrhub.ui.AppSheet(onDismiss, if (jf.isEpisode) listOfNotNull(jf.seriesName, jf.episodeLabel).joinToString(" ") else jf.name) { sheet ->
        lines.forEachIndexed { i, l ->
            dev.arrhub.ui.SlimRow(
                l.title, l.run?.let { run -> { sheet.close(run) } }, enabled = l.run != null, sub = l.sub, divider = i < lines.lastIndex,
                glyph = if (l.title.endsWith("download")) dev.arrhub.ui.Glyph.Trash else dev.arrhub.ui.Glyph.Download,
            )
        }
    }
}

/** Activity's Downloads tab: everything saved on this phone. Play it offline, follow progress, or delete it. */
@Composable
fun DownloadsScreen() {
    val ctx = LocalContext.current
    val userId = rememberOfflineUser()
    val list = rememberOfflineEntries(userId)
    LaunchedEffect(Unit) {
        Offline.manager(ctx)
        Offline.reload()
        // Resume points from offline viewing go to Jellyfin when it can be reached.
        AppGraph.jellyfinStore.current()?.takeIf { Offline.allowed(it) }?.let { runCatching { Offline.syncPending(JellyfinClient(it)) } }
    }
    var confirm by remember { mutableStateOf<List<OfflineEntry>?>(null) }
    val picks = remember { dev.arrhub.ui.Picks() }
    androidx.activity.compose.BackHandler(enabled = picks.on) { picks.stop() }
    val config by AppGraph.jellyfinStore.config.collectAsState(initial = null)
    val scope = rememberCoroutineScope()
    val cs = MaterialTheme.colorScheme
    Column(Modifier.fillMaxSize()) {
        val used = list.sumOf { it.bytes }
        val free = Offline.freeBytes()
        // Downloading first, then newest first.
        val rows = list.sortedBy { !it.active }
        val chosen = rows.filter { it.info.itemId in picks }
        val delete = dev.arrhub.ui.BulkAction(dev.arrhub.ui.Glyph.Trash, "Delete") { confirm = chosen }
        androidx.compose.runtime.SideEffect { if (picks.on) { picks.there = rows.map { it.info.itemId }; picks.actions = listOf(delete) } }
        if (picks.on) dev.arrhub.ui.PickHeader(picks, Modifier.padding(start = 10.dp, end = 10.dp, top = 14.dp))
        LazyColumn(
            Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 18.dp, bottom = 24.dp),
        ) {
            item(key = "space") {
                Column(Modifier.padding(bottom = 14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row {
                        dev.arrhub.ui.SlimText(sizeText(used) + " used", 14.sp, FontWeight.SemiBold, modifier = Modifier.weight(1f))
                        dev.arrhub.ui.SlimText(sizeText(free) + " free", 14.sp, FontWeight.Medium, cs.onSurfaceVariant)
                    }
                    dev.arrhub.ui.SlimBar(if (used + free > 0) used.toFloat() / (used + free) else 0f)
                }
            }
            config?.let { c ->
                item(key = "wifi") {
                    dev.arrhub.ui.SlimSwitchRow("Download on Wi-Fi only", c.downloadWifiOnly, { on ->
                        val next = c.copy(downloadWifiOnly = on)
                        scope.launch { AppGraph.jellyfinStore.save(next) }
                        Offline.applyRequirements(ctx, next)
                    }, glyph = dev.arrhub.ui.Glyph.Wifi)
                }
            }
            if (rows.isEmpty()) item(key = "none") {
                Text(
                    "Nothing downloaded yet. Use Download on a movie or an episode to watch it without a connection.",
                    style = MaterialTheme.typography.bodyLarge.copy(fontSize = 15.sp, lineHeight = 22.sp), color = cs.onSurfaceVariant,
                    modifier = Modifier.padding(top = 20.dp),
                )
            }
            if (rows.size > 1 && !picks.on) item(key = "select") {
                Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.End) { dev.arrhub.ui.SelectButton({ picks.start() }) }
            }
            itemsIndexed(rows, key = { _, it -> it.info.itemId }) { i, e -> DownloadRow(e, picks, onDelete = { confirm = listOf(e) }, divider = i < rows.lastIndex) }
        }
        if (picks.on) dev.arrhub.ui.BulkBar(picks)
    }
    confirm?.let { many ->
        val e = many.singleOrNull()
        AlertDialog(
            onDismissRequest = { confirm = null },
            title = { Text(if (e == null) "Delete ${many.size} downloads?" else if (e.done) "Delete download?" else "Cancel download?") },
            text = { Text(if (e == null) "They are removed from this phone and stay in Jellyfin." else "${DownloadNotices.title(e.info)} is removed from this phone. It stays in Jellyfin.") },
            confirmButton = {
                TextButton(danger = true, onClick = { many.forEach { Offline.remove(ctx, it.info.itemId) }; confirm = null; picks.stop() }, contentPadding = TextButtonPadding) {
                    DangerLabel("Delete")
                }
            },
            dismissButton = { TextButton(onClick = { confirm = null }, contentPadding = TextButtonPadding) { ButtonLabel("Keep") } },
        )
    }
}

@Composable
private fun DownloadRow(e: OfflineEntry, picks: dev.arrhub.ui.Picks, onDelete: () -> Unit, divider: Boolean) {
    val ctx = LocalContext.current
    val info = e.info
    val cs = MaterialTheme.colorScheme
    val title = if (info.isEpisode) listOfNotNull(info.seriesName ?: info.name, info.episodeLabel).joinToString(" ") else info.name
    Column {
        Row(Modifier.fillMaxWidth().heightIn(min = 77.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(
                Modifier.weight(1f).softTap(Modifier.clickable(enabled = e.done || picks.on) { if (picks.on) picks.toggle(info.itemId) else JellyfinPlayerActivity.start(ctx, info.itemId) }).padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                if (picks.on) dev.arrhub.ui.SelectBadge(info.itemId in picks, onPicture = false)
                Box(Modifier.size(40.dp, 60.dp).clip(RoundedCornerShape(6.dp)).background(cs.surfaceContainer)) {
                    AsyncImage(
                        model = Offline.posterFile(info.itemId), contentDescription = null,
                        contentScale = ContentScale.Crop, modifier = Modifier.matchParentSize(),
                    )
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    dev.arrhub.ui.SlimText(title, 16.sp, FontWeight.SemiBold)
                    dev.arrhub.ui.SlimText(rowLine(e), 13.sp, FontWeight.Medium, if (e.failed) cs.error else cs.onSurfaceVariant)
                    if (e.active) {
                        val p = e.percent
                        if (p != null && p > 0f) dev.arrhub.ui.SlimBar(p / 100f)
                        else dev.arrhub.ui.ProgressBar(Modifier.fillMaxWidth(), color = dev.arrhub.ui.LocalAccent.current)
                    }
                }
            }
            if (!picks.on) dev.arrhub.ui.PlainIconButton(
                if (e.active) dev.arrhub.ui.Glyph.Close else dev.arrhub.ui.Glyph.Trash, (if (e.active) "Cancel " else "Delete ") + title, onDelete,
                Modifier.offset(x = 10.dp), tint = cs.onSurface,
            )
        }
        if (divider) HorizontalDivider(thickness = 1.dp, color = cs.outlineVariant)
    }
}

/** "1.2 GB · 24 min left to watch", "4.8 GB · 1h 47m", with "Smaller" for a converted copy. */
private fun rowLine(e: OfflineEntry): String {
    if (!e.done) return statusLine(e)
    val run = (e.info.runTimeTicks ?: 0L) / TICKS_PER_MS / 60_000
    val at = e.info.positionTicks / TICKS_PER_MS / 60_000
    return listOfNotNull(
        sizeText(e.bytes.takeIf { it > 0 } ?: e.info.sizeBytes ?: 0), "Smaller copy".takeIf { e.info.converted },
        when {
            run <= 0 -> null
            at in 1 until run -> (if (run - at >= 60) dev.arrhub.ui.runtimeText((run - at).toInt()) else "${run - at} min") + " left to watch"
            else -> dev.arrhub.ui.runtimeText(run.toInt())
        },
    ).joinToString(" · ")
}
