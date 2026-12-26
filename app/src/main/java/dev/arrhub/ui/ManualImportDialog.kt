package dev.arrhub.ui

import androidx.compose.ui.focus.focusRequester
import dev.arrhub.tv.tvTextInput
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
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
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.background
import androidx.compose.ui.unit.sp
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.ui.text.font.FontWeight
import dev.arrhub.api.qualities
import dev.arrhub.api.ArrClient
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
    if (!dev.arrhub.tv.LocalIsTv.current) {
        FullPage({ if (!busy) onDismiss() }) {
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
        }
        return
    }
    // A TV has one panel at a time: this one, or the list for the line that was picked.
    var how by remember { mutableStateOf(false) }
    val service = client.service.displayName
    val i = editing
    if (i != null) {
        val done = { editing = null; ask = null }
        val picked = { f: ImportCandidate -> files[i] = f; checked[i] = f.matched; done() }
        when (ask) {
            ImportAsk.QUALITY -> QualityPicker(client, files[i], done, picked)
            ImportAsk.TITLE -> TvTitlePicker(client, files[i], done, picked)
            ImportAsk.EPISODE -> TvEpisodePicker(client, files[i].seriesId ?: 0, files[i], done, picked)
            null -> {}
        }
        return
    }
    if (how) {
        PickSheet("When importing", listOf("$service decides", "Move the file", "Copy the file"), ImportMode.entries.indexOf(mode), { how = false }) { mode = ImportMode.entries[it] }
        return
    }
    AppSheet({ if (!busy) onDismiss() }, "Import by hand", foot = { sheet ->
        MainButton(
            if (busy) "Importing…" else if (files.size > 1) "Import ${plural(ready.size, "file")}" else "Import", send, Modifier.focusRequester(sheet.start), icon = Glyph.Import, enabled = !busy && ready.isNotEmpty(),
        )
        SideButton("Cancel", onDismiss, enabled = !busy)
    }) { sheet ->
        LaunchedEffect(loading) { if (!loading) repeat(2) { delay(60); runCatching { sheet.start.requestFocus() } } }
        when {
            loading -> { ProgressBar(Modifier.fillMaxWidth().padding(14.dp)); Prose("Looking through the download.") }
            files.isEmpty() -> Prose((failures + "There is no video to import in ${if (entries.size == 1) "this download" else "these downloads"}.").joinToString("\n"))
            else -> {
                failures.forEach { Prose(it, Modifier.padding(bottom = 8.dp), 15.sp, MaterialTheme.colorScheme.error) }
                if (files.size > 1) SlimSwitchRow("Every file that has a match", ready.size == matchedCount && matchedCount > 0, { on -> files.indices.forEach { checked[it] = on && files[it].matched } }, sub = "$matchedCount of ${files.size}")
                files.indices.forEach { n ->
                    TvImportFile(client.service, entries[owner[n]], files[n], files.size > 1, checked.getOrElse(n) { false }, { checked[n] = it }) { what -> editing = n; ask = what }
                }
                SlimRow("When importing", { how = true }, value = when (mode) { ImportMode.AUTO -> "$service decides"; ImportMode.MOVE -> "Move the file"; ImportMode.COPY -> "Copy the file" }, height = 46.dp, chevron = true)
                error?.let { Prose(it, Modifier.padding(top = 10.dp), 15.sp, MaterialTheme.colorScheme.error) }
            }
        }
    }
}

/** One file on a TV: a picture of what it seems to be, its name, and each part of the guess to change. */
@Composable
private fun TvImportFile(service: ArrService, e: QueueEntry, f: ImportCandidate, several: Boolean, on: Boolean, onCheck: (Boolean) -> Unit, change: (ImportAsk) -> Unit) {
    val cs = MaterialTheme.colorScheme
    val movie = service == ArrService.RADARR
    val name = if (movie) f.movieTitle else f.seriesTitle
    if (!several) {
        dev.arrhub.tv.ui.BakedImage(e.fanartUrl ?: e.posterUrl, 374.dp, 80.dp, 16.dp)
        Prose(if (f.matched) "Plundarr's best guess is below. Press OK on a line to change it." else "Plundarr isn't sure what this is. Press OK on a line to choose.", Modifier.padding(top = 10.dp))
    }
    SlimText(f.relativePath.substringAfterLast('/').substringAfterLast('\\') + " · " + formatBytes(f.size), 14.sp, FontWeight.Normal, cs.onSurfaceVariant, Modifier.padding(start = 14.dp, end = 14.dp, top = if (several) 14.dp else 4.dp, bottom = 4.dp))
    f.rejections.forEach { Prose(it, Modifier.padding(bottom = 4.dp), 14.5.sp, cs.error) }
    val episodes = f.episodes.joinToString(", ") { "${it.number}" + if (it.title.isNotBlank()) ". ${it.title}" else "" }
    val season = f.episodes.map { it.season }.distinct().joinToString(", ")
    listOfNotNull(
        Triple(if (movie) "Movie" else "Show", name ?: "Choose", ImportAsk.TITLE),
        if (movie || name == null) null else Triple("Episode", if (episodes.isEmpty()) "Choose" else "Season $season, $episodes", ImportAsk.EPISODE),
        Triple("Quality", f.qualityName ?: "Choose", ImportAsk.QUALITY),
    ).forEach { (k, v, what) -> SlimRow(k, { change(what) }, value = v, height = 46.dp, chevron = true) }
    if (several) SlimSwitchRow("Import this file", on && f.matched, { if (f.matched) onCheck(it) }, enabled = f.matched, height = 46.dp)
}

/** Which movie or show a file is, on a TV: the one it has now first, and a button to find another by name. */
@Composable
private fun TvTitlePicker(client: ArrClient, current: ImportCandidate, onDismiss: () -> Unit, onPicked: (ImportCandidate) -> Unit) {
    val library = rememberLoader(client) { client.library() }
    var query by remember { mutableStateOf("") }
    var typing by remember { mutableStateOf(false) }
    var show by remember { mutableStateOf<MediaItem?>(null) }
    val movie = client.service == ArrService.RADARR
    show?.let { s -> TvEpisodePicker(client, s.id ?: 0, current.copy(seriesTitle = s.title), { show = null }, onPicked); return }
    val source = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    val keys = remember { dev.arrhub.tv.TvTyping() }
    AppSheet(onDismiss, if (movie) "Which movie is this?" else "Which show is this?", foot = if (typing) null else ({ _ -> SideButton("Type a name", { typing = true }, icon = Glyph.Search) })) { sheet ->
        val all = (library.state as? Load.Ok)?.value
        LaunchedEffect(all != null) { if (all != null) repeat(2) { delay(60); runCatching { sheet.start.requestFocus() } } }
        if (typing) {
            AppField(query, { query = it }, Modifier.fillMaxWidth().padding(bottom = 10.dp).tvTextInput(source, control = keys), placeholder = { Text("Part of the name") }, interactionSource = source)
            LaunchedEffect(Unit) { delay(60); keys.start() }
        }
        LoadContent(library) { list ->
            val now = if (movie) current.movieId else current.seriesId
            val shown = remember(list, query) { list.filter { query.isBlank() || it.title.contains(query.trim(), true) }.sortedBy { it.id != now } }
            LazyColumn(Modifier.heightIn(max = 352.dp)) {
                items(shown, key = { it.id ?: it.title.hashCode() }) { m ->
                    SlimRow(
                        m.title, { if (movie) onPicked(current.copy(movieId = m.id, movieTitle = m.title)) else show = m }, if (m === shown.first() && !typing) Modifier.focusRequester(sheet.start) else Modifier,
                        sub = m.year?.takeIf { it > 0 }?.toString(), picture = { dev.arrhub.tv.ui.BakedImage(m.posterUrl, 48.dp, 72.dp, 9.dp) }, trailing = { if (m.id == now) Icon(Glyph.Check, "Selected", Modifier.size(20.dp)) },
                    )
                }
            }
        }
    }
}

/** Which episode a file is, on a TV. OK ticks one; a file that holds several can have more. */
@Composable
private fun TvEpisodePicker(client: ArrClient, id: Int, current: ImportCandidate, onBack: () -> Unit, onPicked: (ImportCandidate) -> Unit) {
    val episodes = rememberLoader(client, id) { client.episodes(id) }
    val picked = remember { mutableStateListOf<Int>().apply { if (current.seriesId == id) addAll(current.episodes.map { it.id }) } }
    var touched by remember { mutableStateOf(false) }
    val all = (episodes.state as? Load.Ok)?.value.orEmpty()
    val eps = all.filter { it.id in picked }
    val seasons = all.map { it.season }.distinct().sorted()
    var season by remember(all) { mutableStateOf(eps.firstOrNull()?.season ?: current.seasonNumber?.takeIf { it in seasons } ?: seasons.firstOrNull { it > 0 } ?: seasons.firstOrNull()) }
    AppSheet(onBack, "Which episode?", foot = { _ ->
        MainButton(
            if (eps.isEmpty()) "Choose an episode" else if (eps.size == 1) "Use episode ${eps[0].number}" else "Use ${eps.size} episodes",
            { onPicked(current.copy(seriesId = id, seasonNumber = eps.firstOrNull()?.season, episodes = eps)) }, icon = Glyph.Check, enabled = eps.isNotEmpty(),
        )
    }) { sheet ->
        LaunchedEffect(all.isNotEmpty()) { if (all.isNotEmpty()) repeat(2) { delay(60); runCatching { sheet.start.requestFocus() } } }
        if (seasons.size > 1) TextTabs(seasons.map(::seasonName), seasons.indexOf(season).coerceAtLeast(0), { season = seasons[it] }, Modifier.padding(start = 14.dp, end = 14.dp, bottom = 8.dp), size = 17.sp, gap = 22.dp)
        LoadContent(episodes) { list ->
            val shown = list.filter { it.season == season }
            val first = shown.indexOfFirst { it.id in picked }.coerceAtLeast(0)
            val state = androidx.compose.foundation.lazy.rememberLazyListState(initialFirstVisibleItemIndex = (first - 3).coerceAtLeast(0))
            LazyColumn(Modifier.heightIn(max = 320.dp), state) {
                items(shown.size, key = { shown[it].id }) { n ->
                    val ep = shown[n]
                    val on = ep.id in picked
                    SlimRow(
                        "${ep.number}. ${ep.title}", { if (on) picked -= ep.id else { if (!touched) picked.clear(); picked += ep.id }; touched = true }, if (n == first && !touched) Modifier.focusRequester(sheet.start) else Modifier,
                        height = 50.dp, strong = true, value = if (ep.hasFile) "On disk" else null, trailing = { if (on) Icon(Glyph.Check, "Selected", Modifier.size(20.dp)) },
                    )
                }
            }
        }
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
