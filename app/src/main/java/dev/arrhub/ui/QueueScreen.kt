package dev.arrhub.ui

import androidx.compose.material.icons.filled.DownloadDone
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.filled.FileOpen
import androidx.compose.material.icons.filled.Refresh
import dev.arrhub.ui.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import dev.arrhub.ui.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton

import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.Surface
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import dev.arrhub.ui.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import dev.arrhub.api.ArrClient
import dev.arrhub.api.QueueEntry
import dev.arrhub.api.QueuePhase
import dev.arrhub.api.RemoveOptions
import dev.arrhub.api.formatBytes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

// Every 3 s while it's on screen: ask the server to re-check its download clients, wait for that (well
// under a second), then read the queue. Radarr/Sonarr only update queue progress when they re-check, which
// on their own is once a minute, so a plain re-read every 3 s showed the same numbers for up to a minute.
private const val POLL_MS = 3_000L

private enum class QueueFilter(val label: String) {
    ALL("All"), ATTENTION("Needs attention"), ACTIVE("Downloading");

    fun matches(e: QueueEntry) = when (this) {
        ALL -> true
        ATTENTION -> e.phase.needsAttention
        ACTIVE -> e.phase == QueuePhase.DOWNLOADING
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QueueScreen(client: ArrClient, elsewhere: List<QueueElsewhere> = emptyList()) {
    var entries by remember(client) { mutableStateOf<List<QueueEntry>?>(null) }
    var error by remember(client) { mutableStateOf<String?>(null) }
    var updatedAt by remember(client) { mutableLongStateOf(0L) }
    var refreshing by remember { mutableStateOf(false) }
    var pollNow by remember { mutableIntStateOf(0) }
    var filter by rememberSaveable { mutableStateOf(QueueFilter.ALL) }
    var selected by remember(client) { mutableStateOf<QueueEntry?>(null) }
    var removing by remember(client) { mutableStateOf<List<QueueEntry>?>(null) }
    var confirmBlocklistSearch by remember(client) { mutableStateOf<List<QueueEntry>?>(null) }
    var importing by remember(client) { mutableStateOf<List<QueueEntry>?>(null) }
    // Bulk selection for manual import. Long-press a card, or use "Select" in the header.
    var selecting by remember(client) { mutableStateOf(false) }
    val picked = remember(client) { mutableStateListOf<Int>() }
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val lifecycle = LocalLifecycleOwner.current.lifecycle

    suspend fun load() {
        try {
            val q = client.queue()
            entries = q
            LibraryRefresh.queueSeen(client.service, q)
            error = null
            updatedAt = System.currentTimeMillis()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = e.message ?: "Couldn't load the queue"
        }
    }

    // Live polling, only while the app is in the foreground. Restarts immediately when pollNow changes.
    LaunchedEffect(client, pollNow) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                val started = System.currentTimeMillis()
                try { client.refreshDownloadsAndWait() } catch (e: CancellationException) { throw e } catch (_: Exception) {}
                load()
                delay((POLL_MS - (System.currentTimeMillis() - started)).coerceAtLeast(1_000))
            }
        }
    }

    BackHandler(enabled = selecting) { selecting = false; picked.clear() }

    fun refreshNow() {
        scope.launch {
            refreshing = true
            try { client.refreshDownloadsAndWait() } catch (e: CancellationException) { throw e } catch (_: Exception) {}
            load()
            refreshing = false
        }
    }

    /**
     * Runs [op] on each item. An error from the server doesn't always mean nothing happened
     * (timeouts, a proxy dropping the reply...), so before calling anything "failed" we re-read
     * the queue and check whether the item actually changed. [stillThere] says whether the
     * action did NOT take effect, given the item as it looks now (null = gone from the queue).
     */
    fun bulk(
        items: List<QueueEntry>,
        done: String,
        stillThere: (now: QueueEntry?) -> Boolean = { it != null },
        op: suspend (QueueEntry) -> Unit,
    ) {
        scope.launch {
            var ok = 0
            val errored = mutableListOf<QueueEntry>()
            for (e in items) {
                try { op(e); ok++ } catch (ex: CancellationException) { throw ex } catch (ex: Exception) { errored += e }
            }
            val failed = mutableListOf<String>()
            val unsure = mutableListOf<String>()
            if (errored.isNotEmpty()) {
                delay(2_000)   // let the server finish whatever it was doing
                val now = runCatching { client.queue() }.getOrNull()
                if (now == null) {
                    unsure += errored.map { it.title }
                } else {
                    entries = now; updatedAt = System.currentTimeMillis()
                    for (e in errored) {
                        if (stillThere(now.firstOrNull { it.id == e.id })) failed += e.title else ok++
                    }
                }
            }
            val parts = buildList {
                if (ok > 0 || (failed.isEmpty() && unsure.isEmpty())) add("$done $ok")
                if (failed.isNotEmpty()) add("${failed.size} failed: ${failed.take(3).joinToString()}")
                if (unsure.isNotEmpty()) add("couldn't confirm ${unsure.size}, check the queue")
            }
            snackbar.showSnackbar(parts.joinToString(" · "))
            pollNow++
        }
    }

    /** Follows a ManualImport command until the server says it finished, so "started" isn't mistaken for "done". */
    fun followImport(count: Int, commandId: Int?) {
        scope.launch {
            val files = "$count file${if (count == 1) "" else "s"}"
            if (commandId == null) {
                snackbar.showSnackbar("Import of $files sent. Watch the queue to confirm.")
                pollNow++; return@launch
            }
            launch { snackbar.showSnackbar("Importing $files…") }
            var last: dev.arrhub.api.CommandStatus? = null
            val deadline = System.currentTimeMillis() + 120_000
            while (System.currentTimeMillis() < deadline) {
                delay(2_000)
                last = runCatching { client.commandStatus(commandId) }.getOrNull() ?: last
                if (last?.finished == true) break
            }
            snackbar.currentSnackbarData?.dismiss()
            snackbar.showSnackbar(
                when {
                    last == null -> "Couldn't confirm the import. Check the queue or the server's history."
                    last.succeeded -> "Imported $files"
                    last.finished -> "Import ${last.status}" + (last.message?.let { ": $it" } ?: "")
                    else -> "Import still running on the server (${last.status})"
                },
            )
            pollNow++
        }
    }

    Box(Modifier.fillMaxSize()) {
        Column {
            val list = entries
            val attention = list?.count { it.phase.needsAttention } ?: 0
            Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 12.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        if (list == null) "Queue" else "${list.size} in queue" + if (attention > 0) " · $attention need attention" else "",
                        style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                    UpdatedLabel(updatedAt, error)
                }
                val visible = list.orEmpty().filter { filter.matches(it) }
                if (selecting) {
                    val allPicked = visible.isNotEmpty() && visible.all { it.id in picked }
                    TextButton(onClick = {
                        picked.clear()
                        if (!allPicked) picked.addAll(visible.map { it.id })
                    }, contentPadding = TextButtonPadding) { ButtonLabel(if (allPicked) "None" else "All") }
                    TextButton(onClick = { selecting = false; picked.clear() }, contentPadding = TextButtonPadding) { ButtonLabel("Cancel") }
                } else {
                    if (list.orEmpty().size > 1) {
                        TextButton(onClick = {
                            selecting = true; picked.clear()
                            picked.addAll(visible.filter { it.phase.needsAttention }.map { it.id })
                        }, contentPadding = TextButtonPadding) { ButtonLabel("Select") }
                    }
                    IconButton(onClick = ::refreshNow) { Icon(Icons.Filled.Refresh, "Refresh now") }
                }
            }
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                QueueFilter.entries.forEach { f ->
                    PillChip(f.label, filter == f, { filter = f })
                }
            }
            elsewhere.forEach { ElsewhereBanner(it) }
            PullToRefreshBox(isRefreshing = refreshing, onRefresh = ::refreshNow, modifier = Modifier.fillMaxSize()) {
                when {
                    list == null && error != null -> ErrorBox(error!!) { pollNow++ }
                    list == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                    else -> {
                        val shown = list.filter { filter.matches(it) }
                        if (shown.isEmpty()) {
                            // Still scrollable so pull-to-refresh works on an empty queue.
                            LazyColumn(Modifier.fillMaxSize()) {
                                item {
                                    Box(Modifier.fillParentMaxSize()) {
                                        EmptyBox(
                                            if (list.isEmpty()) "The queue is empty." else "Nothing ${filter.label.lowercase()} right now.",
                                            androidx.compose.material.icons.Icons.Filled.DownloadDone,
                                        )
                                    }
                                }
                            }
                        } else {
                            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 8.dp, bottom = if (selecting) 140.dp else 16.dp)) {
                                items(shown, key = { it.id }) { e ->
                                    QueueCard(
                                        e,
                                        selecting = selecting,
                                        picked = e.id in picked,
                                        onClick = {
                                            if (selecting) {
                                                if (e.id in picked) picked -= e.id else picked += e.id
                                            } else selected = e
                                        },
                                        onLongClick = { selecting = true; if (e.id !in picked) picked += e.id },
                                        onManualImport = { importing = listOf(e) },
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
        if (selecting) {
            val chosen = entries.orEmpty().filter { it.id in picked }
            BulkActionBar(
                chosen = chosen,
                modifier = Modifier.align(Alignment.BottomCenter),
                onImport = { importing = chosen.filter { it.canManualImport }; selecting = false; picked.clear() },
                onBlocklistSearch = { confirmBlocklistSearch = chosen },
                onRemove = { removing = chosen },
                onGrab = {
                    val delayed = chosen.filter { it.phase == QueuePhase.DELAYED }
                    selecting = false; picked.clear()
                    bulk(delayed, "Grabbed", stillThere = { it?.phase == QueuePhase.DELAYED }) { client.grabPending(it.id) }
                },
            )
        }
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter))
    }

    selected?.let { e ->
        ModalBottomSheet(onDismissRequest = { selected = null }) {
            QueueDetails(
                e,
                onManualImport = { selected = null; importing = listOf(e) },
                onGrab = { selected = null; bulk(listOf(e), "Grabbed", stillThere = { it?.phase == QueuePhase.DELAYED }) { client.grabPending(it.id) } },
                onRemove = { selected = null; removing = listOf(e) },
                onBlocklistSearch = { selected = null; confirmBlocklistSearch = listOf(e) },
            )
        }
    }

    removing?.let { items ->
        RemoveDialog(items, onDismiss = { removing = null }) { opts ->
            removing = null; selecting = false; picked.clear()
            bulk(items, if (opts.blocklist) "Removed and blocklisted" else "Removed") { client.removeFromQueue(it.id, opts) }
        }
    }

    confirmBlocklistSearch?.let { items ->
        AlertDialog(
            onDismissRequest = { confirmBlocklistSearch = null },
            icon = { Icon(Icons.Filled.Block, null) },
            title = { Text("Blocklist and search?") },
            text = {
                Text(
                    (if (items.size == 1) "\"${items[0].releaseName.ifBlank { items[0].title }}\"" else "${items.size} releases") +
                        " will be removed from the download client and blocklisted, and a new search will start for a different release.",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmBlocklistSearch = null; selecting = false; picked.clear()
                    bulk(items, "Blocklisted and searching for") {
                        client.removeFromQueue(it.id, RemoveOptions(removeFromClient = it.phase != QueuePhase.DELAYED, blocklist = true, skipRedownload = false))
                    }
                }, contentPadding = TextButtonPadding) { ButtonLabel("Blocklist and search", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { confirmBlocklistSearch = null }, contentPadding = TextButtonPadding) { ButtonLabel("Cancel") } },
        )
    }

    importing?.let { list ->
        ManualImportDialog(
            client = client,
            entries = list,
            onDismiss = { importing = null },
            onImported = { count, commandId ->
                importing = null
                followImport(count, commandId)
            },
        )
    }
}

@Composable
private fun UpdatedLabel(updatedAt: Long, error: String?) {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { delay(1_000); now = System.currentTimeMillis() } }
    val text = when {
        error != null && updatedAt > 0 -> "Can't reach server · last update ${(now - updatedAt) / 1000}s ago"
        error != null -> "Can't reach server"
        updatedAt == 0L -> "Loading…"
        else -> "Live · updated ${((now - updatedAt) / 1000).coerceAtLeast(0)}s ago"
    }
    Text(
        text, style = MaterialTheme.typography.bodySmall,
        color = if (error != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/** Items needing attention on the server that isn't selected, which the tab badge also counts. */
data class QueueElsewhere(val label: String, val summary: QueueSummary, val onShow: () -> Unit)

@Composable
private fun ElsewhereBanner(e: QueueElsewhere) {
    val tint = if (e.summary.serious) MaterialTheme.colorScheme.error else Color(0xFFE69500)
    // Flat: a hairline outline, no fill.
    androidx.compose.material3.Surface(
        Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 8.dp),
        shape = androidx.compose.foundation.shape.RoundedCornerShape(14.dp), color = Color.Transparent,
        border = androidx.compose.foundation.BorderStroke(1.dp, tint.copy(alpha = 0.5f)),
    ) {
        Row(Modifier.padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Filled.Warning, null, Modifier.size(18.dp), tint = tint)
            Text(
                "${e.label}: ${e.summary.reason.ifBlank { "${e.summary.attention} need attention" }}",
                style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
            )
            TextButton(onClick = e.onShow, contentPadding = TextButtonPadding) { ButtonLabel("View") }
        }
    }
}

@Composable
private fun phaseColor(p: QueuePhase): Color = when {
    p == QueuePhase.FAILED || p == QueuePhase.IMPORT_BLOCKED || p == QueuePhase.FAILED_PENDING -> MaterialTheme.colorScheme.error
    p.needsAttention -> Color(0xFFE69500)
    p == QueuePhase.DOWNLOADING || p == QueuePhase.IMPORTING -> MaterialTheme.colorScheme.primary
    p == QueuePhase.IMPORTED || p == QueuePhase.COMPLETED -> Color(0xFF43A047)
    else -> MaterialTheme.colorScheme.onSurfaceVariant
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun QueueCard(
    e: QueueEntry,
    selecting: Boolean,
    picked: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onManualImport: () -> Unit,
) {
    val color = phaseColor(e.phase)
    // Flat row with a hairline under it; the phase name in its colour says what needs attention.
    Column(Modifier.fillMaxWidth().combinedClickable(onClick = onClick, onLongClick = onLongClick)) {
        Column(Modifier.padding(vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (selecting) Checkbox(checked = picked, onCheckedChange = { onClick() })
                Text(e.title, style = MaterialTheme.typography.titleMedium.copy(fontSize = 16.sp, fontWeight = FontWeight.SemiBold), modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(e.phase.label, style = MaterialTheme.typography.labelMedium, color = color, fontWeight = FontWeight.SemiBold)
            }
            if (e.detail.isNotBlank()) Text(e.detail, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (e.phase in setOf(QueuePhase.DOWNLOADING, QueuePhase.PAUSED, QueuePhase.QUEUED, QueuePhase.WARNING)) {
                ThinProgress(e.progress, color, height = 4.dp)
            }
            Text(
                listOfNotNull(
                    if (e.size > 0 && e.sizeLeft > 0) "${formatBytes(e.size - e.sizeLeft)} of ${formatBytes(e.size)}" else if (e.size > 0) formatBytes(e.size) else null,
                    e.timeLeft?.let { "$it left" },
                    e.quality,
                    e.downloadClient,
                ).joinToString(" · "),
                style = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.sp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            e.messages.take(3).forEach { m ->
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Icon(Icons.Filled.ErrorOutline, null, Modifier.size(14.dp).padding(top = 2.dp), tint = color)
                    Text(m, style = MaterialTheme.typography.bodySmall, color = if (e.phase.needsAttention) color else MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (!selecting && e.canManualImport && e.phase.needsAttention) {
                OutlinedButton(onClick = onManualImport, contentPadding = ButtonPadding, shape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp)) {
                    Icon(Icons.Filled.FileOpen, null, Modifier.size(18.dp))
                    androidx.compose.foundation.layout.Spacer(Modifier.size(8.dp))
                    ButtonLabel("Manual import")
                }
            }
        }
        androidx.compose.material3.HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    }
}

@Composable
private fun QueueDetails(
    e: QueueEntry,
    onManualImport: () -> Unit,
    onGrab: () -> Unit,
    onRemove: () -> Unit,
    onBlocklistSearch: () -> Unit,
) {
    // Text lines up with the action icons below (ListItem has its own 16dp inset).
    Column(Modifier.navigationBarsPadding()) {
        Column(Modifier.padding(horizontal = 16.dp)) {
        Text(e.title, style = MaterialTheme.typography.titleLarge, maxLines = 3, overflow = TextOverflow.Ellipsis)
        if (e.detail.isNotBlank()) Text(e.detail, style = MaterialTheme.typography.bodyMedium)
        Text(e.phase.label, color = phaseColor(e.phase), style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(vertical = 4.dp))
        e.messages.forEach { Text("• $it", style = MaterialTheme.typography.bodySmall) }
        Spacer(Modifier.size(8.dp))
        listOf(
            "Release" to e.releaseName,
            "Quality" to e.quality,
            "Size" to e.size.takeIf { it > 0 }?.let { formatBytes(it) },
            "Protocol" to e.protocol,
            "Client" to e.downloadClient,
            "Indexer" to e.indexer,
            "Path" to e.outputPath,
            "State" to listOfNotNull(e.rawStatus.ifBlank { null }, e.trackedState, e.trackedStatus).joinToString(" / "),
        ).forEach { (k, v) ->
            if (!v.isNullOrBlank()) Row(Modifier.padding(vertical = 2.dp)) {
                Text(k, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.width(80.dp))
                Text(v, style = MaterialTheme.typography.bodySmall)
            }
        }
        }
        HorizontalDivider(Modifier.padding(vertical = 8.dp))
        if (e.canManualImport) {
            ListItem(
                modifier = Modifier.clickable(onClick = onManualImport),
                leadingContent = { Icon(Icons.Filled.FileOpen, null) },
                headlineContent = { Text("Manual import") },
                supportingContent = { Text("Pick the files, check the match, import") },
            )
        }
        if (e.phase == QueuePhase.DELAYED) {
            ListItem(
                modifier = Modifier.clickable(onClick = onGrab),
                leadingContent = { Icon(Icons.Filled.Download, null) },
                headlineContent = { Text("Grab now") },
                supportingContent = { Text("Skip the delay profile and send it to the download client") },
            )
        }
        ListItem(
            modifier = Modifier.clickable(onClick = onBlocklistSearch),
            leadingContent = { Icon(Icons.Filled.Block, null, tint = MaterialTheme.colorScheme.error) },
            headlineContent = { Text("Blocklist and search") },
            supportingContent = { Text("Drop this release and look for a different one") },
        )
        ListItem(
            modifier = Modifier.clickable(onClick = onRemove),
            leadingContent = { Icon(Icons.Filled.Delete, null, tint = MaterialTheme.colorScheme.error) },
            headlineContent = { Text("Remove…", color = MaterialTheme.colorScheme.error) },
        )
        Spacer(Modifier.size(16.dp))
    }
}

@Composable
private fun RemoveDialog(items: List<QueueEntry>, onDismiss: () -> Unit, onConfirm: (RemoveOptions) -> Unit) {
    val allPending = items.all { it.phase == QueuePhase.DELAYED }
    var fromClient by remember { mutableStateOf(!allPending) }
    var blocklist by remember { mutableStateOf(items.all { it.phase == QueuePhase.FAILED || it.phase == QueuePhase.FAILED_PENDING }) }
    var skipRedownload by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Filled.Delete, null) },
        title = { Text(if (items.size == 1) "Remove from queue" else "Remove ${items.size} from queue") },
        text = {
            Column {
                Text(
                    if (items.size == 1) items[0].releaseName.ifBlank { items[0].title }
                    else items.take(4).joinToString("\n") { it.title } + if (items.size > 4) "\n…and ${items.size - 4} more" else "",
                    style = MaterialTheme.typography.bodySmall,
                )
                if (!allPending) CheckRow("Remove from download client (deletes the download)", fromClient) { fromClient = it }
                CheckRow("Blocklist ${if (items.size == 1) "this release" else "these releases"}", blocklist) { blocklist = it }
                if (blocklist) CheckRow("Don't search for a replacement", skipRedownload) { skipRedownload = it }
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(RemoveOptions(fromClient, blocklist, blocklist && skipRedownload)) }, contentPadding = TextButtonPadding) {
                ButtonLabel("Remove", color = MaterialTheme.colorScheme.error)
            }
        },
        dismissButton = { TextButton(onClick = onDismiss, contentPadding = TextButtonPadding) { ButtonLabel("Cancel") } },
    )
}

/** Shown at the bottom while selecting: what can be done to all the selected items. */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun BulkActionBar(
    chosen: List<QueueEntry>,
    modifier: Modifier,
    onImport: () -> Unit,
    onBlocklistSearch: () -> Unit,
    onRemove: () -> Unit,
    onGrab: () -> Unit,
) {
    val importable = chosen.count { it.canManualImport }
    val delayed = chosen.count { it.phase == QueuePhase.DELAYED }
    // Flat bar on the page colour with a hairline above (no shadow).
    Surface(modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.background, border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
        Column(Modifier.navigationBarsPadding().padding(horizontal = 8.dp, vertical = 6.dp)) {
            Text(
                "${chosen.size} selected", style = MaterialTheme.typography.labelLarge,
                modifier = Modifier.padding(start = 8.dp, bottom = 2.dp),
            )
            androidx.compose.foundation.layout.FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                BulkButton(Icons.Filled.FileOpen, "Import${if (importable > 0) " ($importable)" else ""}", importable > 0, onImport)
                BulkButton(Icons.Filled.Block, "Block & search", chosen.isNotEmpty(), onBlocklistSearch)
                BulkButton(Icons.Filled.Delete, "Remove", chosen.isNotEmpty(), onRemove)
                if (delayed > 0) BulkButton(Icons.Filled.Download, "Grab ($delayed)", true, onGrab)
            }
        }
    }
}

@Composable
private fun BulkButton(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, enabled: Boolean, onClick: () -> Unit) {
    TextButton(onClick = onClick, enabled = enabled, contentPadding = TextButtonPadding) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(icon, null)
            ButtonLabel(label, style = MaterialTheme.typography.labelSmall, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        }
    }
}

@Composable
fun CheckRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().clickable { onChange(!checked) }, verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked, onChange)
        Text(label, style = MaterialTheme.typography.bodyMedium)
    }
}

