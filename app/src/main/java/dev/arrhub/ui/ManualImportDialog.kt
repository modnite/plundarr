package dev.arrhub.ui

import dev.arrhub.tv.tvTextInput
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.width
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
import dev.arrhub.ui.AlertDialog
import dev.arrhub.ui.Button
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
import dev.arrhub.ui.TextButton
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
import androidx.compose.foundation.background
import androidx.compose.ui.unit.sp
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.foundation.layout.size
import androidx.compose.ui.text.font.FontWeight
import dev.arrhub.api.qualities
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

    val send = {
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
        Unit
    }
    var ask by remember { mutableStateOf<ImportAsk?>(null) }
    if (!dev.arrhub.tv.LocalIsTv.current) FullPage({ if (!busy) onDismiss() }) {
        SlimPage("Import by hand", { if (!busy) onDismiss() }, "Activity", sub = if (entries.size > 1) "${entries.size} downloads" else null, foot = {
            MainButton(if (busy) "Importing…" else if (files.size > 1) "Import ${plural(ready.size, "file")}" else "Import", send, icon = Glyph.Import, enabled = !busy && ready.isNotEmpty())
            SideButton("Cancel", onDismiss, enabled = !busy)
        }) {
            when {
                loading -> { ProgressBar(Modifier.fillMaxWidth().padding(vertical = 14.dp)); Prose("Looking through the download.") }
                files.isEmpty() -> Prose((failures + "There is no video to import in ${if (entries.size == 1) "this download" else "these downloads"}.").joinToString("\n"))
                else -> {
                    failures.forEach { Prose(it, Modifier.padding(bottom = 8.dp), 15.sp, MaterialTheme.colorScheme.error) }
                    if (files.size > 1) SlimSwitchRow("Every file that has a match", ready.size == matchedCount && matchedCount > 0, { on -> files.indices.forEach { checked[it] = on && files[it].matched } }, sub = "$matchedCount of ${files.size} files")
                    files.indices.forEach { i ->
                        if (i > 0) androidx.compose.foundation.layout.Spacer(Modifier.height(22.dp))
                        ImportFile(client.service, entries[owner[i]], files[i], checked.getOrElse(i) { false }, { checked[i] = it }) { what -> editing = i; ask = what }
                    }
                    error?.let { Prose(it, Modifier.padding(top = 10.dp), 15.sp, MaterialTheme.colorScheme.error) }
                    SlimHeading("When importing", bottom = 8.dp)
                    SegmentedSwitch(listOf("Let ${client.service.displayName} decide", "Move", "Copy"), ImportMode.entries.indexOf(mode), { mode = ImportMode.entries[it] }, fontSize = 15.sp)
                }
            }
        }
        editing?.let { i ->
            val done = { editing = null; ask = null }
            val picked = { f: ImportCandidate -> files[i] = f; checked[i] = f.matched; done() }
            when (ask) {
                ImportAsk.QUALITY -> QualityPicker(client, files[i], done, picked)
                ImportAsk.TITLE -> TitlePicker(client, files[i], done, picked)
                ImportAsk.EPISODE -> EpisodePages(client, files[i].seriesId ?: 0, files[i].seriesTitle.orEmpty(), files[i], done, picked)
                null -> {}
            }
        }
    } else FullPage({ if (!busy) onDismiss() }) {
        run {
            // The mockup's page: back header, a soft card per file with its match as plain rows,
            // "When importing" as a segmented switch, then Import and Cancel at the bottom.
            // A TV keeps its wider margins, and puts the two buttons side by side to leave the height to the files.
            val isTv = dev.arrhub.tv.LocalIsTv.current
            Column(Modifier.fillMaxSize().padding(horizontal = if (isTv) 28.dp else 0.dp)) {
                BackHeader(if (entries.size == 1) "Import by hand" else "Import by hand · ${entries.size} downloads", { if (!busy) onDismiss() })
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    when {
                        loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                        files.isEmpty() -> EmptyBox(
                            (failures + "The server found no importable files in ${if (entries.size == 1) "this download" else "these downloads"}.").joinToString("\n"),
                        )
                        else -> LazyColumn(contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            if (files.size > 1) item {
                                val allOn = ready.size == matchedCount && matchedCount > 0
                                SwitchLine("All matched files ($matchedCount of ${files.size})", allOn, { on ->
                                    files.indices.forEach { checked[it] = on && files[it].matched }
                                })
                            }
                            failures.forEach { f ->
                                item { Text(f, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                            }
                            entries.forEachIndexed { idx, e ->
                                val mine = files.indices.filter { owner[it] == idx }
                                if (mine.isEmpty()) return@forEachIndexed
                                if (entries.size > 1) item(key = "h${e.id}") {
                                    Column(Modifier.padding(top = 8.dp)) {
                                        Text(e.title, style = MaterialTheme.typography.titleSmall)
                                        Text(e.releaseName, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                }
                                mine.forEach { i ->
                                    item(key = "f$i") {
                                        CandidateCard(
                                            client.service, files[i], checked.getOrElse(i) { false },
                                            selectable = files.size > 1,
                                            onCheck = { checked[i] = it },
                                            onEdit = { editing = i },
                                        )
                                    }
                                }
                            }
                            item {
                                SectionLabel("When importing", Modifier.padding(top = 8.dp, bottom = 4.dp))
                                SegmentedSwitch(ImportMode.entries.map { it.label }, ImportMode.entries.indexOf(mode), { mode = ImportMode.entries[it] })
                            }
                        }
                    }
                }
                Column(
                    Modifier.navigationBarsPadding().padding(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 20.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                    val wide = if (isTv) Modifier.width(240.dp) else Modifier.fillMaxWidth()
                    val buttons: @Composable () -> Unit = {
                        Button(
                            modifier = wide.height(if (isTv) 48.dp else 52.dp),
                            enabled = !busy && ready.isNotEmpty(),
                            onClick = send, contentPadding = ButtonPadding,
                        ) { ButtonLabel(if (busy) "Importing…" else if (files.size > 1) "Import ${ready.size} file${if (ready.size == 1) "" else "s"}" else "Import") }
                        OutlinedButton(onClick = onDismiss, enabled = !busy, modifier = wide.height(48.dp), contentPadding = ButtonPadding) { ButtonLabel("Cancel") }
                    }
                    if (isTv) Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) { buttons() } else buttons()
                }
            }
        }
    }

    if (dev.arrhub.tv.LocalIsTv.current) editing?.let { i ->
        MatchPicker(
            client = client,
            current = files[i],
            onDismiss = { editing = null },
            onPicked = { updated -> files[i] = updated; checked[i] = updated.matched; editing = null },
        )
    }
}

private enum class ImportAsk { TITLE, EPISODE, QUALITY }

/** One file: a picture of what it seems to be, each part of that to change, the file's own name, and whether to import it. */
@Composable
private fun ImportFile(service: ArrService, e: QueueEntry, f: ImportCandidate, on: Boolean, onCheck: (Boolean) -> Unit, change: (ImportAsk) -> Unit) {
    val cs = MaterialTheme.colorScheme
    val movie = service == ArrService.RADARR
    val seasons = f.episodes.map { it.season }.distinct().joinToString(", ")
    val name = if (movie) f.movieTitle else f.seriesTitle
    val white = androidx.compose.ui.graphics.Color.White
    Box(Modifier.fillMaxWidth().height(112.dp).clip(androidx.compose.foundation.shape.RoundedCornerShape(20.dp)).background(cs.surfaceVariant)) {
        coil3.compose.AsyncImage(e.fanartUrl ?: e.posterUrl, null, Modifier.matchParentSize(), contentScale = androidx.compose.ui.layout.ContentScale.Crop)
        Box(Modifier.matchParentSize().background(androidx.compose.ui.graphics.Brush.verticalGradient(0.2f to androidx.compose.ui.graphics.Color.Transparent, 1f to androidx.compose.ui.graphics.Color(0xDD000000))))
        Column(Modifier.align(Alignment.BottomStart).padding(16.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            SlimText(
                if (name == null) "No match yet" else if (movie) name else name + (if (f.episodes.isEmpty()) "" else ", season $seasons, episode " + f.episodes.joinToString(" and ") { "${it.number}" }),
                18.5.sp, FontWeight.Medium, white, fit = true,
            )
            SlimText(if (f.matched) "This is Plundarr's best guess" else if (movie || name == null) "Choose what this is" else "Choose the episode", 15.sp, FontWeight.Normal, androidx.compose.ui.graphics.Color(0xFFE8E8EC), fit = true)
        }
    }
    val rows = listOfNotNull(
        Triple(if (movie) "Movie" else "Show", name ?: "Choose", ImportAsk.TITLE),
        if (movie || name == null) null else Triple("Season", seasons.ifEmpty { "Choose" }, ImportAsk.EPISODE),
        if (movie || name == null) null else Triple("Episode", f.episodes.joinToString(", ") { "${it.number}" + if (it.title.isNotBlank()) ". ${it.title}" else "" }.ifEmpty { "Choose" }, ImportAsk.EPISODE),
        Triple("Quality", f.qualityName ?: "Choose", ImportAsk.QUALITY),
    )
    Column(Modifier.padding(top = 6.dp)) { rows.forEach { (k, v, what) -> SlimRow(k, { change(what) }, value = v, height = 46.dp, size = 16.5.sp, chevron = true) } }
    SlimHeading("File")
    Prose(f.relativePath, size = 15.sp)
    SlimText(listOfNotNull(formatBytes(f.size), f.releaseGroup).joinToString(" · "), 14.5.sp, FontWeight.Normal, cs.onSurfaceVariant, Modifier.padding(top = 2.dp), fit = true)
    f.rejections.forEach { Prose(it, Modifier.padding(top = 4.dp), 14.5.sp, cs.error) }
    SlimSwitchRow("Import this file", on && f.matched, { if (f.matched) onCheck(it) }, enabled = f.matched)
}

/** What a file is, on a page of its own: the movie, or the show and then its episode. */
@Composable
private fun TitlePicker(client: ArrClient, current: ImportCandidate, onDismiss: () -> Unit, onPicked: (ImportCandidate) -> Unit) {
    val library = rememberLoader(client) { client.library() }
    var query by remember { mutableStateOf("") }
    var show by remember { mutableStateOf<MediaItem?>(null) }
    val movie = client.service == ArrService.RADARR
    show?.let { s -> EpisodePages(client, s.id ?: 0, s.title, current, { show = null }, onPicked); return }
    FullPage(onDismiss) {
        SlimPage(if (movie) "Which movie?" else "Which show?", onDismiss, "Import", scroll = false) {
            BarSearchField(query, { query = it }, placeholder = "Type part of the name", height = 52.dp)
            LoadContent(library) { all ->
                val now = if (movie) current.movieId else current.seriesId
                // The one it has now comes first.
                val shown = all.filter { query.isBlank() || it.title.contains(query.trim(), true) }.sortedBy { it.id != now }
                LazyColumn(Modifier.padding(top = 10.dp), contentPadding = PaddingValues(bottom = 24.dp)) {
                    items(shown, key = { it.id ?: it.title.hashCode() }) { m ->
                        SlimRow(
                            m.title, { if (movie) onPicked(current.copy(movieId = m.id, movieTitle = m.title)) else show = m }, sub = m.year?.takeIf { it > 0 }?.toString(), height = 90.dp,
                            inset = 14.dp, selected = m.id == now, picture = { Poster(m.posterUrl, 48.dp) },
                            trailing = { if (m.id == now) Icon(Glyph.Check, "Selected", Modifier.size(20.dp), tint = onColorFor(LocalAccent.current)) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun EpisodePages(client: ArrClient, id: Int, title: String, current: ImportCandidate, onBack: () -> Unit, onPicked: (ImportCandidate) -> Unit) {
    val episodes = rememberLoader(client, id) { client.episodes(id) }
    val picked = remember { mutableStateListOf<Int>().apply { if (current.seriesId == id) addAll(current.episodes.map { it.id }) } }
    // The first tap replaces the guess; more taps add episodes, for a file that holds several.
    var touched by remember { mutableStateOf(false) }
    val all = (episodes.state as? Load.Ok)?.value.orEmpty()
    val eps = all.filter { it.id in picked }
    val seasons = all.map { it.season }.distinct().sorted()
    var season by remember(all) { mutableStateOf(eps.firstOrNull()?.season ?: current.seasonNumber?.takeIf { it in seasons } ?: seasons.firstOrNull { it > 0 } ?: seasons.firstOrNull()) }
    FullPage(onBack) {
        SlimPage("Which episode?", onBack, "Import", sub = title, scroll = false, foot = {
            MainButton(
                if (eps.isEmpty()) "Choose an episode" else if (eps.size == 1) "Use episode ${eps[0].number}" else "Use ${eps.size} episodes",
                { onPicked(current.copy(seriesId = id, seriesTitle = title, seasonNumber = eps.firstOrNull()?.season, episodes = eps)) }, icon = Glyph.Check, enabled = eps.isNotEmpty(),
            )
        }) {
            LoadContent(episodes) { list ->
                Column {
                    if (seasons.size > 1) TextTabs(seasons.map(::seasonName), seasons.indexOf(season).coerceAtLeast(0), { season = seasons[it] }, gap = 22.dp)
                    LazyColumn(Modifier.padding(top = 10.dp), contentPadding = PaddingValues(bottom = 16.dp)) {
                        items(list.filter { it.season == season }, key = { it.id }) { ep ->
                            val on = ep.id in picked
                            SlimRow(
                                "${ep.number}. ${ep.title}", { if (on) picked -= ep.id else { if (!touched) picked.clear(); picked += ep.id }; touched = true }, height = 54.dp, inset = 14.dp, selected = on,
                                value = if (ep.hasFile) "On disk" else null,
                                trailing = { if (on) Icon(Glyph.Check, "Selected", Modifier.size(20.dp), tint = onColorFor(LocalAccent.current)) },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun QualityPicker(client: ArrClient, current: ImportCandidate, onDismiss: () -> Unit, onPicked: (ImportCandidate) -> Unit) {
    val loader = rememberLoader(client) { client.qualities() }
    AppSheet(onDismiss, "Which quality?", foot = { sheet -> SideButton("Cancel", { sheet.close {} }) }) { sheet ->
        when (val st = loader.state) {
            Load.Loading -> ProgressBar(Modifier.fillMaxWidth().padding(vertical = 14.dp))
            is Load.Failed -> Prose(st.message)
            is Load.Ok -> PickRows(st.value.map { it.first }, st.value.indexOfFirst { it.first == current.qualityName }) { i ->
                val old = current.quality as? kotlinx.serialization.json.JsonObject ?: kotlinx.serialization.json.JsonObject(emptyMap())
                sheet.close { onPicked(current.copy(quality = kotlinx.serialization.json.JsonObject(old + ("quality" to st.value[i].second)))) }
            }
        }
    }
}

@Composable
private fun CandidateCard(service: ArrService, f: ImportCandidate, checked: Boolean, selectable: Boolean, onCheck: (Boolean) -> Unit, onEdit: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        // The file in a soft card: label, name, size and quality.
        Column(
            Modifier.fillMaxWidth().clip(androidx.compose.foundation.shape.RoundedCornerShape(16.dp)).background(cs.surfaceContainer).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text("File", style = MaterialTheme.typography.labelLarge.copy(fontSize = 13.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold), color = cs.onSurfaceVariant)
            Text(f.relativePath, style = MaterialTheme.typography.bodyLarge.copy(fontSize = 15.sp), maxLines = 3, overflow = TextOverflow.Ellipsis)
            Text(listOfNotNull(formatBytes(f.size), f.releaseGroup).joinToString(" · "), style = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.sp), color = cs.onSurfaceVariant)
        }
        // What it matched, as rows; tap one to change the match.
        SectionLabel("Match", Modifier.padding(top = 8.dp))
        val rows = buildList {
            when (service) {
                ArrService.RADARR -> add("Movie" to (f.movieTitle ?: "Not matched"))
                ArrService.SONARR -> {
                    add("Series" to (f.seriesTitle ?: "Not matched"))
                    if (f.seriesTitle != null) {
                        add("Season" to (f.episodes.map { it.season }.distinct().joinToString(", ").ifEmpty { "–" }))
                        add("Episode" to (if (f.episodes.isEmpty()) "No episode" else f.episodes.joinToString(", ") { "${it.number}" + (if (it.title.isNotBlank()) " · ${it.title}" else "") }))
                    }
                }
                ArrService.PROWLARR -> Unit
            }
            f.qualityName?.let { add("Quality" to it) }
        }
        Column {
            rows.forEachIndexed { i, (k, v) ->
                Row(
                    Modifier.fillMaxWidth().height(56.dp).softTap(Modifier.clickable(onClick = onEdit)).padding(horizontal = if (dev.arrhub.tv.LocalIsTv.current) 9.dp else 0.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    Text(k, style = MaterialTheme.typography.bodyLarge.copy(fontSize = 16.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Medium))
                    Text(
                        v, style = MaterialTheme.typography.bodyMedium.copy(fontSize = 15.sp), maxLines = 1, overflow = TextOverflow.Ellipsis,
                        color = if (v == "Not matched" || v == "No episode") cs.error else cs.onSurfaceVariant,
                        textAlign = androidx.compose.ui.text.style.TextAlign.End, modifier = Modifier.weight(1f),
                    )
                }
                if (i < rows.lastIndex) androidx.compose.material3.HorizontalDivider(thickness = 1.dp, color = cs.outlineVariant)
            }
        }
        f.rejections.forEach {
            Text(it, style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp), color = cs.error)
        }
        if (selectable) SwitchLine("Import this file", checked && f.matched, { if (f.matched) onCheck(it) })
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
                run { val tvSrc = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }; dev.arrhub.ui.AppField(query, { query = it }, singleLine = true, placeholder = { Text("Filter") }, modifier = Modifier.fillMaxWidth().tvTextInput(tvSrc), keyboardOptions = dev.arrhub.tv.tvKeyboard(), interactionSource = tvSrc) }
                Box(Modifier.heightIn(max = 380.dp)) {
                    LoadContent(library) { all ->
                        val shown = all.filter { query.isBlank() || it.title.contains(query, true) }.take(200)
                        LazyColumn {
                            items(shown, key = { it.id ?: it.title.hashCode() }) { m ->
                                Text(
                                    titleWithYear(m.title, m.year),
                                    Modifier.fillMaxWidth().softTap(Modifier.clickable {
                                        if (client.service == ArrService.RADARR) {
                                            onPicked(current.copy(movieId = m.id, movieTitle = m.title))
                                        } else {
                                            series = m
                                        }
                                    }).padding(vertical = 10.dp),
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
