package dev.arrhub.ui

import androidx.compose.ui.unit.sp
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.background
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import dev.arrhub.api.ArrClient
import dev.arrhub.api.QueuePhase
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

/**
 * What the Queue tab's badge shows. [serious] = failed or import blocked (red), otherwise amber.
 * [reason] says what needs attention, e.g. "2 import blocked", so the Queue screen can explain a badge
 * raised by the server that isn't selected.
 */
data class QueueSummary(
    val downloading: Int = 0, val attention: Int = 0, val serious: Boolean = false, val reason: String = "",
    /** How far each movie or show that is downloading has come, in percent, by its library id. */
    val percent: Map<Int, Int> = emptyMap(),
)

/** "2 import blocked · 1 failed", most common first. */
internal fun attentionReason(phases: List<QueuePhase>): String =
    phases.filter { it.needsAttention }.groupingBy { it }.eachCount().entries
        .sortedByDescending { it.value }
        .joinToString(" · ") { (p, n) -> "$n ${p.label.lowercase()}" }

private val SERIOUS = setOf(QueuePhase.FAILED, QueuePhase.FAILED_PENDING, QueuePhase.IMPORT_BLOCKED)

/**
 * Tells the libraries to reload when something changed on a server: a title was added, a release was
 * grabbed (it joins the queue), or a download was imported (it leaves the queue). Every queue read in
 * the app reports here, so the libraries follow the queue within seconds.
 */
object LibraryRefresh {
    private val _requests = kotlinx.coroutines.flow.MutableStateFlow<Map<dev.arrhub.auth.ArrService, Int>>(emptyMap())
    /** A counter per server; it goes up each time that server's library should reload. */
    val requests: kotlinx.coroutines.flow.StateFlow<Map<dev.arrhub.auth.ArrService, Int>> = _requests
    private val seen = HashMap<dev.arrhub.auth.ArrService, Set<String>>()

    fun request(service: dev.arrhub.auth.ArrService) {
        _requests.value = _requests.value + (service to ((_requests.value[service] ?: 0) + 1))
    }

    /** A fresh read of [service]'s queue: reloads the library if an item joined, left or finished importing. */
    fun queueSeen(service: dev.arrhub.auth.ArrService, entries: List<dev.arrhub.api.QueueEntry>) {
        val now = entries.mapTo(HashSet()) { e ->
            e.id.toString() + if (e.phase == QueuePhase.IMPORTED || e.phase == QueuePhase.COMPLETED) "+" else ""
        }
        val changed = synchronized(seen) {
            val before = seen.put(service, now)
            before != null && before != now
        }
        if (changed) request(service)
    }
}

/** Reloads [loader] in the background whenever [LibraryRefresh] asks for [service]'s library. */
@Composable
fun RefreshOnQueueChange(service: dev.arrhub.auth.ArrService, loader: Loader<*>?) {
    if (loader == null) return
    val requests by LibraryRefresh.requests.collectAsState()
    val n = requests[service] ?: 0
    val current by androidx.compose.runtime.rememberUpdatedState(loader)
    // Several changes close together (a season pack, "Upgrade all") make one reload.
    LaunchedEffect(n) { if (n > 0) { delay(1_500); current.refresh() } }
}

/** Light background poll (every 10 s while the app is open) so the badge, and the libraries, stay current on any tab. */
@Composable
fun rememberQueueSummary(client: ArrClient): QueueSummary {
    var summary by remember(client) { mutableStateOf(QueueSummary()) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(client) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                try {
                    val q = client.queue()
                    LibraryRefresh.queueSeen(client.service, q)
                    summary = QueueSummary(
                        downloading = q.count { it.phase == QueuePhase.DOWNLOADING },
                        attention = q.count { it.phase.needsAttention },
                        serious = q.any { it.phase in SERIOUS },
                        reason = attentionReason(q.map { it.phase }),
                        percent = q.filter { it.phase == QueuePhase.DOWNLOADING && it.mediaId != null }.groupBy { it.mediaId!! }
                            .mapValues { (_, l) -> l.sumOf { it.size }.let { all -> if (all > 0) ((all - l.sumOf { it.sizeLeft }) * 100 / all).toInt().coerceIn(0, 99) else 0 } },
                    )
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // Keep the last known badge; the Queue screen itself reports connection problems.
                }
                delay(10_000)
            }
        }
    }
    return summary
}

/**
 * Queue icon with one count bubble per server in its own colour (yellow = Radarr, blue = Sonarr),
 * e.g. a yellow 3 means Radarr is downloading 3 movies, plus a warning triangle when something needs you.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QueueTabIcon(icon: ImageVector, summaries: List<Pair<Color, QueueSummary>>) {
    val attention = summaries.sumOf { it.second.attention }
    val serious = summaries.any { it.second.serious }
    val active = summaries.filter { it.second.downloading > 0 }
    BadgedBox(
        badge = {
            if (active.isNotEmpty() || attention > 0) {
                Row(horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (attention > 0) {
                        Icon(
                            dev.arrhub.ui.Glyph.Warning,
                            contentDescription = "$attention need attention",
                            modifier = Modifier.size(14.dp),
                            tint = if (serious) MaterialTheme.colorScheme.error else Color(0xFFE69500),
                        )
                    }
                    active.forEach { (color, sum) ->
                        Badge(containerColor = color, contentColor = Color.Black) {
                            Text(if (sum.downloading > 99) "99+" else "${sum.downloading}")
                        }
                    }
                }
            }
        },
    ) {
        Icon(icon, contentDescription = null)
    }
}

/**
 * The queue badge on its own (for the phone's round Activity button): a warning triangle when something
 * needs you, then one count per server in its own colour (yellow = Radarr, blue = Sonarr). Nothing when idle.
 */
@Composable
fun QueueBadges(summaries: List<Pair<Color, QueueSummary>>, modifier: Modifier = Modifier) {
    // One count bubble, as in the mockups: what is downloading plus what needs a hand. It turns red (or amber)
    // while something needs attention, so that still shows at a glance.
    val attention = summaries.sumOf { it.second.attention }
    val serious = summaries.any { it.second.serious }
    val downloading = summaries.sumOf { it.second.downloading }
    val total = downloading + attention
    if (total == 0) return
    val fill = when {
        attention > 0 && serious -> Color(0xFFF2557A)
        attention > 0 -> Color(0xFFFF9F43)
        else -> LocalAccent.current
    }
    val label = buildString {
        if (downloading > 0) append("$downloading downloading")
        if (attention > 0) { if (isNotEmpty()) append(", "); append("$attention need attention") }
    }
    Box(
        modifier.heightIn(min = 18.dp).background(fill, androidx.compose.foundation.shape.RoundedCornerShape(9.dp)).padding(horizontal = 5.dp)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Text(if (total > 99) "99+" else "$total", color = Color(0xFF0B0B10), maxLines = 1,
            style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold))
    }
}
