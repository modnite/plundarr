package dev.arrhub.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.arrhub.api.ArrApiException
import dev.arrhub.api.ArrJson
import dev.arrhub.api.IndexerTest
import dev.arrhub.api.ProwlarrCategory
import dev.arrhub.api.ProwlarrClient
import dev.arrhub.api.ProwlarrHealth
import dev.arrhub.api.ProwlarrIndexer
import dev.arrhub.api.ProwlarrRelease
import dev.arrhub.api.formatBytesPublic
import dev.arrhub.api.str
import dev.arrhub.auth.ArrService
import dev.arrhub.auth.ServerConfig
import kotlinx.coroutines.launch
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private enum class ProwlarrTab(val label: String) { SEARCH("Search"), INDEXERS("Indexers") }

private enum class ReleaseSort(val label: String) { SEEDERS("Seeders"), NEWEST("Newest"), SIZE("Size") }

/**
 * Prowlarr: search every indexer at once and grab a release, or check, test and switch indexers.
 * [onBack] is null on TV, where this sits inside the side menu instead of over the app.
 */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun ProwlarrScreen(config: ServerConfig, onBack: (() -> Unit)?) {
    val client = remember(config) { ProwlarrClient(config) }
    var tab by rememberSaveable { mutableStateOf(ProwlarrTab.SEARCH) }
    val snackbar = remember { SnackbarHostState() }
    Scaffold(
        topBar = { if (onBack != null) BackHeader("Prowlarr", onBack) },
        snackbarHost = { SnackbarHost(snackbar) },
        containerColor = MaterialTheme.colorScheme.background,
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            Row(Modifier.padding(horizontal = 16.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ProwlarrTab.entries.forEach { t ->
                    FilterChip(selected = tab == t, onClick = { tab = t }, label = { ButtonLabel(t.label) })
                }
            }
            when (tab) {
                ProwlarrTab.SEARCH -> ReleaseSearch(client, snackbar)
                ProwlarrTab.INDEXERS -> IndexerList(client, snackbar)
            }
        }
    }
}

// ---- Search ----

@OptIn(ExperimentalLayoutApi::class, androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
private fun ReleaseSearch(client: ProwlarrClient, snackbar: SnackbarHostState) {
    var term by rememberSaveable { mutableStateOf("") }
    var submitted by rememberSaveable { mutableStateOf("") }
    var category by rememberSaveable { mutableStateOf(ProwlarrCategory.ALL) }
    var sort by rememberSaveable { mutableStateOf(ReleaseSort.SEEDERS) }
    var open by remember { mutableStateOf<ProwlarrRelease?>(null) }
    val grabbed = remember { mutableStateMapOf<String, Boolean>() }
    val focus = LocalFocusManager.current
    val scope = rememberCoroutineScope()
    val results = rememberLoader(client, submitted, category) {
        if (submitted.isBlank()) emptyList() else client.search(submitted, category)
    }

    Column {
        PillSearchField(
            value = term, onValueChange = { term = it },
            placeholder = "Search all indexers",
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            onSearch = { submitted = term.trim(); focus.clearFocus() },
        )
        FlowRow(
            Modifier.padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ProwlarrCategory.entries.forEach { c ->
                FilterChip(selected = category == c, onClick = { category = c }, label = { ButtonLabel(c.label) })
            }
            // One chip that steps through the sort orders, so the row stays short.
            FilterChip(
                selected = false,
                onClick = { sort = ReleaseSort.entries[(sort.ordinal + 1) % ReleaseSort.entries.size] },
                label = { ButtonLabel("Sort: ${sort.label}") },
            )
        }
        if (submitted.isBlank()) {
            EmptyBox("Search every indexer in Prowlarr at once. Grab sends a release to the download client set up in Prowlarr.")
        } else {
            LoadContent(results) { list ->
                val sorted = when (sort) {
                    ReleaseSort.SEEDERS -> list.sortedByDescending { it.seeders ?: -1 }
                    ReleaseSort.NEWEST -> list.sortedBy { it.ageHours ?: Double.MAX_VALUE }
                    ReleaseSort.SIZE -> list.sortedByDescending { it.size }
                }
                if (sorted.isEmpty()) EmptyBox("No releases for \"$submitted\".")
                else LazyColumn {
                    item {
                        Text(
                            "${sorted.size} results from ${sorted.map { it.indexer }.distinct().size} indexers",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                        )
                    }
                    itemsIndexed(sorted) { _, r ->
                        ReleaseRow(r, grabbed[r.guid] == true) { open = r }
                        HorizontalDivider()
                    }
                    item { Spacer(Modifier.padding(bottom = 24.dp)) }
                }
            }
        }
    }

    open?.let { r ->
        var busy by remember(r) { mutableStateOf(false) }
        val uri = LocalUriHandler.current
        AlertDialog(
            onDismissRequest = { if (!busy) open = null },
            title = { Text(r.title, maxLines = 4, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(r.indexer)
                    Text(releaseFacts(r), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (r.categories.isNotEmpty()) Text(r.categories.take(3).joinToString(", "), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !busy && grabbed[r.guid] != true,
                    contentPadding = TextButtonPadding,
                    onClick = {
                        busy = true
                        scope.launch {
                            val msg = try {
                                client.grab(r); grabbed[r.guid] = true; "Sent to the download client"
                            } catch (e: Exception) {
                                grabError(e)
                            }
                            busy = false; open = null
                            snackbar.showSnackbar(msg)
                        }
                    },
                ) {
                    if (busy) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    else ButtonLabel(if (grabbed[r.guid] == true) "Grabbed" else "Grab")
                }
            },
            dismissButton = {
                Row {
                    r.infoUrl?.takeIf { it.startsWith("http") }?.let { url ->
                        TextButton(onClick = { runCatching { uri.openUri(url) } }, contentPadding = TextButtonPadding) { ButtonLabel("Open page") }
                    }
                    TextButton(onClick = { open = null }, enabled = !busy, contentPadding = TextButtonPadding) { ButtonLabel("Close") }
                }
            },
        )
    }
}

@Composable
private fun ReleaseRow(r: ProwlarrRelease, grabbed: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(r.title, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(
                r.indexer + " · " + releaseFacts(r),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
        if (grabbed) {
            Spacer(Modifier.width(8.dp))
            Icon(Icons.Filled.CheckCircle, "Grabbed", tint = MaterialTheme.colorScheme.primary)
        }
    }
}

private fun releaseFacts(r: ProwlarrRelease): String = listOfNotNull(
    formatBytesPublic(r.size),
    r.ageHours?.let(::formatAge),
    if (r.protocol == "torrent") "${r.seeders ?: 0} seeders" else null,
    r.grabs?.takeIf { it > 0 }?.let { "$it grabs" },
).joinToString(" · ")

private fun formatAge(hours: Double): String = when {
    hours < 1 -> "now"
    hours < 48 -> "${hours.toInt()}h"
    hours < 24 * 60 -> "${(hours / 24).toInt()}d"
    hours < 24 * 730 -> "${(hours / 24 / 30).toInt()}mo"
    else -> "${(hours / 24 / 365).toInt()}y"
}

/** Prowlarr explains failed grabs in a JSON "message"; show that instead of the raw body. */
private fun grabError(e: Exception): String {
    val api = e as? ArrApiException ?: return "Grab failed: ${e.message}"
    val msg = runCatching { (ArrJson.parseToJsonElement(api.body) as? kotlinx.serialization.json.JsonObject)?.str("message") }.getOrNull()
    return "Grab failed: " + (msg ?: api.message ?: "HTTP ${api.code}") +
        if (api.code in 400..599 && msg == null) ". Check that Prowlarr has a download client." else ""
}

// ---- Indexers ----

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun IndexerList(client: ProwlarrClient, snackbar: SnackbarHostState) {
    val loader = rememberLoader(client) { client.indexers() }
    val health = rememberLoader(client) { runCatching { client.health() }.getOrDefault(emptyList()) }
    val apps = rememberLoader(client) { runCatching { client.apps() }.getOrDefault(emptyList()) }
    val tests = remember(client) { mutableStateMapOf<Int, IndexerTest>() }
    val toggling = remember(client) { mutableStateMapOf<Int, Boolean>() }
    var testing by remember { mutableStateOf(false) }
    var syncing by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    fun reloadAll() { loader.reload(); health.reload() }

    LoadContent(loader) { list ->
        LazyColumn(Modifier.fillMaxSize()) {
            val warnings = health.state.let { if (it is Load.Ok) it.value else emptyList() }
            if (warnings.isNotEmpty()) item { HealthCard(warnings) }
            item {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    val on = list.count { it.enabled }
                    val paused = list.count { it.disabledTill != null }
                    Text(
                        "${list.size} indexers · $on on" + if (paused > 0) " · $paused paused" else "",
                        style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilledTonalButton(
                            enabled = !testing, contentPadding = ButtonPadding,
                            onClick = {
                                testing = true
                                scope.launch {
                                    val msg = runCatching { client.testAll() }.fold(
                                        { r ->
                                            tests.clear(); r.forEach { tests[it.id] = it }
                                            val bad = r.count { !it.ok }
                                            if (bad == 0) "All ${r.size} indexers passed" else "$bad of ${r.size} failed"
                                        },
                                        { "Test failed: ${it.message}" },
                                    )
                                    testing = false
                                    reloadAll()
                                    snackbar.showSnackbar(msg)
                                }
                            },
                        ) {
                            if (testing) { CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp); Spacer(Modifier.width(8.dp)) }
                            ButtonLabel(if (testing) "Testing" else "Test all")
                        }
                        FilledTonalButton(
                            enabled = !syncing, contentPadding = ButtonPadding,
                            onClick = {
                                syncing = true
                                scope.launch {
                                    val msg = runCatching { client.syncApps() }.fold({ "Sync started" }, { "Sync failed: ${it.message}" })
                                    syncing = false
                                    snackbar.showSnackbar(msg)
                                }
                            },
                        ) { ButtonLabel("Sync apps") }
                        FilledTonalButton(onClick = { reloadAll(); apps.reload() }, contentPadding = ButtonPadding) {
                            Icon(Icons.Filled.Refresh, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); ButtonLabel("Refresh")
                        }
                    }
                }
            }
            if (list.isEmpty()) item { Text("No indexers yet. Add them in Prowlarr's web page.", Modifier.padding(16.dp)) }
            items(list, key = { it.id }) { ix ->
                IndexerRow(
                    ix, tests[ix.id], busy = toggling[ix.id] == true,
                    onToggle = { on ->
                        toggling[ix.id] = true
                        scope.launch {
                            runCatching { client.setEnabled(ix, on) }
                                .onFailure { snackbar.showSnackbar("Couldn't change ${ix.name}: ${it.message}") }
                            toggling.remove(ix.id)
                            loader.reload()
                        }
                    },
                )
                HorizontalDivider()
            }
            val appList = apps.state.let { if (it is Load.Ok) it.value else emptyList() }
            if (appList.isNotEmpty()) item {
                Text(
                    "Synced to " + appList.joinToString(", ") { it.name },
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(16.dp),
                )
            }
            item { Spacer(Modifier.padding(bottom = 24.dp)) }
        }
    }
}

@Composable
private fun HealthCard(items: List<ProwlarrHealth>) {
    val cs = MaterialTheme.colorScheme
    Column(
        Modifier.padding(horizontal = 16.dp, vertical = 8.dp).fillMaxWidth()
            .background(cs.errorContainer, RoundedCornerShape(16.dp)).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        items.forEach { h ->
            Row(verticalAlignment = Alignment.Top) {
                Icon(if (h.type == "error") Icons.Filled.Error else Icons.Filled.Warning, null, Modifier.size(18.dp), tint = cs.onErrorContainer)
                Spacer(Modifier.width(8.dp))
                Text(h.message, style = MaterialTheme.typography.bodySmall, color = cs.onErrorContainer)
            }
        }
    }
}

private val timeFmt = DateTimeFormatter.ofPattern("EEE HH:mm").withZone(ZoneId.systemDefault())

@Composable
private fun IndexerRow(ix: ProwlarrIndexer, test: IndexerTest?, busy: Boolean, onToggle: (Boolean) -> Unit) {
    val cs = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 12.dp, top = 10.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    ix.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    color = if (ix.enabled) cs.onSurface else cs.onSurfaceVariant, modifier = Modifier.weight(1f, fill = false),
                )
                if (test != null) {
                    Spacer(Modifier.width(6.dp))
                    Icon(
                        if (test.ok) Icons.Filled.CheckCircle else Icons.Filled.Error,
                        if (test.ok) "Test passed" else "Test failed", Modifier.size(16.dp),
                        tint = if (test.ok) Color(0xFF3DBE6B) else cs.error,
                    )
                }
            }
            Text(
                listOfNotNull(
                    ix.protocol.replaceFirstChar { it.uppercase() },
                    ix.privacy?.let { privacyLabel(it) },
                    "${ix.queries} queries",
                    "${ix.grabs} grabs",
                    ix.avgResponseMs?.let { "$it ms" },
                ).joinToString(" · "),
                style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            when {
                test?.ok == false -> Text(test.problem ?: "Test failed", style = MaterialTheme.typography.bodySmall, color = cs.error, maxLines = 2, overflow = TextOverflow.Ellipsis)
                ix.disabledTill != null -> Text("Paused after errors until ${timeFmt.format(ix.disabledTill)}", style = MaterialTheme.typography.bodySmall, color = cs.error)
            }
        }
        Box(Modifier.size(width = 64.dp, height = 48.dp), contentAlignment = Alignment.Center) {
            if (busy) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
            else AppSwitch(checked = ix.enabled, onCheckedChange = onToggle)
        }
    }
}

private fun privacyLabel(p: String) = when (p) {
    "public" -> "Public"
    "semiPrivate" -> "Semi-private"
    "private" -> "Private"
    else -> null
}

/** Prowlarr's colour, for the header button. */
val ProwlarrAccent get() = ArrService.PROWLARR.accent()
