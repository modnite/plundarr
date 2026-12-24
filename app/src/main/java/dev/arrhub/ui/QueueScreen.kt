package dev.arrhub.ui

import androidx.compose.foundation.layout.height
import androidx.compose.foundation.background
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.focus.onFocusChanged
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
import dev.arrhub.tv.tvPicture
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

// Every 3 s while it's on screen: ask the server to re-check its download clients, wait for that (well
// under a second), then read the queue. Radarr/Sonarr only update queue progress when they re-check, which
// on their own is once a minute, so a plain re-read every 3 s showed the same numbers for up to a minute.
private const val POLL_MS = 3_000L

private enum class QueueFilter(val label: String) {
    ALL("All"), ACTIVE("Downloading"), ATTENTION("Needs attention");

    fun matches(e: QueueEntry) = when (this) {
        ALL -> true
        ATTENTION -> e.phase.needsAttention
        ACTIVE -> e.phase == QueuePhase.DOWNLOADING
    }
}

/** One queue row: the entry and the server it is on. Ids are only unique per server, so rows go by [key]. */
data class QueueRow(val client: ArrClient, val entry: QueueEntry) {
    val key: String get() = "${client.service.name}:${entry.id}"
}

/** One server's last queue read. [error] while it can't be reached; the entries it had stay on screen. */
private data class ServerQueue(val entries: List<QueueEntry>? = null, val error: String? = null, val updatedAt: Long = 0L)

/** Every server's queue in one list: what needs a hand first, then what is downloading, then the rest. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QueueScreen(clients: List<ArrClient>, /** Goes up when the TV's refresh button is pressed. */ refresh: Int = 0, picks: Picks = remember(clients) { Picks() }) {
    val tv = dev.arrhub.tv.LocalIsTv.current
    val servers = remember(clients) { androidx.compose.runtime.mutableStateMapOf<dev.arrhub.auth.ArrService, ServerQueue>() }
    val entries: List<QueueRow>? = remember(clients) {
        androidx.compose.runtime.derivedStateOf {
            if (clients.none { servers[it.service]?.entries != null }) null
            else clients.flatMap { c -> servers[c.service]?.entries.orEmpty().map { QueueRow(c, it) } }
                .sortedWith(compareBy({ !it.entry.phase.needsAttention }, { it.entry.phase != QueuePhase.DOWNLOADING }, { it.entry.title.lowercase() }))
        }
    }.value
    var refreshing by remember { mutableStateOf(false) }
    var pollNow by remember { mutableIntStateOf(0) }
    var filter by rememberSaveable { mutableStateOf(QueueFilter.ALL) }
    var filterOpen by remember { mutableStateOf(false) }
    var selected by remember(clients) { mutableStateOf<QueueRow?>(null) }
    var removing by remember(clients) { mutableStateOf<List<QueueRow>?>(null) }
    var confirmBlocklistSearch by remember(clients) { mutableStateOf<List<QueueRow>?>(null) }
    var importing by remember(clients) { mutableStateOf<List<QueueRow>?>(null) }
    // Picking several downloads: "Select" in the header (on a TV in the top row), or holding a row on a phone.
    val selecting = picks.on
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    // Work on downloads goes on when you leave the page; its outcome then comes as a message.
    val work = dev.arrhub.jellyfin.AppScope
    val say = rememberSay()
    val here = remember { booleanArrayOf(true) }
    androidx.compose.runtime.DisposableEffect(Unit) { onDispose { here[0] = false } }
    fun tell(text: String) { if (here[0]) scope.launch { snackbar.currentSnackbarData?.dismiss(); snackbar.showSnackbar(text) } else say(text) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle

    fun seen(client: ArrClient, q: List<QueueEntry>) { servers[client.service] = ServerQueue(q, null, System.currentTimeMillis()) }

    suspend fun load(client: ArrClient) {
        try {
            val q = client.queue()
            seen(client, q)
            LibraryRefresh.queueSeen(client.service, q)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            servers[client.service] = (servers[client.service] ?: ServerQueue()).copy(error = e.message ?: "Couldn't load the queue")
        }
    }

    // Live polling, each server on its own, only while the app is in the foreground. Restarts at once when pollNow changes.
    clients.forEach { client -> androidx.compose.runtime.key(client.service) { LaunchedEffect(client, pollNow) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                val started = System.currentTimeMillis()
                try { client.refreshDownloadsAndWait() } catch (e: CancellationException) { throw e } catch (_: Exception) {}
                load(client)
                delay((POLL_MS - (System.currentTimeMillis() - started)).coerceAtLeast(1_000))
            }
        }
    } } }

    BackHandler(enabled = selecting && !tv) { picks.stop() }

    fun refreshNow() {
        scope.launch {
            refreshing = true
            clients.map { client ->
                launch {
                    try { client.refreshDownloadsAndWait() } catch (e: CancellationException) { throw e } catch (_: Exception) {}
                    load(client)
                }
            }.forEach { it.join() }
            refreshing = false
        }
    }

    LaunchedEffect(refresh) { if (refresh > 0) refreshNow() }

    /**
     * Runs [op] on each item. An error from the server doesn't always mean nothing happened
     * (timeouts, a proxy dropping the reply...), so before calling anything "failed" we re-read
     * the queue and check whether the item actually changed. [stillThere] says whether the
     * action did NOT take effect, given the item as it looks now (null = gone from the queue).
     */
    fun bulk(
        items: List<QueueRow>,
        done: String,
        stillThere: (now: QueueEntry?) -> Boolean = { it != null },
        op: suspend (QueueRow) -> Unit,
    ) {
        work.launch {
            var ok = 0
            val errored = mutableListOf<QueueRow>()
            for (e in items) {
                try { op(e); ok++ } catch (ex: CancellationException) { throw ex } catch (ex: Exception) { errored += e }
            }
            val failed = mutableListOf<String>()
            val unsure = mutableListOf<String>()
            if (errored.isNotEmpty()) {
                delay(2_000)   // let the server finish whatever it was doing
                for ((client, rows) in errored.groupBy { it.client }) {
                    val now = runCatching { client.queue() }.getOrNull()
                    if (now == null) { unsure += rows.map { it.entry.title }; continue }
                    seen(client, now)
                    for (row in rows) if (stillThere(now.firstOrNull { it.id == row.entry.id })) failed += row.entry.title else ok++
                }
            }
            val parts = buildList {
                if (ok > 0 || (failed.isEmpty() && unsure.isEmpty())) add("$done $ok")
                if (failed.isNotEmpty()) add("${failed.size} failed: ${failed.take(3).joinToString()}")
                if (unsure.isNotEmpty()) add("couldn't confirm ${unsure.size}, check the queue")
            }
            tell(parts.joinToString(" · "))
            pollNow++
        }
    }

    /** Follows a ManualImport command until the server says it finished, so "started" isn't mistaken for "done". */
    fun followImport(client: ArrClient, count: Int, commandId: Int?) {
        work.launch {
            val files = "$count file${if (count == 1) "" else "s"}"
            if (commandId == null) {
                tell("Import of $files sent. Watch the queue to confirm.")
                pollNow++; return@launch
            }
            tell("Importing $files…")
            var last: dev.arrhub.api.CommandStatus? = null
            val deadline = System.currentTimeMillis() + 120_000
            while (System.currentTimeMillis() < deadline) {
                delay(2_000)
                last = runCatching { client.commandStatus(commandId) }.getOrNull() ?: last
                if (last?.finished == true) break
            }
            tell(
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
            val visible = list.orEmpty().filter { filter.matches(it.entry) }
            // One filter button on the left, Refresh and Select at the end of the same row.
            // A TV has Refresh and Select beside the page title, and the groups say the rest.
            if (!tv && selecting) PickHeader(picks, Modifier.padding(start = 10.dp, end = 10.dp, top = 14.dp))
            else if (!tv) Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 14.dp).height(44.dp), verticalAlignment = Alignment.CenterVertically) {
                DropPill(filter.label, "Show: ${filter.label}", { filterOpen = true }, fontSize = 14.sp)
                Spacer(Modifier.weight(1f))
                PlainIconButton(Glyph.Refresh, "Refresh now", ::refreshNow)
                if (list.orEmpty().isNotEmpty()) { Spacer(Modifier.width(6.dp)); SelectButton({ picks.start() }) }
            }
            // Only for a server that can't be reached: the live updates say nothing otherwise.
            if (list != null) clients.forEach { cl ->
                servers[cl.service]?.takeIf { it.error != null }?.let { UnreachableLabel(cl.service.displayName, it.updatedAt, Modifier.padding(horizontal = 20.dp, vertical = 4.dp)) }
            }
            PullBox(!tv, refreshing, ::refreshNow, Modifier.weight(1f).fillMaxWidth()) {
                when {
                    list == null && clients.all { servers[it.service]?.error != null } -> MessagePage(
                        "Can't reach " + clients.joinToString(" or ") { it.service.displayName },
                        clients.mapNotNull { servers[it.service]?.error }.distinct().joinToString("\n"),
                        Modifier.fillMaxSize(),
                    ) { SideButton("Try again", { pollNow++ }, Modifier.width(220.dp)) }
                    list == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                    else -> {
                        val shown = visible
                        if (shown.isEmpty()) {
                            // Still scrollable so pull-to-refresh works on an empty queue.
                            LazyColumn(Modifier.fillMaxSize()) {
                                item {
                                    Box(Modifier.fillParentMaxSize()) {
                                        EmptyBox(
                                            if (list.isEmpty()) "The queue is empty." else "Nothing ${filter.label.lowercase()} right now.",
                                            dev.arrhub.ui.Glyph.Downloaded,
                                        )
                                    }
                                }
                            }
                        } else {
                            // Grouped like the mockup: what needs a hand, what is downloading, then the rest.
                            val groups = listOf(
                                "Needs attention" to shown.filter { it.entry.phase.needsAttention },
                                "Downloading" to shown.filter { it.entry.phase == QueuePhase.DOWNLOADING },
                                "In queue" to shown.filter { it.entry.phase != QueuePhase.DOWNLOADING && !it.entry.phase.needsAttention },
                            ).filter { it.second.isNotEmpty() }
                            if (tv) TvQueue(groups, picks, onOpen = { e -> if (selecting) picks.toggle(e.key) else selected = e }, onImport = { importing = listOf(it) }, onBlock = { confirmBlocklistSearch = listOf(it) }, onRemove = { removing = listOf(it) })
                            else
                            LazyColumn(
                                Modifier.padding(top = 10.dp).fillMaxSize(), stayAtTop(groups.map { (heading, rows) -> heading to rows.first().key }),
                                contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 4.dp, bottom = 24.dp),
                                verticalArrangement = Arrangement.spacedBy(16.dp),
                            ) {
                                groups.forEachIndexed { gi, (heading, rows) ->
                                item(key = "h:$heading", contentType = "heading") {
                                    SectionLabel(heading, Modifier.padding(top = if (gi == 0) 4.dp else 8.dp).padding(bottom = 0.dp))
                                }
                                items(rows, key = { it.key }, contentType = { "row" }) { e ->
                                    QueueCard(
                                        e.entry,
                                        selecting = selecting,
                                        picked = e.key in picks,
                                        onClick = {
                                            if (selecting) picks.toggle(e.key) else selected = e
                                        },
                                        onLongClick = { if (selecting) picks.toggle(e.key) else picks.start(e.key) },
                                        onManualImport = { importing = listOf(e) },
                                        onBlocklistSearch = { confirmBlocklistSearch = listOf(e) },
                                        onRemove = { removing = listOf(e) },
                                    )
                                }
                                }
                            }
                        }
                    }
                }
            }
            // What can be done with the picked ones. A TV shows it in the top row.
            val chosen = visible.filter { it.key in picks }
            val imports = chosen.filter { it.entry.canManualImport }
            val delayed = chosen.filter { it.entry.phase == QueuePhase.DELAYED }
            fun n(l: List<QueueRow>) = if (l.size == chosen.size) "" else " (${l.size})"
            val actions = listOfNotNull(
                if (imports.isNotEmpty()) BulkAction(Glyph.Import, "Import" + n(imports)) { importing = imports; picks.stop() } else null,
                BulkAction(Glyph.Block, if (tv) "Block and search" else "Block") { confirmBlocklistSearch = chosen },
                if (delayed.isNotEmpty()) BulkAction(Glyph.Download, "Grab" + n(delayed)) {
                    picks.stop()
                    bulk(delayed, "Grabbed", stillThere = { it?.phase == QueuePhase.DELAYED }) { it.client.grabPending(it.entry.id) }
                } else null,
                BulkAction(Glyph.Trash, "Remove", danger = true) { removing = chosen },
            )
            androidx.compose.runtime.SideEffect {
                picks.there = visible.map { it.key }
                if (picks.on) { picks.actions = actions; picks.keepOnly(visible.mapTo(HashSet()) { it.key }) }
            }
            if (selecting && !tv) BulkBar(picks)
        }
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter))
    }

    selected?.let { e ->
        if (tv) TvQueueDetails(
            e.entry, onDismiss = { selected = null },
            onManualImport = { importing = listOf(e) },
            onGrab = { bulk(listOf(e), "Grabbed", stillThere = { it?.phase == QueuePhase.DELAYED }) { it.client.grabPending(it.entry.id) } },
            onRemove = { removing = listOf(e) },
            onBlocklistSearch = { confirmBlocklistSearch = listOf(e) },
        ) else ModalBottomSheet(
            onDismissRequest = { selected = null },
            shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp), containerColor = MaterialTheme.colorScheme.surface, tonalElevation = 0.dp,
            dragHandle = { Box(Modifier.padding(top = 10.dp, bottom = 6.dp).size(width = 36.dp, height = 4.dp).background(MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(2.dp))) },
        ) {
            QueueDetails(
                e.entry,
                onManualImport = { selected = null; importing = listOf(e) },
                onGrab = { selected = null; bulk(listOf(e), "Grabbed", stillThere = { it?.phase == QueuePhase.DELAYED }) { it.client.grabPending(it.entry.id) } },
                onRemove = { selected = null; removing = listOf(e) },
                onBlocklistSearch = { selected = null; confirmBlocklistSearch = listOf(e) },
            )
        }
    }

    removing?.let { items ->
        RemoveDialog(items.map { it.entry }, onDismiss = { removing = null }) { opts ->
            removing = null; picks.stop()
            bulk(items, if (opts.blocklist) "Removed and blocklisted" else "Removed") { it.client.removeFromQueue(it.entry.id, opts) }
        }
    }

    confirmBlocklistSearch?.let { items ->
        AlertDialog(
            onDismissRequest = { confirmBlocklistSearch = null },
            icon = { Icon(dev.arrhub.ui.Glyph.Block, null) },
            title = { Text("Block and search?") },
            text = {
                Text(
                    (if (items.size == 1) "\"${items[0].entry.releaseName.ifBlank { items[0].entry.title }}\"" else "${items.size} releases") +
                        " will be removed from the download client and blocklisted, and a new search will start for a different release.",
                )
            },
            confirmButton = {
                TextButton(danger = true, onClick = {
                    confirmBlocklistSearch = null; picks.stop()
                    bulk(items, "Blocklisted and searching for") {
                        it.client.removeFromQueue(it.entry.id, RemoveOptions(removeFromClient = it.entry.phase != QueuePhase.DELAYED, blocklist = true, skipRedownload = false))
                    }
                }, contentPadding = TextButtonPadding) { DangerLabel("Block and search") }
            },
            dismissButton = { TextButton(onClick = { confirmBlocklistSearch = null }, contentPadding = TextButtonPadding) { ButtonLabel("Cancel") } },
        )
    }

    importing?.let { list ->
        // One server at a time: with files from both, the second server's page follows once the first is sent.
        val client = list.first().client
        androidx.compose.runtime.key(client.service) {
            ManualImportDialog(
                client = client,
                entries = list.filter { it.client == client }.map { it.entry },
                onDismiss = { importing = null },
                onImported = { count, commandId ->
                    importing = list.filter { it.client != client }.ifEmpty { null }
                    followImport(client, count, commandId)
                },
            )
        }
    }

    if (filterOpen) PickSheet("Show", QueueFilter.entries.map { it.label }, filter.ordinal, { filterOpen = false }) { filter = QueueFilter.entries[it] }
}

/** A plain word in a header that does something: "Select", "Cancel", "Send test". */
@Composable
fun HeaderText(label: String, onClick: () -> Unit, color: Color = Color.Unspecified, enabled: Boolean = true) = Box(
    Modifier.height(44.dp).clip(RoundedCornerShape(14.dp)).clickable(enabled = enabled, onClick = onClick).padding(horizontal = 10.dp),
    contentAlignment = Alignment.Center,
) { ButtonLabel(label, color = if (enabled) color else MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelLarge.copy(fontSize = 14.sp, fontWeight = FontWeight.SemiBold)) }

/** "Can't reach Radarr · last update 12s ago". */
@Composable
internal fun UnreachableLabel(server: String, updatedAt: Long, modifier: Modifier = Modifier) {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { delay(1_000); now = System.currentTimeMillis() } }
    Text(
        "Can't reach $server" + if (updatedAt > 0) " · last update ${((now - updatedAt) / 1000).coerceAtLeast(0)}s ago" else "",
        style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp), color = MaterialTheme.colorScheme.error, modifier = modifier,
    )
}

/** Radarr/Sonarr's "1.02:05:00" or "00:12:30" time left as "1 d 2 h", "12 min". */
internal fun friendlyLeft(raw: String): String {
    val m = Regex("^(?:(\\d+)\\.)?(\\d+):(\\d+):(\\d+)").find(raw.trim()) ?: return raw
    val d = m.groupValues[1].toIntOrNull() ?: 0
    val h = m.groupValues[2].toInt(); val min = m.groupValues[3].toInt()
    return when {
        d > 0 -> if (h > 0) "$d d $h h" else "$d d"
        h > 0 -> if (min > 0) "$h h $min min" else "$h h"
        min > 0 -> "$min min"
        else -> "under a minute"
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

/** The grey line of a queue row: what is wrong with it, or its quality, size and time left. */
private fun queueFacts(e: QueueEntry): List<String> =
    if (e.phase.needsAttention || e.phase !in setOf(QueuePhase.DOWNLOADING, QueuePhase.PAUSED, QueuePhase.QUEUED)) {
        listOfNotNull(e.phase.label, e.messages.firstOrNull()?.trim()?.trimEnd('.'))
    } else listOfNotNull(
        e.quality,
        if (e.size > 0) formatBytes(e.size) else null,
        e.timeLeft?.let { "${friendlyLeft(it)} left" } ?: e.phase.label.takeIf { e.phase != QueuePhase.DOWNLOADING },
    )

private fun queueDetailRows(e: QueueEntry): List<Pair<String, String?>> = listOf(
    "Release" to e.releaseName,
    "Quality" to e.quality,
    "Size" to e.size.takeIf { it > 0 }?.let { formatBytes(it) },
    "Protocol" to e.protocol,
    "Client" to e.downloadClient,
    "Indexer" to e.indexer,
    "Path" to e.outputPath,
    "State" to listOfNotNull(e.rawStatus.ifBlank { null }, e.trackedState, e.trackedStatus).joinToString(" / "),
)

/** The queue's first row on the TV Activity page: pressing Down from the top row lands on it. */
class TvFirstRow {
    val focus = androidx.compose.ui.focus.FocusRequester()
    var there = false
}

val LocalTvFirstRow = androidx.compose.runtime.staticCompositionLocalOf<TvFirstRow?> { null }

/** Radarr's and Sonarr's downloads arrive one after the other: a list nobody has scrolled stays at its top when more comes in above. */
@Composable
private fun stayAtTop(what: Any): androidx.compose.foundation.lazy.LazyListState {
    val state = androidx.compose.foundation.lazy.rememberLazyListState()
    val moved = remember { booleanArrayOf(false) }
    LaunchedEffect(state) { androidx.compose.runtime.snapshotFlow { state.isScrollInProgress }.collect { if (!it) moved[0] = state.canScrollBackward } }
    LaunchedEffect(what) { if (!moved[0]) state.scrollToItem(0) }
    return state
}

/** The queue on a TV: each group under its label. OK opens a row's panel, or ticks the row while selecting. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TvQueue(
    groups: List<Pair<String, List<QueueRow>>>, picks: Picks,
    onOpen: (QueueRow) -> Unit, onImport: (QueueRow) -> Unit, onBlock: (QueueRow) -> Unit, onRemove: (QueueRow) -> Unit,
) {
    // Only scrolls when a row is out of sight, with room for its heading. A TV's own way moves the list on every press.
    val room = with(androidx.compose.ui.platform.LocalDensity.current) { 40.dp.toPx() }
    val spec = remember(room) {
        object : androidx.compose.foundation.gestures.BringIntoViewSpec {
            override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float) = when {
                offset < room -> offset - room
                offset + size > containerSize - room / 2 -> offset + size - containerSize + room / 2
                else -> 0f
            }
        }
    }
    androidx.compose.runtime.CompositionLocalProvider(androidx.compose.foundation.gestures.LocalBringIntoViewSpec provides spec) {
    // Radarr and Sonarr answer one after the other. A list keeps the row it shows in place when others come in above
    // it, which hid "Needs attention": until the remote is in the list, it stays at the top.
    val state = androidx.compose.foundation.lazy.rememberLazyListState()
    var inside by remember { mutableStateOf(false) }
    val top = groups.firstOrNull()?.let { (heading, rows) -> heading to rows.firstOrNull()?.key }
    LaunchedEffect(top) { if (!inside) state.scrollToItem(0) }
    LazyColumn(Modifier.fillMaxSize().onFocusChanged { inside = it.hasFocus }, state, contentPadding = PaddingValues(start = 5.dp, end = 5.dp, top = 6.dp, bottom = 36.dp)) {
    groups.forEachIndexed { i, (heading, rows) ->
        item(key = "h:$heading") { dev.arrhub.tv.ui.TvLabel(heading.removePrefix("In ").replace("queue", "waiting").replaceFirstChar { it.uppercase() }, Modifier.padding(start = 13.dp, top = if (i == 0) 0.dp else 12.dp, bottom = 4.dp)) }
        items(rows, key = { it.key }) { row ->
            val e = row.entry
            val cs = MaterialTheme.colorScheme
            val first = LocalTvFirstRow.current?.takeIf { i == 0 && row === rows.first() }
            if (first != null) androidx.compose.runtime.DisposableEffect(first) { first.there = true; onDispose { first.there = false } }
            val acts = e.phase.needsAttention && !picks.on
            val firstAct = remember { androidx.compose.ui.focus.FocusRequester() }
            Column {
            Row(
                Modifier.fillMaxWidth().padding(vertical = 3.dp).focusProperties { if (acts) down = firstAct }.then(if (first != null) Modifier.focusRequester(first.focus) else Modifier).tvRowTap(12.dp) { onOpen(row) }.padding(horizontal = 13.dp, vertical = 7.5.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(13.5.dp),
            ) {
                if (picks.on) TvTick(row.key in picks)
                dev.arrhub.tv.ui.BakedImage(e.posterUrl, 43.5.dp, 65.25.dp, 4.5.dp)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.5.dp)) {
                    SlimText(e.rowTitle, 15.sp, FontWeight.SemiBold)
                    SlimText(queueFacts(e).joinToString(" · "), 12.sp, FontWeight.Medium, cs.onSurfaceVariant, maxLines = if (e.phase.needsAttention) 2 else 1)
                    if (e.phase in setOf(QueuePhase.DOWNLOADING, QueuePhase.PAUSED, QueuePhase.QUEUED, QueuePhase.WARNING)) SlimBar(e.progress, height = 3.dp)
                }
            }
            // What to do about a download that needs attention, in sight under it.
            if (acts) Row(Modifier.padding(start = 70.dp, top = 3.dp, bottom = 6.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (e.canManualImport) dev.arrhub.tv.ui.TvButton("Import by hand", { onImport(row) }, Modifier.focusRequester(firstAct))
                else dev.arrhub.tv.ui.TvButton("Block and search", { onBlock(row) }, Modifier.focusRequester(firstAct))
                dev.arrhub.tv.ui.TvButton("Remove", { onRemove(row) })
            }
            }
        }
    }
    }
    }
}

/** A queue row's panel on a TV: what can be done, then everything the server says about it. */
@Composable
private fun TvQueueDetails(e: QueueEntry, onDismiss: () -> Unit, onManualImport: () -> Unit, onGrab: () -> Unit, onRemove: () -> Unit, onBlocklistSearch: () -> Unit) =
    AppSheet(onDismiss, e.title) { sheet ->
        val cs = MaterialTheme.colorScheme
        Column(Modifier.padding(start = 9.dp, end = 9.dp, bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (e.detail.isNotBlank()) SlimText(e.detail, 13.5.sp, FontWeight.Medium, cs.onSurfaceVariant, maxLines = 2)
            SlimText(e.phase.label, 13.5.sp, FontWeight.SemiBold, phaseColor(e.phase))
            e.messages.take(4).forEach { SlimText(it, 12.sp, FontWeight.Medium, cs.onSurfaceVariant, maxLines = 3) }
        }
        if (e.canManualImport) SlimRow("Import by hand", { sheet.close(onManualImport) }, glyph = Glyph.Folder)
        if (e.phase == QueuePhase.DELAYED) SlimRow("Grab now", { sheet.close(onGrab) }, glyph = Glyph.Download)
        SlimRow("Block and search", { sheet.close(onBlocklistSearch) }, glyph = Glyph.Block)
        SlimRow("Remove", { sheet.close(onRemove) }, glyph = Glyph.Trash, divider = false)
        Column(Modifier.padding(start = 9.dp, end = 9.dp, top = 12.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            queueDetailRows(e).forEach { (k, v) ->
                if (!v.isNullOrBlank()) Row {
                    SlimText(k, 12.sp, FontWeight.Medium, cs.onSurfaceVariant, Modifier.width(64.dp))
                    SlimText(v, 12.sp, FontWeight.Medium, maxLines = 3)
                }
            }
        }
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
    onBlocklistSearch: () -> Unit,
    onRemove: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val color = phaseColor(e.phase)
    // The mockup's row: a small poster, the title, one grey line of facts and a thin bar while it downloads.
    // Rows that need a hand get their three actions right under them.
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Row(
            Modifier.fillMaxWidth().softTap(Modifier.combinedClickable(onClick = onClick, onLongClick = onLongClick)),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            if (selecting) SelectBadge(picked, onPicture = false)
            Box(Modifier.size(width = 44.dp, height = 66.dp).tvPicture(6.dp).clip(RoundedCornerShape(6.dp)).background(cs.surfaceContainerHigh)) {
                e.posterUrl?.let { coil3.compose.AsyncImage(it, null, contentScale = androidx.compose.ui.layout.ContentScale.Crop, modifier = Modifier.matchParentSize()) }
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(e.rowTitle, style = MaterialTheme.typography.titleMedium.copy(fontSize = 16.sp, fontWeight = FontWeight.SemiBold), maxLines = 1, overflow = TextOverflow.Ellipsis)
                // The tick box takes the room the quality needs; it is back once selecting is done.
                val facts = queueFacts(e).let { if (selecting && it.size > 2) it.drop(1) else it }
                Text(
                    facts.joinToString(" · "), maxLines = 2, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp, fontWeight = FontWeight.Medium),
                    color = cs.onSurfaceVariant,
                )
                if (e.phase in setOf(QueuePhase.DOWNLOADING, QueuePhase.PAUSED, QueuePhase.QUEUED, QueuePhase.WARNING)) {
                    ThinProgress(e.progress, if (e.phase.needsAttention) color else LocalAccent.current, height = 4.dp)
                }
            }
        }
        if (!selecting && e.phase.needsAttention) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (e.canManualImport) InvertedButton("Import by hand", onManualImport, Modifier.weight(1f), fontSize = 13.sp, pad = 4.dp)
                OutlineSlim("Block & search", onBlocklistSearch, Modifier.weight(1f), pad = 4.dp)
                OutlineSlim("Remove", onRemove, Modifier.weight(1f), pad = 4.dp)
            }
        }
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
    Column(Modifier.navigationBarsPadding()) {
        Column(Modifier.padding(horizontal = 20.dp)) {
        Text(e.title, style = MaterialTheme.typography.titleLarge, maxLines = 3, overflow = TextOverflow.Ellipsis)
        if (e.detail.isNotBlank()) Text(e.detail, style = MaterialTheme.typography.bodyMedium)
        Text(e.phase.label, color = phaseColor(e.phase), style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(vertical = 4.dp))
        e.messages.forEach { Text("• $it", style = MaterialTheme.typography.bodySmall) }
        Spacer(Modifier.size(8.dp))
        queueDetailRows(e).forEach { (k, v) ->
            if (!v.isNullOrBlank()) Row(Modifier.padding(vertical = 2.dp)) {
                Text(k, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.width(80.dp))
                Text(v, style = MaterialTheme.typography.bodySmall)
            }
        }
        }
        HorizontalDivider(Modifier.padding(start = 20.dp, end = 20.dp, top = 12.dp), color = MaterialTheme.colorScheme.outlineVariant)
        if (e.canManualImport) {
            SettingsRow("Import by hand", onManualImport, supporting = "Pick the files, check the match, import", icon = dev.arrhub.ui.Glyph.Folder)
        }
        if (e.phase == QueuePhase.DELAYED) {
            SettingsRow("Grab now", onGrab, supporting = "Skip the delay profile and send it to the download client", icon = dev.arrhub.ui.Glyph.Downloads)
        }
        SettingsRow("Block and search", onBlocklistSearch, supporting = "Drop this release and look for a different one", icon = dev.arrhub.ui.Glyph.Block)
        SettingsRow("Remove…", onRemove, titleColor = MaterialTheme.colorScheme.error, icon = dev.arrhub.ui.Glyph.Trash, divider = false)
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
        icon = { Icon(dev.arrhub.ui.Glyph.Trash, null) },
        title = { Text(if (items.size == 1) "Remove from queue" else "Remove ${items.size} from queue") },
        text = {
            Column {
                Text(
                    if (items.size == 1) items[0].releaseName.ifBlank { items[0].title }
                    else items.take(4).joinToString("\n") { it.title } + if (items.size > 4) "\n…and ${items.size - 4} more" else "",
                    style = MaterialTheme.typography.bodySmall,
                )
                if (!allPending) CheckRow("Delete the download too", fromClient) { fromClient = it }
                CheckRow("Blocklist ${if (items.size == 1) "this release" else "these releases"}", blocklist) { blocklist = it }
                if (blocklist) CheckRow("Don't search for a replacement", skipRedownload) { skipRedownload = it }
            }
        },
        confirmButton = {
            TextButton(danger = true, onClick = { onConfirm(RemoveOptions(fromClient, blocklist, blocklist && skipRedownload)) }, contentPadding = TextButtonPadding) {
                DangerLabel("Remove")
            }
        },
        dismissButton = { TextButton(onClick = onDismiss, contentPadding = TextButtonPadding) { ButtonLabel("Cancel") } },
    )
}

@Composable
fun CheckRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().softTap(Modifier.clickable { onChange(!checked) }), verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked, onChange)
        Text(label, style = MaterialTheme.typography.bodyMedium)
    }
}

/** Pull down to refresh on a phone. On a TV a plain box: the remote's scrolling would drag the circle into view. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PullBox(pull: Boolean, refreshing: Boolean, onRefresh: () -> Unit, modifier: Modifier, content: @Composable androidx.compose.foundation.layout.BoxScope.() -> Unit) {
    if (pull) PullToRefreshBox(isRefreshing = refreshing, onRefresh = onRefresh, modifier = modifier, content = content)
    else Box(modifier, content = content)
}
