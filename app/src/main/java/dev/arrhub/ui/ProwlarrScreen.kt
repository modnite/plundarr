package dev.arrhub.ui

import dev.arrhub.tv.LocalIsTv
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.material.icons.filled.SearchOff
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Warning
import dev.arrhub.ui.AlertDialog
import dev.arrhub.ui.Button
import androidx.compose.material3.CircularProgressIndicator
import dev.arrhub.ui.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import dev.arrhub.ui.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.itemsIndexed
import dev.arrhub.api.IndexerEdit
import dev.arrhub.api.IndexerTemplate
import dev.arrhub.api.PROWLARR_HIDDEN
import dev.arrhub.api.IndexerTest
import dev.arrhub.api.ProwlarrClient
import dev.arrhub.api.ProwlarrHealth
import dev.arrhub.api.ProwlarrIndexer
import dev.arrhub.api.TemplateField
import dev.arrhub.auth.ServerConfig
import dev.arrhub.tv.tvKeyboard
import dev.arrhub.tv.tvTextInput
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * Settings > Prowlarr: the indexer list, with add, remove, enable, test and sync.
 * Searching stays in Radarr and Sonarr; this is only for looking after the indexers.
 */
@Composable
fun ProwlarrScreen(config: ServerConfig, onBack: () -> Unit, onServer: () -> Unit) {
    val client = remember(config) { ProwlarrClient(config) }
    val snackbar = remember { SnackbarHostState() }
    var adding by rememberSaveable { mutableStateOf(false) }
    // Bumped after an add so the list reloads when we come back to it.
    var version by remember { mutableIntStateOf(0) }
    var notice by remember { mutableStateOf<String?>(null) }
    var editing by rememberSaveable { mutableStateOf<Int?>(null) }

    // A TV keeps the list, and shows an indexer in a panel over it.
    if (dev.arrhub.tv.LocalIsTv.current) {
        FullPage(onBack) { TvIndexers(client, version, notice, { notice = null }, onEdit = { editing = it }, onAdd = { adding = true }, onServer = onServer) }
        editing?.let { id ->
            EditIndexerScreen(client, id, { editing = null }, { name -> editing = null; version++; notice = "Saved $name" }, { name -> editing = null; version++; notice = "Removed $name" })
        }
        if (adding) {
            val have by androidx.compose.runtime.produceState(emptyList<String>(), client) { value = runCatching { client.indexers().map { it.name } }.getOrDefault(emptyList()) }
            TvAddIndexer(client, have, { adding = false }) { name -> adding = false; version++; notice = "Added $name" }
        }
        return
    }

    editing?.let { id ->
        BackHandler { editing = null }
        EditIndexerScreen(
            client, id,
            onBack = { editing = null },
            onSaved = { name -> editing = null; version++; notice = "Saved $name" },
            onRemoved = { name -> editing = null; version++; notice = "Removed $name" },
        )
        return
    }
    if (adding) {
        BackHandler { adding = false }
        val have by androidx.compose.runtime.produceState(emptyList<String>(), client) { value = runCatching { client.indexers().map { it.name } }.getOrDefault(emptyList()) }
        AddIndexerScreen(
            client, have,
            onBack = { adding = false },
            onAdded = { name -> adding = false; version++; notice = "Added $name" },
        )
        return
    }
    LaunchedEffect(notice) { notice?.let { snackbar.showSnackbar(it); notice = null } }
    Box(Modifier.fillMaxSize()) {
        IndexerList(client, version, snackbar, onBack, onEdit = { editing = it }, onAdd = { adding = true }, onServer = onServer)
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 12.dp + LocalNavSpace.current))
    }
}

// ---- Indexer list ----

@Composable
private fun IndexerList(client: ProwlarrClient, version: Int, snackbar: SnackbarHostState, onBack: () -> Unit, onEdit: (Int) -> Unit, onAdd: () -> Unit, onServer: () -> Unit) {
    val loader = rememberLoader(client, version) { client.indexers() }
    val health = rememberLoader(client, version) { runCatching { client.health() }.getOrDefault(emptyList()) }
    val apps = rememberLoader(client) { runCatching { client.apps() }.getOrDefault(emptyList()) }
    val tests = remember(client) { mutableStateMapOf<Int, IndexerTest>() }
    val busyIds = remember(client) { mutableStateMapOf<Int, Boolean>() }
    var testing by remember { mutableStateOf(false) }
    var syncing by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val cs = MaterialTheme.colorScheme

    fun reloadAll() { loader.reload(); health.reload(); apps.reload() }
    val known = (loader.state as? Load.Ok)?.value
    val failing = known?.count { it.disabledTill != null || tests[it.id]?.ok == false } ?: 0

    Column(Modifier.fillMaxSize()) {
        WithoutBar()
        ScreenHeader(
            "Indexers", onBack, "Servers",
            "Prowlarr" + when { known == null -> ""; failing > 0 -> " · $failing ${if (failing == 1) "is" else "are"} failing"; else -> " · ${known.size} indexer${if (known.size == 1) "" else "s"}" },
        )
        ButtonRow(Modifier.readableWidth().padding(start = 20.dp, end = 20.dp, top = 14.dp)) {
            ActionButton("Add", Glyph.Download, onAdd, pad = 11.dp)
            ActionButton(if (testing) "Testing…" else "Test all", Glyph.Check, {
                testing = true
                scope.launch {
                    val msg = runCatching { client.testAll() }.fold(
                        { r ->
                            tests.clear(); r.forEach { tests[it.id] = it }
                            testWords(r)
                        },
                        { "Test failed: ${it.message}" },
                    )
                    testing = false
                    reloadAll()
                    snackbar.showSnackbar(msg)
                }
            }, enabled = !testing, pad = 11.dp)
            ActionButton(if (syncing) "Syncing…" else "Sync apps", Glyph.Devices, {
                syncing = true
                scope.launch {
                    val msg = runCatching { client.syncApps() }.fold({ "Sync started" }, { "Sync failed: ${it.message}" })
                    syncing = false
                    snackbar.showSnackbar(msg)
                }
            }, enabled = !syncing, pad = 11.dp)
        }
        Box(Modifier.weight(1f).fillMaxWidth().readableWidth()) {
            LoadContent(loader) { list ->
                val appNames = apps.state.let { if (it is Load.Ok) it.value else emptyList() }.map { it.name }
                LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 16.dp + LocalNavSpace.current)) {
                    val warnings = health.state.let { if (it is Load.Ok) it.value else emptyList() }
                    items(warnings) { h -> Prose(h.message, Modifier.padding(bottom = 8.dp), 14.5.sp, cs.error) }
                    if (list.isEmpty()) item { Prose("No indexers yet. Add the sites you want Plundarr to search.", Modifier.padding(vertical = 12.dp)) }
                    itemsIndexed(list, key = { _, it -> it.id }) { _, ix ->
                        IndexerRow(
                            ix, tests[ix.id], busy = busyIds[ix.id] == true,
                            onToggle = { on ->
                                busyIds[ix.id] = true
                                scope.launch {
                                    runCatching { client.setEnabled(ix, on) }
                                        .onFailure { snackbar.showSnackbar("Couldn't change ${ix.name}: ${it.message}") }
                                    busyIds.remove(ix.id)
                                    loader.reload()
                                }
                            },
                            onEdit = { onEdit(ix.id) },
                        )
                    }
                    item {
                        Prose(
                            "These are the sites Plundarr searches. Press a name to change it." +
                                if (appNames.isEmpty()) "" else " Sync apps sends them to ${appNames.joinToString(" and ")}.",
                            Modifier.padding(top = 10.dp, bottom = 6.dp), 15.sp,
                        )
                    }
                    item { SlimRow("Change server", onServer, sub = "Address, port and API key", chevron = true, divider = false) }
                }
            }
        }
    }
}

/** The indexers on a TV: a page of its own, with the buttons beside the title and a panel for each indexer. */
@Composable
private fun TvIndexers(client: ProwlarrClient, version: Int, notice: String?, onNoticed: () -> Unit, onEdit: (Int) -> Unit, onAdd: () -> Unit, onServer: () -> Unit) {
    val loader = rememberLoader(client, version) { client.indexers() }
    val health = rememberLoader(client, version) { runCatching { client.health() }.getOrDefault(emptyList()) }
    val tests = remember(client) { mutableStateMapOf<Int, IndexerTest>() }
    var testing by remember { mutableStateOf(false) }
    var syncing by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val cs = MaterialTheme.colorScheme
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(notice) { notice?.let { snackbar.showSnackbar(it); onNoticed() } }
    val start = remember { FocusRequester() }
    val loaded = loader.state is Load.Ok
    var placed by remember { mutableStateOf(false) }
    LaunchedEffect(loaded) { if (loaded && !placed) repeat(6) { kotlinx.coroutines.delay(60); if (runCatching { start.requestFocus() }.isSuccess) { placed = true; return@LaunchedEffect } } }
    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().padding(top = 36.dp)) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 48.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                SlimText("Indexers", 30.sp, FontWeight.Normal, modifier = Modifier.weight(1f), fit = true)
                ActionButton("Add indexer", Glyph.Plus, onAdd)
                ActionButton(if (testing) "Testing…" else "Test all", Glyph.Check, {
                    if (!testing) {
                        testing = true
                        scope.launch {
                            val msg = runCatching { client.testAll() }.fold(
                                { r -> tests.clear(); r.forEach { tests[it.id] = it }; testWords(r) }, { "Test failed: ${it.message}" },
                            )
                            testing = false
                            loader.refresh(); health.reload()
                            snackbar.showSnackbar(msg)
                        }
                    }
                })
                ActionButton(if (syncing) "Syncing…" else "Sync apps", Glyph.Devices, {
                    if (!syncing) {
                        syncing = true
                        scope.launch {
                            val msg = runCatching { client.syncApps() }.fold({ "Sync started" }, { "Sync failed: ${it.message}" })
                            syncing = false
                            snackbar.showSnackbar(msg)
                        }
                    }
                })
                ActionButton("Refresh", Glyph.Restart, { loader.refresh(); health.reload() })
            }
            LoadContent(loader) { list ->
                LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 41.dp, end = 41.dp, top = 26.dp, bottom = 24.dp)) {
                    val warnings = health.state.let { if (it is Load.Ok) it.value else emptyList() }
                    itemsIndexed(list, key = { _, it -> it.id }) { i, ix ->
                        val (sub, bad) = indexerWords(ix, tests[ix.id], true)
                        SlimRow(
                            ix.name, { onEdit(ix.id) }, if (i == 0) Modifier.focusRequester(start) else Modifier, sub = sub, subColor = if (bad) cs.error else Color.Unspecified,
                            value = if (ix.enabled) "On" else "Off", chevron = true, height = 76.dp, tvSize = 19.sp,
                        )
                    }
                    items(warnings) { h -> Prose(h.message, Modifier.padding(horizontal = 14.dp, vertical = 6.dp), 15.sp, cs.error) }
                    if (list.isEmpty()) item { Prose("No indexers yet. Add the sites you want Plundarr to search.", Modifier.padding(14.dp), 17.sp) }
                    item { SlimRow("Change server", onServer, if (list.isEmpty()) Modifier.focusRequester(start) else Modifier, sub = "Address, port and API key", chevron = true, height = 76.dp, tvSize = 19.sp) }
                }
            }
        }
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).padding(bottom = 16.dp))
    }
}

/** "All 14 indexers passed", or how many didn't. */
private fun testWords(r: List<IndexerTest>): String {
    val bad = r.count { !it.ok }
    return if (r.isEmpty()) "No indexer is turned on." else if (r.size == 1 && bad == 0) "The indexer passed" else if (bad == 0) "All ${r.size} indexers passed" else "$bad of ${r.size} failed"
}

/** How an indexer is doing, and whether that is bad. */
@Composable
private fun indexerWords(ix: ProwlarrIndexer, test: IndexerTest?, tv: Boolean): Pair<String, Boolean> {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val kind = listOfNotNull(ix.privacy?.let { privacyLabel(it) }, "Usenet".takeIf { ix.protocol.equals("usenet", true) }).joinToString(" · ")
    return when {
        test?.ok == false -> (test.problem ?: "The test failed") to true
        ix.disabledTill != null -> {
            val soon = java.time.Duration.between(java.time.Instant.now(), ix.disabledTill).toHours() < 20
            "Paused after errors until " + android.text.format.DateUtils.formatDateTime(
                ctx, ix.disabledTill.toEpochMilli(), android.text.format.DateUtils.FORMAT_SHOW_TIME or if (soon) 0 else android.text.format.DateUtils.FORMAT_SHOW_WEEKDAY or android.text.format.DateUtils.FORMAT_ABBREV_WEEKDAY,
            ) to true
        }
        else -> listOfNotNull(if (!ix.enabled) (if (tv) "Not used" else "Off") else "Passed".takeIf { test?.ok == true }, kind.ifBlank { null }).joinToString(" · ").ifBlank { "Torrents" } to false
    }
}

/** The name and how it is doing open its page (which also removes it); the switch turns it on or off. */
@Composable
private fun IndexerRow(ix: ProwlarrIndexer, test: IndexerTest?, busy: Boolean, onToggle: (Boolean) -> Unit, onEdit: () -> Unit) {
    val (sub, bad) = indexerWords(ix, test, false)
    SlimRow(
        ix.name, onEdit, enabled = !busy, height = 72.dp, size = 18.sp, divider = true,
        sub = sub,
        subColor = if (bad) MaterialTheme.colorScheme.error else Color.Unspecified, subSize = 15.sp,
        trailing = {
            Box(Modifier.size(width = 50.dp, height = 48.dp), contentAlignment = Alignment.Center) {
                if (busy) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                else AppSwitch(checked = ix.enabled, onCheckedChange = onToggle)
            }
        },
    )
}

private fun privacyLabel(p: String) = when (p) {
    "public" -> "Public"
    "semiPrivate" -> "Semi-private"
    "private" -> "Private"
    else -> null
}

// ---- Edit an indexer ----

/** Prowlarr's edit dialog on one page: name, on/off, priority, sync profile, download client, tags and the site's own fields. */
@Composable
private fun EditIndexerScreen(client: ProwlarrClient, id: Int, onBack: () -> Unit, onSaved: (String) -> Unit, onRemoved: (String) -> Unit) {
    val loader = rememberLoader(client, id) { client.editInfo(id) }
    val edit = (loader.state as? Load.Ok)?.value
    if (edit != null) EditIndexerForm(client, edit, onBack, onSaved, onRemoved)
    else Column(Modifier.fillMaxSize()) {
        ScreenHeader("Indexer", onBack, "Indexers")
        Box(Modifier.weight(1f).fillMaxWidth().readableWidth()) { LoadContent(loader) { } }
    }
}

@Composable
private fun EditIndexerForm(client: ProwlarrClient, edit: IndexerEdit, onBack: () -> Unit, onSaved: (String) -> Unit, onRemoved: (String) -> Unit) {
    val shown = remember(edit) {
        edit.fields.filter { !it.hidden && (it.type in TEXT_TYPES || it.type == "checkbox" || it.type == "select" || it.type == "info") }
    }
    // Saved passwords and keys come back as ********: show them blank and only send what's typed over them.
    val secrets = remember(edit) { shown.filter { it.value.text() == PROWLARR_HIDDEN }.map { it.name }.toSet() }
    val values = remember(edit) {
        mutableStateMapOf<String, JsonElement>().apply { shown.forEach { f -> if (f.name !in secrets) f.value?.let { put(f.name, it) } } }
    }
    var name by rememberSaveable(edit.id) { mutableStateOf(edit.name) }
    var enabled by rememberSaveable(edit.id) { mutableStateOf(edit.enabled) }
    var redirect by rememberSaveable(edit.id) { mutableStateOf(edit.redirect) }
    var priority by rememberSaveable(edit.id) { mutableStateOf(edit.priority.toString()) }
    var profileId by rememberSaveable(edit.id) { mutableStateOf(edit.appProfileId) }
    var clientId by rememberSaveable(edit.id) { mutableStateOf(edit.downloadClientId) }
    val tags = remember(edit) { mutableStateMapOf<Int, Boolean>().apply { edit.tagIds.forEach { put(it, true) } } }
    var advanced by rememberSaveable(edit.id) { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    // Prowlarr refused because its test failed: offer to save without the test, as its own page does.
    var canForce by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val prio = priority.trim().toIntOrNull()
    val prioOk = prio != null && prio in 1..50

    fun save(force: Boolean) {
        if (!prioOk) { error = "Priority must be a number from 1 to 50."; return }
        saving = true; error = null
        val sent = values.filterKeys { k -> k !in secrets || values[k].text().isNotBlank() }
        scope.launch {
            runCatching {
                client.updateIndexer(
                    edit, name.trim(), enabled, redirect, prio!!, profileId, clientId,
                    tags.filterValues { it }.keys.sorted(), sent, force,
                )
            }.onSuccess { onSaved(name.trim().ifBlank { edit.name }) }
                .onFailure { error = it.message ?: "Couldn't save it"; canForce = !force && enabled }
            saving = false
        }
    }

    var removing by remember { mutableStateOf(false) }

    SlimPage(edit.name, onBack, "Indexers", foot = {
        MainButton(if (saving) "Saving…" else if (enabled) "Test and save" else "Save", { save(force = false) }, icon = Glyph.Check, enabled = !saving)
        if (canForce && !saving) SideButton("Save anyway", { save(force = true) })
        SideButton("Remove", { removing = true }, icon = Glyph.Trash, enabled = !saving)
    }) {
        val tv = LocalIsTv.current
        SlimSwitchRow("Enabled", enabled, { enabled = it }, sub = if (tv) null else "Radarr and Sonarr use it", height = if (tv) 46.dp else 62.dp, tvSize = 17.sp)
        if (tv) TvTextRow("Name", name) { name = it } else {
            if (edit.supportsRedirect) SlimSwitchRow("Send grabs straight to the site", redirect, { redirect = it }, height = 62.dp)
            Field("Name", name, { name = it }, Modifier.padding(top = 6.dp))
        }
        shown.filter { !it.advanced }.forEach { f -> EditField(f, f.name in secrets, values[f.name]) { values[f.name] = it } }
        PriorityRow(prio ?: 25) { priority = it.toString() }
        if (tv && edit.supportsRedirect) SlimSwitchRow("Straight to the site", redirect, { redirect = it }, height = 46.dp, tvSize = 17.sp)
        if (edit.profiles.size > 1) Choice("Sync profile", edit.profiles, profileId) { profileId = it }
        if (edit.downloadClients.isNotEmpty()) Choice("Download client", listOf(0 to "Prowlarr's default") + edit.downloadClients, clientId) { clientId = it }
        if (edit.allTags.isNotEmpty()) TagChoice(edit.allTags, tags)
        if (shown.any { it.advanced }) {
            MoreRow("Advanced settings", advanced) { advanced = !advanced }
            if (advanced) shown.filter { it.advanced }.forEach { f -> EditField(f, f.name in secrets, values[f.name]) { values[f.name] = it } }
        }
        error?.let { Prose(it, Modifier.padding(top = 10.dp), 15.sp, MaterialTheme.colorScheme.error) }
        listOfNotNull(edit.definition?.takeIf { !it.equals(edit.name, ignoreCase = true) }, edit.description).joinToString(". ").ifBlank { null }?.let { Prose(it, Modifier.padding(top = 12.dp), 14.5.sp) }
    }
    if (removing) Ask(
        "Remove ${edit.name}?", "Prowlarr deletes it, and the next sync removes it from Radarr and Sonarr too.", "Remove", danger = true, icon = Glyph.Trash, no = "Keep it",
        onDismiss = { removing = false },
    ) {
        scope.launch { runCatching { client.deleteIndexer(edit.id) }.fold({ onRemoved(edit.name) }, { error = "Couldn't remove ${edit.name}: ${it.message}" }) }
    }
}

/** A row that shows the rest of a page under it, or hides it again. */
@Composable
private fun MoreRow(title: String, open: Boolean, onClick: () -> Unit) = SlimRow(title, onClick, height = if (LocalIsTv.current) 46.dp else 52.dp, tvSize = 17.sp, trailing = {
    Icon(if (open) Glyph.ChevronUp else Glyph.ChevronDown, if (open) "Close" else "Open", Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
})

@Composable
private fun EditField(f: TemplateField, secret: Boolean, value: JsonElement?, onChange: (JsonElement) -> Unit) {
    val help = if (secret) listOfNotNull("Saved. Leave blank to keep it.", f.helpText).joinToString("\n") else f.helpText
    FieldInput(f.copy(helpText = help), value, onChange)
}

/** A switch with its help: short help sits in the row, longer help under it, never cut off. */
@Composable
private fun SwitchRow(label: String, help: String?, checked: Boolean, onChange: (Boolean) -> Unit) {
    if (LocalIsTv.current) {
        SlimSwitchRow(label, checked, onChange, height = 46.dp, tvSize = 17.sp)
        if (help != null) Prose(help, Modifier.padding(bottom = 8.dp), 14.sp, MaterialTheme.colorScheme.onSurfaceVariant)
        return
    }
    val short = help != null && help.length <= 44
    SlimSwitchRow(label, checked, onChange, sub = help.takeIf { short }, height = if (short) 62.dp else 52.dp)
    if (help != null && !short) Prose(help, Modifier.padding(bottom = 10.dp), 14.sp, MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun <T> Choice(label: String, options: List<Pair<T, String>>, selected: T?, onPick: (T) -> Unit) {
    var picking by remember { mutableStateOf(false) }
    val at = options.indexOfFirst { it.first == selected }
    SlimRow(label, { picking = true }, value = options.getOrNull(at)?.second ?: "Choose", chevron = true, height = if (LocalIsTv.current) 46.dp else 52.dp, tvSize = 17.sp)
    if (picking) PickSheet(label, options.map { it.second }, at, { picking = false }) { onPick(options[it].first) }
}

/** On a TV a text is a row with what it says; OK opens the field to type in. */
@Composable
private fun TvTextRow(label: String, value: String, help: String? = null, secret: Boolean = false, type: KeyboardType = KeyboardType.Text, onChange: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    SlimRow(label, { open = true }, value = if (value.isEmpty()) (if (secret && help?.startsWith("Saved") == true) "Saved" else "Empty") else if (secret) "••••••••" else value, chevron = true, height = 46.dp, tvSize = 17.sp)
    if (!open) return
    var typed by remember { mutableStateOf(value) }
    val source = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    val keys = remember { dev.arrhub.tv.TvTyping() }
    LaunchedEffect(Unit) { kotlinx.coroutines.delay(200); keys.start() }
    AppSheet({ open = false }, label, foot = { sheet ->
        MainButton("Done", { sheet.close { onChange(typed) } }, icon = Glyph.Check)
        SideButton("Cancel", { sheet.close {} })
    }) { sheet ->
        AppField(
            typed, { typed = it }, Modifier.fillMaxWidth().focusRequester(sheet.start).tvTextInput(source, control = keys), placeholder = { Text("Press OK to type") }, interactionSource = source,
            visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None, keyboardOptions = tvKeyboard(KeyboardOptions(keyboardType = if (secret) KeyboardType.Password else type)),
        )
        if (help != null) Prose(help, Modifier.padding(top = 8.dp), 14.5.sp, MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Priority on a TV: a row, and the numbers to pick from. */
@Composable
private fun TvPriority(value: Int, onChange: (Int) -> Unit) {
    var open by remember { mutableStateOf(false) }
    SlimRow("Priority", { open = true }, value = "$value", chevron = true, height = 46.dp, tvSize = 17.sp)
    if (open) PickSheet("Priority", (1..50).map { "$it" }, value - 1, { open = false }, note = "The lowest number wins.") { onChange(it + 1) }
}

@Composable
private fun PriorityRow(value: Int, onChange: (Int) -> Unit) = if (LocalIsTv.current) TvPriority(value, onChange) else Row(Modifier.fillMaxWidth().padding(bottom = 14.dp), verticalAlignment = Alignment.CenterVertically) {
    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        SlimText("Priority", 15.sp, FontWeight.Medium, MaterialTheme.colorScheme.soft)
        SlimText("1 to 50, lower wins", 14.sp, FontWeight.Normal, MaterialTheme.colorScheme.onSurfaceVariant, fit = true)
    }
    Stepper("$value", { onChange((value - 1).coerceAtLeast(1)) }, { onChange((value + 1).coerceAtMost(50)) }, value > 1, value < 50, "Priority")
}

@Composable
private fun TagChoice(all: List<Pair<Int, String>>, picked: androidx.compose.runtime.snapshots.SnapshotStateMap<Int, Boolean>) {
    var open by remember { mutableStateOf(false) }
    val chosen = all.filter { picked[it.first] == true }
    SlimRow("Tags", { open = true }, value = if (chosen.isEmpty()) "None" else chosen.joinToString(", ") { it.second }, chevron = true, height = if (LocalIsTv.current) 46.dp else 52.dp, tvSize = 17.sp)
    if (open) AppSheet({ open = false }, "Tags", foot = { sheet -> MainButton("Done", { sheet.close {} }, icon = Glyph.Check) }) {
        all.forEach { (id, name) -> SlimSwitchRow(name, picked[id] == true, { if (it) picked[id] = true else picked.remove(id) }) }
        Prose("Tags link the indexer to a proxy, such as FlareSolverr, or limit which apps get it.", Modifier.padding(top = 10.dp), 15.sp)
    }
}

// ---- Add an indexer ----

/** Pick one of Prowlarr's indexer definitions, fill in what it needs, then test and save it. */
@Composable
private fun AddIndexerScreen(client: ProwlarrClient, have: List<String>, onBack: () -> Unit, onAdded: (String) -> Unit) {
    val templates = rememberLoader(client) { client.indexerTemplates() }
    var filter by rememberSaveable { mutableStateOf("") }
    var picked by remember { mutableStateOf<IndexerTemplate?>(null) }

    picked?.let { t ->
        BackHandler { picked = null }
        IndexerForm(client, t, onBack = { picked = null }, onAdded = onAdded)
        return
    }
    val all = (templates.state as? Load.Ok)?.value
    Column(Modifier.fillMaxSize().imePadding()) {
        WithoutBar()
        ScreenHeader("Add an indexer", onBack, "Indexers", all?.let { "${it.size} to choose from" })
        Column(Modifier.weight(1f).fillMaxWidth().readableWidth()) {
            BarSearchField(filter, { filter = it }, Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 14.dp, bottom = 8.dp), "Search by name", height = 52.dp)
            LoadContent(templates) { found ->
                val q = filter.trim()
                val shown = if (q.isEmpty()) found else found.filter { it.name.contains(q, true) || it.description?.contains(q, true) == true }
                if (shown.isEmpty()) MessagePage("No indexer by that name", parrot = dev.arrhub.R.drawable.parrot_notfound)
                else LazyColumn(contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = 16.dp + LocalNavSpace.current)) {
                    items(shown) { t ->
                        SlimRow(
                            t.name, { picked = t }, chevron = true, height = 68.dp, size = 18.sp, subSize = 15.sp,
                            sub = templateWords(t, have),
                        )
                    }
                }
            }
        }
    }
}

/** Adding one on a TV: a panel with every site Prowlarr knows and a box to type part of the name, then what the site needs. */
@Composable
private fun TvAddIndexer(client: ProwlarrClient, have: List<String>, onBack: () -> Unit, onAdded: (String) -> Unit) {
    val templates = rememberLoader(client) { client.indexerTemplates() }
    var filter by rememberSaveable { mutableStateOf("") }
    var picked by remember { mutableStateOf<IndexerTemplate?>(null) }
    val source = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    AppSheet(onBack, "Add an indexer") { sheet ->
        AppField(
            filter, { filter = it }, Modifier.fillMaxWidth().padding(bottom = 8.dp).focusRequester(sheet.start).tvTextInput(source), placeholder = { Text("Press OK to type a name") }, leadingIcon = Glyph.Search,
            keyboardOptions = tvKeyboard(), interactionSource = source,
        )
        Box(Modifier.height(366.dp)) {
            LoadContent(templates) { found ->
                val q = filter.trim()
                val shown = remember(found, q) { if (q.isEmpty()) found else found.filter { it.name.contains(q, true) || it.description?.contains(q, true) == true } }
                if (shown.isEmpty()) Prose("No indexer matches “$q”.", Modifier.padding(top = 10.dp), 17.sp)
                else LazyColumn(Modifier.fillMaxSize()) {
                    items(shown) { t -> SlimRow(t.name, { picked = t }, chevron = true, height = 62.dp, sub = templateWords(t, have)) }
                }
            }
        }
    }
    picked?.let { t -> IndexerForm(client, t, onBack = { picked = null }, onAdded = onAdded) }
}

/** "Public · In your list". */
private fun templateWords(t: IndexerTemplate, have: List<String>): String = listOfNotNull(
    t.privacy?.let { privacyLabel(it) }, "Usenet".takeIf { t.protocol.equals("usenet", true) }, t.language?.takeIf { !it.startsWith("en", true) },
    "In your list".takeIf { have.any { it.equals(t.name, true) } },
).joinToString(" · ").ifBlank { "Torrents" }

private val TEXT_TYPES = setOf("textbox", "password", "number", "url")

private fun JsonElement?.text(): String = (this as? JsonPrimitive)?.contentOrNull.orEmpty()

@Composable
private fun IndexerForm(client: ProwlarrClient, template: IndexerTemplate, onBack: () -> Unit, onAdded: (String) -> Unit) {
    // What someone normally fills in comes first; the rest keeps Prowlarr's defaults behind a switch.
    val fields = remember(template) {
        template.fields.filter { !it.hidden && (it.type in TEXT_TYPES || it.type == "checkbox" || it.type == "select" || it.type == "info") }
    }
    var name by rememberSaveable(template.name) { mutableStateOf(template.name) }
    val values = remember(template) { mutableStateMapOf<String, JsonElement>().apply { fields.forEach { f -> f.value?.let { put(f.name, it) } } } }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var canForce by remember { mutableStateOf(false) }
    val choices = rememberLoader(client) { client.addChoices() }
    val (profiles, allTags) = (choices.state as? Load.Ok)?.value ?: (emptyList<Pair<Int, String>>() to emptyList())
    var more by rememberSaveable(template.name) { mutableStateOf(false) }
    var profile by rememberSaveable(template.name) { mutableStateOf<Int?>(null) }
    var priority by rememberSaveable(template.name) { mutableStateOf("25") }
    val tags = remember(template) { mutableStateMapOf<Int, Boolean>() }
    val prioOk = priority.toIntOrNull() in 1..50
    val scope = rememberCoroutineScope()

    fun add(force: Boolean) {
        if (!prioOk) { error = "Priority must be a number from 1 to 50."; return }
        saving = true; error = null
        scope.launch {
            runCatching { client.addIndexer(template, name.trim(), values.toMap(), profile, priority.toInt(), tags.filterValues { it }.keys.sorted(), force) }
                .onSuccess { onAdded(name.trim().ifBlank { template.name }) }
                .onFailure { error = it.message ?: "Couldn't add it"; canForce = !force }
            saving = false
        }
    }

    SlimPage("Add ${template.name}", onBack, "Indexers", foot = {
        MainButton(if (saving) "Testing…" else "Test and add", { add(force = false) }, icon = Glyph.Check, enabled = !saving)
        if (canForce && !saving) SideButton("Add anyway", { add(force = true) })
        SideButton("Cancel", onBack, enabled = !saving)
    }) {
        fields.filter { !it.advanced }.forEach { f -> FieldInput(f, values[f.name]) { values[f.name] = it } }
        if (profiles.size > 1) Choice("Sync profile", profiles, profile ?: profiles.first().first) { profile = it }
        MoreRow("More settings", more) { more = !more }
        if (more) {
            if (LocalIsTv.current) TvTextRow("Name", name, "Shown in your list") { name = it } else Field("Name", name, { name = it }, placeholder = "Shown in your list")
            PriorityRow(priority.toIntOrNull() ?: 25) { priority = it.toString() }
            if (allTags.isNotEmpty()) TagChoice(allTags, tags)
            fields.filter { it.advanced }.forEach { f -> FieldInput(f, values[f.name]) { values[f.name] = it } }
        }
        error?.let { Prose(it, Modifier.padding(top = 10.dp), 15.sp, MaterialTheme.colorScheme.error) }
        template.description?.let { Prose(it, Modifier.padding(top = 12.dp), 14.5.sp) }
    }
}

@Composable
private fun FieldInput(f: TemplateField, value: JsonElement?, onChange: (JsonElement) -> Unit) {
    when (f.type) {
        "info" -> Prose(dev.arrhub.api.plainText(value.text()).ifBlank { f.helpText ?: f.label }, Modifier.padding(bottom = 12.dp), 14.5.sp)
        "checkbox" -> SwitchRow(f.label, f.helpText, (value as? JsonPrimitive)?.booleanOrNull == true) { onChange(JsonPrimitive(it)) }
        "select" -> if (f.options.isEmpty()) TextInput(f, value, onChange) else {
            Choice(f.label, f.options.map { it.second to it.first }, value) { onChange(it) }
            f.helpText?.let { Prose(it, Modifier.padding(bottom = 10.dp), 14.sp, MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        else -> TextInput(f, value, onChange)
    }
}

@Composable
private fun TextInput(f: TemplateField, value: JsonElement?, onChange: (JsonElement) -> Unit) {
    val isNumber = f.type == "number"
    if (LocalIsTv.current) {
        TvTextRow(f.label, value.text(), f.helpText, f.type == "password", when { isNumber -> KeyboardType.Number; f.type == "url" -> KeyboardType.Uri; else -> KeyboardType.Text }) { onChange(typed(it, isNumber)) }
        return
    }
    Field(
        f.label, value.text(), help = f.helpText, secret = f.type == "password", placeholder = if (f.type == "password") "Paste it here" else null,
        type = when { isNumber -> KeyboardType.Number; f.type == "url" -> KeyboardType.Uri; else -> KeyboardType.Text },
        onChange = { t -> onChange(typed(t, isNumber)) },
    )
}

/** What goes back to Prowlarr. A cleared number is "not set" (Prowlarr's default); seed ratios can have decimals. */
private fun typed(t: String, number: Boolean): JsonElement =
    if (!number) JsonPrimitive(t)
    else if (t.isBlank()) kotlinx.serialization.json.JsonNull
    else t.trim().toIntOrNull()?.let { JsonPrimitive(it) } ?: t.trim().toDoubleOrNull()?.let { JsonPrimitive(it) } ?: JsonPrimitive(t)
