package dev.arrhub.ui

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

    val refocus = dev.arrhub.tv.LocalPaneRefocus.current
    var shown by remember { mutableStateOf(editing to adding) }
    LaunchedEffect(editing, adding) { if (shown != (editing to adding)) { shown = editing to adding; refocus() } }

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
        AddIndexerScreen(
            client,
            onBack = { adding = false },
            onAdded = { name -> adding = false; version++; notice = "Added $name" },
        )
        return
    }
    LaunchedEffect(notice) { notice?.let { snackbar.showSnackbar(it); notice = null } }
    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            BackHeader("Prowlarr", onBack)
            Box(Modifier.weight(1f).fillMaxWidth().readableWidth()) {
                IndexerList(client, version, snackbar, onEdit = { editing = it }, onAdd = { adding = true }, onServer = onServer)
            }
        }
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 140.dp))
    }
}

// ---- Indexer list ----

@Composable
private fun IndexerList(client: ProwlarrClient, version: Int, snackbar: SnackbarHostState, onEdit: (Int) -> Unit, onAdd: () -> Unit, onServer: () -> Unit) {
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

    // The mockup: a status line, the indexers as switch rows, then Add / Test all / Sync apps at the bottom.
    Column(Modifier.fillMaxSize()) {
        Box(Modifier.weight(1f)) {
            LoadContent(loader) { list ->
                val appNames = apps.state.let { if (it is Load.Ok) it.value else emptyList() }.map { it.name }
                LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 4.dp, bottom = 16.dp)) {
                    item {
                        val failing = list.count { it.disabledTill != null || tests[it.id]?.ok == false }
                        Row(Modifier.fillMaxWidth().padding(bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.size(8.dp).background(if (failing > 0) StatusColors.warn else LocalAccent.current, CircleShape))
                            Spacer(Modifier.width(10.dp))
                            Text(
                                "${list.size} indexer${if (list.size == 1) "" else "s"}" + if (failing > 0) " · $failing failing" else "",
                                style = MaterialTheme.typography.bodyMedium.copy(fontSize = 15.sp, fontWeight = FontWeight.Medium), modifier = Modifier.weight(1f),
                            )
                            RoundButton("Refresh", { reloadAll() }, size = 36.dp) { Icon(dev.arrhub.ui.Glyph.Refresh, null, Modifier.size(18.dp)) }
                        }
                    }
                    item { SlimRow("Change server", onServer, sub = "Address, port and API key", chevron = true) }
                    val warnings = health.state.let { if (it is Load.Ok) it.value else emptyList() }
                    items(warnings) { h ->
                        Text(h.message, style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp), color = cs.error, modifier = Modifier.padding(vertical = 4.dp))
                    }
                    if (list.isEmpty()) item { Text("No indexers yet.", Modifier.padding(vertical = 16.dp), color = cs.onSurfaceVariant) }
                    itemsIndexed(list, key = { _, it -> it.id }) { i, ix ->
                        IndexerRow(
                            ix, tests[ix.id], busy = busyIds[ix.id] == true, apps = appNames,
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
                            divider = i < list.lastIndex,
                        )
                    }
                }
            }
        }
        Column(
            Modifier.navigationBarsPadding().padding(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            // A TV is wide and low: all three share one row, which leaves the height to the list.
            val isTv = dev.arrhub.tv.LocalIsTv.current
            if (!isTv) Button(onClick = onAdd, modifier = Modifier.fillMaxWidth().height(52.dp), contentPadding = ButtonPadding) { ButtonLabel("Add indexer") }
            ButtonRow(gap = 10.dp) {
                if (isTv) Button(onClick = onAdd, modifier = Modifier.height(48.dp), contentPadding = ButtonPadding) { ButtonLabel("Add indexer") }
                OutlinedButton(
                    enabled = !testing, contentPadding = ButtonPadding, modifier = Modifier.height(48.dp),
                    onClick = {
                        testing = true
                        scope.launch {
                            val msg = runCatching { client.testAll() }.fold(
                                { r ->
                                    tests.clear(); r.forEach { tests[it.id] = it }
                                    val bad = r.count { !it.ok }
                                    if (r.isEmpty()) "No indexer is turned on." else if (r.size == 1 && bad == 0) "The indexer passed" else if (bad == 0) "All ${r.size} indexers passed" else "$bad of ${r.size} failed"
                                },
                                { "Test failed: ${it.message}" },
                            )
                            testing = false
                            reloadAll()
                            snackbar.showSnackbar(msg)
                        }
                    },
                ) { ButtonLabel(if (testing) "Testing…" else "Test all") }
                OutlinedButton(
                    enabled = !syncing, contentPadding = ButtonPadding, modifier = Modifier.height(48.dp),
                    onClick = {
                        syncing = true
                        scope.launch {
                            val msg = runCatching { client.syncApps() }.fold({ "Sync started" }, { "Sync failed: ${it.message}" })
                            syncing = false
                            snackbar.showSnackbar(msg)
                        }
                    },
                ) { ButtonLabel(if (syncing) "Syncing…" else "Sync apps") }
            }
        }
    }
}

private val timeFmt = DateTimeFormatter.ofPattern("EEE HH:mm").withZone(ZoneId.systemDefault())

@Composable
private fun IndexerRow(ix: ProwlarrIndexer, test: IndexerTest?, busy: Boolean, apps: List<String>, onToggle: (Boolean) -> Unit, onEdit: () -> Unit, divider: Boolean) {
    val cs = MaterialTheme.colorScheme
    Column {
        Row(Modifier.fillMaxWidth().heightIn(min = 65.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            // The name and details open the edit page (which also removes it); the switch turns it on or off.
            Column(
                Modifier.weight(1f).softTap(Modifier.clickable(enabled = !busy, onClickLabel = "Edit", onClick = onEdit)).padding(vertical = 10.dp, horizontal = if (dev.arrhub.tv.LocalIsTv.current) 9.dp else 0.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    ix.name, style = MaterialTheme.typography.bodyLarge.copy(fontSize = 16.sp, fontWeight = FontWeight.Medium), maxLines = 1, overflow = TextOverflow.Ellipsis,
                    color = if (ix.enabled) cs.onSurface else cs.onSurfaceVariant,
                )
                Text(
                    listOfNotNull(
                        ix.privacy?.let { privacyLabel(it) },
                        apps.takeIf { it.isNotEmpty() }?.let { "Synced to ${it.joinToString(", ")}" } ?: ix.protocol.replaceFirstChar { it.uppercase() },
                    ).joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp), color = cs.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.fitWidth(0.75f),
                )
                when {
                    test?.ok == false && test.problem != null -> Text(test.problem!!, style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp), color = cs.error, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    ix.disabledTill != null -> Text("Errors, back ${timeFmt.format(ix.disabledTill)}", Modifier.fitWidth(), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp), color = cs.onSurfaceVariant)
                }
            }
            when {
                test?.ok == false -> Text("Test failed", style = MaterialTheme.typography.labelLarge.copy(fontSize = 14.sp, fontWeight = FontWeight.SemiBold), color = StatusColors.warn)
                ix.disabledTill != null -> Text("Paused", style = MaterialTheme.typography.labelLarge.copy(fontSize = 14.sp, fontWeight = FontWeight.SemiBold), color = StatusColors.warn)
                test?.ok == true -> Text("Passed", style = MaterialTheme.typography.labelLarge.copy(fontSize = 14.sp, fontWeight = FontWeight.SemiBold), color = cs.onSurfaceVariant)
            }
            Box(Modifier.size(width = 56.dp, height = 48.dp), contentAlignment = Alignment.Center) {
                if (busy) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                else AppSwitch(checked = ix.enabled, onCheckedChange = onToggle)
            }
        }
        if (divider) HorizontalDivider(thickness = 1.dp, color = cs.outlineVariant)
    }
}

private fun privacyLabel(p: String) = when (p) {
    "public" -> "Public"
    "semiPrivate" -> "Semi-private"
    "private" -> "Private"
    else -> null
}

// ---- Edit an indexer ----

/** Prowlarr's edit dialog on one page: name, on/off, priority, sync profile, download client, tags and the site's own fields. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun EditIndexerScreen(client: ProwlarrClient, id: Int, onBack: () -> Unit, onSaved: (String) -> Unit, onRemoved: (String) -> Unit) {
    val loader = rememberLoader(client, id) { client.editInfo(id) }
    val title = (loader.state as? Load.Ok)?.value?.name ?: "Edit indexer"
    var removing by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    Column(Modifier.fillMaxSize().imePadding()) {
        BackHeader(title, onBack, actions = {
            // Removing lives here, so the list stays one switch per indexer.
            HeaderIconButton(dev.arrhub.ui.Glyph.Trash, "Remove $title") { removing = true }
        })
        error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = 20.dp)) }
        Box(Modifier.weight(1f).fillMaxWidth().readableWidth()) {
            LoadContent(loader) { edit -> EditIndexerForm(client, edit, onSaved) }
        }
    }
    if (removing) AlertDialog(
        onDismissRequest = { removing = false },
        title = { Text("Remove $title?") },
        text = { Text("Prowlarr deletes it, and the next sync removes it from Radarr and Sonarr too.") },
        confirmButton = {
            TextButton(danger = true, contentPadding = TextButtonPadding, onClick = {
                removing = false
                scope.launch {
                    runCatching { client.deleteIndexer(id) }.fold({ onRemoved(title) }, { error = "Couldn't remove $title: ${it.message}" })
                }
            }) { DangerLabel("Remove") }
        },
        dismissButton = { TextButton(onClick = { removing = false }, contentPadding = TextButtonPadding) { ButtonLabel("Cancel") } },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun EditIndexerForm(client: ProwlarrClient, edit: IndexerEdit, onSaved: (String) -> Unit) {
    val cs = MaterialTheme.colorScheme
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
    val nameSrc = remember { MutableInteractionSource() }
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

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).imePadding().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        listOfNotNull(edit.definition?.takeIf { !it.equals(edit.name, ignoreCase = true) }, edit.description).joinToString(" · ").ifBlank { null }?.let {
            Text(it, style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant)
        }
        dev.arrhub.ui.AppField(
            value = name, onValueChange = { name = it }, label = { Text("Name") }, singleLine = true,
            keyboardOptions = tvKeyboard(KeyboardOptions()),
            modifier = Modifier.fillMaxWidth().tvTextInput(nameSrc), interactionSource = nameSrc,
        )
        SwitchRow("Enabled", "Off keeps it in Prowlarr but stops searches and syncing it to Radarr and Sonarr.", enabled) { enabled = it }
        if (edit.supportsRedirect) {
            SwitchRow("Redirect", "Send grabs straight to the site instead of through Prowlarr.", redirect) { redirect = it }
        }
        PriorityField(priority, prioOk) { priority = it }
        if (edit.profiles.size > 1) Choice("Sync profile", edit.profiles, profileId) { profileId = it }
        if (edit.downloadClients.isNotEmpty()) {
            Choice("Download client", listOf(0 to "Prowlarr's default") + edit.downloadClients, clientId) { clientId = it }
        }
        if (edit.allTags.isNotEmpty()) TagChoice(edit.allTags, tags)
        HorizontalDivider()
        shown.filter { !it.advanced }.forEach { f -> EditField(f, f.name in secrets, values[f.name]) { values[f.name] = it } }
        if (shown.any { it.advanced }) {
            SwitchRow("Show advanced settings", null, advanced) { advanced = it }
            if (advanced) shown.filter { it.advanced }.forEach { f -> EditField(f, f.name in secrets, values[f.name]) { values[f.name] = it } }
        }
        error?.let { Text(it, color = cs.error, style = MaterialTheme.typography.bodyMedium) }
        Button(enabled = !saving, contentPadding = ButtonPadding, modifier = Modifier.fillMaxWidth(), onClick = { save(force = false) }) {
            if (saving) { CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp); Spacer(Modifier.width(8.dp)); ButtonLabel("Saving") }
            else ButtonLabel(if (enabled) "Test and save" else "Save")
        }
        if (canForce && !saving) {
            FilledTonalButton(contentPadding = ButtonPadding, modifier = Modifier.fillMaxWidth(), onClick = { save(force = true) }) {
                ButtonLabel("Save anyway")
            }
        }
        Spacer(Modifier.padding(bottom = 16.dp))
    }
}

@Composable
private fun EditField(f: TemplateField, secret: Boolean, value: JsonElement?, onChange: (JsonElement) -> Unit) {
    val help = if (secret) listOfNotNull("Saved. Leave blank to keep it.", f.helpText).joinToString("\n") else f.helpText
    FieldInput(f.copy(helpText = help), value, onChange)
}

@Composable
private fun SwitchRow(label: String, help: String?, checked: Boolean, onChange: (Boolean) -> Unit) {
    Column {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 56.dp).softTap(Modifier.clickable { onChange(!checked) }).padding(vertical = if (help != null) 8.dp else 0.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(label, style = MaterialTheme.typography.bodyLarge.copy(fontSize = 16.sp, fontWeight = FontWeight.Medium))
                help?.let { Text(it, style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp), color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
            Spacer(Modifier.width(16.dp))
            AppSwitch(checked = checked, onCheckedChange = null)
        }
        HorizontalDivider(thickness = 1.dp, color = MaterialTheme.colorScheme.outlineVariant)
    }
}

@Composable
private fun Choice(label: String, options: List<Pair<Int, String>>, selected: Int?, onPick: (Int) -> Unit) {
    ChoiceRow(label, options.firstOrNull { it.first == selected }?.second ?: "Choose", options, { it.second }, { onPick(it.first) }, divider = true)
}

@Composable
private fun PriorityField(value: String, ok: Boolean, onChange: (String) -> Unit) {
    val src = remember { MutableInteractionSource() }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        dev.arrhub.ui.AppField(
            value = value, onValueChange = { onChange(it.filter(Char::isDigit).take(2)) },
            label = { Text("Priority") }, singleLine = true, isError = !ok,
            keyboardOptions = tvKeyboard(KeyboardOptions(keyboardType = KeyboardType.Number)),
            modifier = Modifier.fillMaxWidth().tvTextInput(src), interactionSource = src,
        )
        Text("1 to 50. Lower wins when two indexers have the same release; 25 is the default.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TagChoice(all: List<Pair<Int, String>>, picked: androidx.compose.runtime.snapshots.SnapshotStateMap<Int, Boolean>) = Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
    Text("Tags", style = MaterialTheme.typography.labelLarge)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        all.forEach { (tid, label) ->
            PillChip(label, selected = picked[tid] == true, onClick = { if (picked[tid] == true) picked.remove(tid) else picked[tid] = true })
        }
    }
    Text("Tags link the indexer to a proxy (such as FlareSolverr) or limit which apps get it.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

// ---- Add an indexer ----

/** Pick one of Prowlarr's indexer definitions, fill in what it needs, then test and save it. */
@Composable
private fun AddIndexerScreen(client: ProwlarrClient, onBack: () -> Unit, onAdded: (String) -> Unit) {
    val templates = rememberLoader(client) { client.indexerTemplates() }
    var filter by rememberSaveable { mutableStateOf("") }
    var picked by remember { mutableStateOf<IndexerTemplate?>(null) }

    picked?.let { t ->
        BackHandler { picked = null }
        IndexerForm(client, t, onBack = { picked = null }, onAdded = onAdded)
        return
    }
    Column(Modifier.fillMaxSize().imePadding()) {
        BackHeader("Add indexer", onBack)
        Column(Modifier.weight(1f).fillMaxWidth().readableWidth()) {
            val findSrc = remember { MutableInteractionSource() }
            dev.arrhub.ui.AppField(
                value = filter, onValueChange = { filter = it }, label = { Text("Find an indexer") },
                placeholder = { Text("Search by name") }, singleLine = true,
                keyboardOptions = tvKeyboard(KeyboardOptions()),
                modifier = Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 8.dp).tvTextInput(findSrc), interactionSource = findSrc,
            )
            LoadContent(templates) { all ->
                val q = filter.trim()
                val shown = if (q.isEmpty()) all else all.filter { it.name.contains(q, true) || it.description?.contains(q, true) == true }
                if (shown.isEmpty()) EmptyBox("No indexer matches \"$q\".", dev.arrhub.ui.Glyph.Search)
                else LazyColumn(contentPadding = PaddingValues(horizontal = 20.dp)) {
                    items(shown) { t ->
                        Column(Modifier.fillMaxWidth().heightIn(min = 60.dp).softTap(Modifier.clickable { picked = t }).padding(vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(t.name, style = MaterialTheme.typography.bodyLarge.copy(fontSize = 16.sp, fontWeight = FontWeight.Medium), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                listOfNotNull(
                                    t.protocol.replaceFirstChar { it.uppercase() }.ifBlank { null },
                                    t.privacy?.let { privacyLabel(it) }, t.language,
                                ).joinToString(" · "),
                                style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp), color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        HorizontalDivider(thickness = 1.dp, color = MaterialTheme.colorScheme.outlineVariant)
                    }
                }
            }
        }
    }
}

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
    val nameSrc = remember { MutableInteractionSource() }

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

    Column(Modifier.fillMaxSize().imePadding()) {
        BackHeader(template.name, onBack)
        Column(
            Modifier.weight(1f).fillMaxWidth().readableWidth().verticalScroll(rememberScrollState()).padding(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 8.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            template.description?.let { Text(it, style = MaterialTheme.typography.bodyMedium.copy(fontSize = 15.sp, lineHeight = 22.sp), color = MaterialTheme.colorScheme.onSurfaceVariant) }
            dev.arrhub.ui.AppField(
                value = name, onValueChange = { name = it }, label = { Text("Name") }, placeholder = { Text("Shown in your list") }, singleLine = true,
                keyboardOptions = tvKeyboard(KeyboardOptions()),
                modifier = Modifier.fillMaxWidth().tvTextInput(nameSrc), interactionSource = nameSrc,
            )
            fields.filter { !it.advanced }.forEach { f -> FieldInput(f, values[f.name]) { values[f.name] = it } }
            SwitchRow("Show more settings", null, more) { more = it }
            if (more) {
                PriorityField(priority, prioOk) { priority = it }
                if (profiles.size > 1) Choice("Sync profile", profiles, profile ?: profiles.first().first) { profile = it }
                if (allTags.isNotEmpty()) TagChoice(allTags, tags)
                fields.filter { it.advanced }.forEach { f -> FieldInput(f, values[f.name]) { values[f.name] = it } }
            }
            error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) }
        }
        Column(Modifier.navigationBarsPadding().readableWidth().padding(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (canForce && !saving) OutlinedButton(contentPadding = ButtonPadding, modifier = Modifier.fillMaxWidth().height(52.dp), onClick = { add(force = true) }) { ButtonLabel("Add anyway") }
            Button(
                enabled = !saving, contentPadding = ButtonPadding, modifier = Modifier.fillMaxWidth().height(52.dp), onClick = { add(force = false) },
            ) {
                if (saving) { CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp); Spacer(Modifier.width(8.dp)); ButtonLabel("Testing") }
                else ButtonLabel("Test and add")
            }
        }
    }
}

@Composable
private fun FieldInput(f: TemplateField, value: JsonElement?, onChange: (JsonElement) -> Unit) {
    val cs = MaterialTheme.colorScheme
    when (f.type) {
        "info" -> Text(dev.arrhub.api.plainText(value.text()).ifBlank { f.helpText ?: f.label }, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
        "checkbox" -> SwitchRow(f.label, f.helpText, (value as? JsonPrimitive)?.booleanOrNull == true) { onChange(JsonPrimitive(it)) }
        "select" -> if (f.options.isEmpty()) TextInput(f, value, onChange) else Column {
            ChoiceRow(f.label, f.options.firstOrNull { it.second == value }?.first ?: "Choose", f.options, { it.first }, { onChange(it.second) }, divider = f.helpText == null)
            f.helpText?.let {
                Text(it, style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp), color = cs.onSurfaceVariant, modifier = Modifier.padding(bottom = 10.dp))
                HorizontalDivider(thickness = 1.dp, color = cs.outlineVariant)
            }
        }
        else -> TextInput(f, value, onChange)
    }
}

@Composable
private fun TextInput(f: TemplateField, value: JsonElement?, onChange: (JsonElement) -> Unit) {
    val isNumber = f.type == "number"
    val isPassword = f.type == "password"
    val src = remember { MutableInteractionSource() }
    // Help goes underneath as plain text, lined up with the other fields' help (supportingText is indented).
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
    dev.arrhub.ui.AppField(
        value = value.text(),
        onValueChange = { t ->
            onChange(
                if (!isNumber) JsonPrimitive(t)
                // A cleared number goes back as "not set" (Prowlarr's default); seed ratios can have decimals.
                else if (t.isBlank()) kotlinx.serialization.json.JsonNull
                else t.trim().toIntOrNull()?.let { JsonPrimitive(it) } ?: t.trim().toDoubleOrNull()?.let { JsonPrimitive(it) } ?: JsonPrimitive(t)
            )
        },
        label = { Text(f.label) },
        singleLine = true,
        visualTransformation = if (isPassword) PasswordVisualTransformation() else VisualTransformation.None,
        keyboardOptions = tvKeyboard(
            KeyboardOptions(keyboardType = when {
                isNumber -> KeyboardType.Number
                isPassword -> KeyboardType.Password
                f.type == "url" -> KeyboardType.Uri
                else -> KeyboardType.Text
            })
        ),
        modifier = Modifier.fillMaxWidth().tvTextInput(src), interactionSource = src,
    )
    f.helpText?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
}
