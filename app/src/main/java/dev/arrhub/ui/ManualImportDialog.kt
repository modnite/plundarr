package dev.arrhub.ui

import dev.arrhub.tv.tvTextInput
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import dev.arrhub.api.ArrClient
import dev.arrhub.api.EpisodeRef
import dev.arrhub.api.ImportCandidate
import dev.arrhub.api.MediaItem
import dev.arrhub.api.QueueEntry
import dev.arrhub.api.formatBytes
import dev.arrhub.auth.ArrService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private enum class ImportMode(val api: String, val label: String) { AUTO("auto", "Auto"), MOVE("move", "Move"), COPY("copy", "Copy") }

/**
 * Manual import for one or more queue items, like the server's own "Interactive Import":
 * lists the files in each download, shows what each matched (and why it was rejected),
 * lets you fix the match, then sends one ManualImport command for everything selected.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ManualImportDialog(client: ArrClient, entries: List<QueueEntry>, onDismiss: () -> Unit, onImported: (count: Int, commandId: Int?) -> Unit) {
    val files = remember { mutableStateListOf<ImportCandidate>() }
    val owner = remember { mutableStateListOf<Int>() }          // index into entries for each file
    val checked = remember { mutableStateListOf<Boolean>() }
    val failures = remember { mutableStateListOf<String>() }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var mode by remember { mutableStateOf(ImportMode.AUTO) }
    var busy by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<Int?>(null) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(entries.map { it.id }) {
        val results = coroutineScope {
            entries.map { e -> async { e to runCatching { client.manualImportCandidates(e) } } }.awaitAll()
        }
        files.clear(); owner.clear(); checked.clear(); failures.clear()
        results.forEachIndexed { idx, (e, r) ->
            r.onSuccess { list ->
                files.addAll(list); owner.addAll(List(list.size) { idx }); checked.addAll(list.map { it.matched })
            }.onFailure { ex ->
                if (ex is CancellationException) throw ex
                failures += "${e.title}: ${ex.message}"
            }
        }
        loading = false
    }

    val ready = files.indices.filter { checked.getOrElse(it) { false } && files[it].matched }
    val matchedCount = files.count { it.matched }

    Dialog(onDismissRequest = { if (!busy) onDismiss() }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            Scaffold(
                topBar = {
                    TopAppBar(
                        title = {
                            Text(if (entries.size == 1) "Manual import" else "Manual import · ${entries.size} downloads", maxLines = 1)
                        },
                        navigationIcon = { IconButton(onClick = onDismiss, enabled = !busy) { Icon(Icons.Filled.Close, "Close") } },
                    )
                },
                bottomBar = {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                            ImportMode.entries.forEachIndexed { i, m ->
                                SegmentedButton(
                                    selected = mode == m, onClick = { mode = m },
                                    shape = SegmentedButtonDefaults.itemShape(i, ImportMode.entries.size),
                                ) { ButtonLabel(m.label) }
                            }
                        }
                        error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                        Button(
                            modifier = Modifier.fillMaxWidth(),
                            enabled = !busy && ready.isNotEmpty(),
                            onClick = {
                                busy = true; error = null
                                scope.launch {
                                    val started = System.currentTimeMillis()
                                    runCatching { client.manualImport(ready.map { files[it] }, mode.api) }
                                        .onSuccess { onImported(ready.size, it) }
                                        .onFailure { ex ->
                                            // The request may have reached the server even though we got an error
                                            // (e.g. a timeout). Look for a ManualImport queued since we pressed Import.
                                            delay(1_500)
                                            val accepted = runCatching { client.recentCommands("ManualImport") }.getOrNull()
                                                ?.firstOrNull { (it.queuedAt?.toEpochMilli() ?: 0) >= started - 5_000 }
                                            if (accepted != null) onImported(ready.size, accepted.id)
                                            else { error = (ex.message ?: "Import failed") + " (nothing was started on the server)"; busy = false }
                                        }
                                }
                            }, contentPadding = ButtonPadding) { ButtonLabel(if (busy) "Importing…" else "Import ${ready.size} file${if (ready.size == 1) "" else "s"}") }
                    }
                },
            ) { padding ->
                Box(Modifier.padding(padding).fillMaxSize()) {
                    when {
                        loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                        files.isEmpty() -> EmptyBox(
                            (failures + "The server found no importable files in ${if (entries.size == 1) "this download" else "these downloads"}.").joinToString("\n"),
                        )
                        else -> LazyColumn(contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            item {
                                val allOn = ready.size == matchedCount && matchedCount > 0
                                CheckRow("Select all matched files ($matchedCount of ${files.size})", allOn) { on ->
                                    files.indices.forEach { checked[it] = on && files[it].matched }
                                }
                            }
                            failures.forEach { f ->
                                item { Text(f, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                            }
                            entries.forEachIndexed { idx, e ->
                                val mine = files.indices.filter { owner[it] == idx }
                                if (mine.isEmpty()) return@forEachIndexed
                                item(key = "h${e.id}") {
                                    val on = mine.filter { files[it].matched }.let { m -> m.isNotEmpty() && m.all { checked[it] } }
                                    Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                                        Checkbox(on, { v -> mine.forEach { checked[it] = v && files[it].matched } })
                                        Column(Modifier.weight(1f)) {
                                            Text(e.title, style = MaterialTheme.typography.titleSmall)
                                            Text(
                                                e.releaseName, style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                    }
                                }
                                mine.forEach { i ->
                                    item(key = "f$i") {
                                        CandidateCard(
                                            client.service, files[i], checked.getOrElse(i) { false },
                                            onCheck = { checked[i] = it },
                                            onEdit = { editing = i },
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    editing?.let { i ->
        MatchPicker(
            client = client,
            current = files[i],
            onDismiss = { editing = null },
            onPicked = { updated -> files[i] = updated; checked[i] = updated.matched; editing = null },
        )
    }
}

@Composable
private fun CandidateCard(service: ArrService, f: ImportCandidate, checked: Boolean, onCheck: (Boolean) -> Unit, onEdit: () -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Row(Modifier.padding(8.dp), verticalAlignment = Alignment.Top) {
            Checkbox(checked, onCheck, enabled = f.matched)
            Column(Modifier.weight(1f).padding(top = 4.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(f.relativePath, style = MaterialTheme.typography.bodyMedium, maxLines = 3, overflow = TextOverflow.Ellipsis)
                Text(
                    listOfNotNull(formatBytes(f.size), f.qualityName, f.releaseGroup).joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                val match = when (service) {
                    ArrService.RADARR -> f.movieTitle
                    ArrService.SONARR -> f.seriesTitle?.let { s ->
                        if (f.episodes.isEmpty()) "$s · no episode" else "$s · " + f.episodes.joinToString(", ") { "S%02dE%02d".format(it.season, it.number) }
                    }
                    ArrService.PROWLARR -> null
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Icon(
                        if (f.matched) Icons.Filled.CheckCircle else Icons.Filled.Warning, null,
                        tint = if (f.matched) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                    )
                    Text(match ?: "Not matched", style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f))
                    TextButton(onClick = onEdit, contentPadding = TextButtonPadding) { ButtonLabel(if (f.matched) "Change" else "Match") }
                }
                f.rejections.forEach {
                    Text("• $it", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
            }
        }
    }
}

/** Pick the movie (Radarr) or series + episodes (Sonarr) a file belongs to. */
@Composable
private fun MatchPicker(client: ArrClient, current: ImportCandidate, onDismiss: () -> Unit, onPicked: (ImportCandidate) -> Unit) {
    val library = rememberLoader(client) { client.library() }
    var query by remember { mutableStateOf("") }
    var series by remember { mutableStateOf<MediaItem?>(null) }

    if (client.service == ArrService.SONARR && series != null) {
        EpisodePicker(client, series!!, current, onBack = { series = null }, onPicked = onPicked)
        return
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (client.service == ArrService.RADARR) "Which movie?" else "Which series?") },
        text = {
            Column {
                run { val tvSrc = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }; OutlinedTextField(query, { query = it }, singleLine = true, placeholder = { Text("Filter") }, modifier = Modifier.fillMaxWidth().tvTextInput(tvSrc), keyboardOptions = dev.arrhub.tv.tvKeyboard(), interactionSource = tvSrc) }
                Box(Modifier.heightIn(max = 380.dp)) {
                    LoadContent(library) { all ->
                        val shown = all.filter { query.isBlank() || it.title.contains(query, true) }.take(200)
                        LazyColumn {
                            items(shown, key = { it.id ?: it.title.hashCode() }) { m ->
                                Text(
                                    titleWithYear(m.title, m.year),
                                    Modifier.fillMaxWidth().clickable {
                                        if (client.service == ArrService.RADARR) {
                                            onPicked(current.copy(movieId = m.id, movieTitle = m.title))
                                        } else {
                                            series = m
                                        }
                                    }.padding(vertical = 10.dp),
                                )
                                HorizontalDivider()
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss, contentPadding = TextButtonPadding) { ButtonLabel("Cancel") } },
    )
}

@Composable
private fun EpisodePicker(client: ArrClient, series: MediaItem, current: ImportCandidate, onBack: () -> Unit, onPicked: (ImportCandidate) -> Unit) {
    val sid = series.id ?: return
    val episodes = rememberLoader(client, sid) { client.episodes(sid) }
    val picked = remember { mutableStateListOf<Int>().apply { if (current.seriesId == sid) addAll(current.episodes.map { it.id }) } }

    AlertDialog(
        onDismissRequest = onBack,
        title = { Text(series.title) },
        text = {
            Box(Modifier.heightIn(max = 420.dp)) {
                LoadContent(episodes) { all ->
                    LazyColumn {
                        items(all, key = { it.id }) { ep: EpisodeRef ->
                            CheckRow(ep.label + if (ep.hasFile) " (has file)" else "", ep.id in picked) { on ->
                                if (on) picked += ep.id else picked -= ep.id
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = picked.isNotEmpty(),
                onClick = {
                    @Suppress("UNCHECKED_CAST") val all = (episodes.state as? Load.Ok<List<EpisodeRef>>)?.value.orEmpty()
                    val eps = all.filter { it.id in picked }
                    onPicked(current.copy(seriesId = sid, seriesTitle = series.title, seasonNumber = eps.firstOrNull()?.season, episodes = eps))
                }, contentPadding = TextButtonPadding) { ButtonLabel("Use ${picked.size} episode${if (picked.size == 1) "" else "s"}") }
        },
        dismissButton = { TextButton(onClick = onBack, contentPadding = TextButtonPadding) { ButtonLabel("Back") } },
    )
}
