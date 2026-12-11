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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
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
import androidx.compose.material3.TextButton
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
fun ProwlarrScreen(config: ServerConfig, onBack: () -> Unit) {
    val client = remember(config) { ProwlarrClient(config) }
    val snackbar = remember { SnackbarHostState() }
    var adding by rememberSaveable { mutableStateOf(false) }
    // Bumped after an add so the list reloads when we come back to it.
    var version by remember { mutableIntStateOf(0) }
    var notice by remember { mutableStateOf<String?>(null) }
    var editing by rememberSaveable { mutableStateOf<Int?>(null) }

    editing?.let { id ->
        BackHandler { editing = null }
        EditIndexerScreen(
            client, id,
            onBack = { editing = null },
            onSaved = { name -> editing = null; version++; notice = "Saved $name" },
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
    Scaffold(
        topBar = {
            BackHeader("Prowlarr", onBack, actions = {
                HeaderIconButton(Icons.Filled.Add, "Add indexer") { adding = true }
            })
        },
        snackbarHost = { SnackbarHost(snackbar) },
        containerColor = MaterialTheme.colorScheme.background,
    ) { padding ->
        Box(Modifier.padding(padding).fillMaxSize().readableWidth()) { IndexerList(client, version, snackbar, onEdit = { editing = it }) }
    }
}

// ---- Indexer list ----

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun IndexerList(client: ProwlarrClient, version: Int, snackbar: SnackbarHostState, onEdit: (Int) -> Unit) {
    val loader = rememberLoader(client, version) { client.indexers() }
    val health = rememberLoader(client, version) { runCatching { client.health() }.getOrDefault(emptyList()) }
    val apps = rememberLoader(client) { runCatching { client.apps() }.getOrDefault(emptyList()) }
    val tests = remember(client) { mutableStateMapOf<Int, IndexerTest>() }
    val busyIds = remember(client) { mutableStateMapOf<Int, Boolean>() }
    var testing by remember { mutableStateOf(false) }
    var syncing by remember { mutableStateOf(false) }
    var removing by remember { mutableStateOf<ProwlarrIndexer?>(null) }
    val scope = rememberCoroutineScope()

    fun reloadAll() { loader.reload(); health.reload() }

    LoadContent(loader) { list ->
        LazyColumn(Modifier.fillMaxSize()) {
            val warnings = health.state.let { if (it is Load.Ok) it.value else emptyList() }
            if (warnings.isNotEmpty()) item { HealthCard(warnings) }
            item {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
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
            if (list.isEmpty()) item { Text("No indexers yet. Use + to add one.", Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant) }
            else item {
                Text(
                    "Select an indexer to edit it.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                )
            }
            items(list, key = { it.id }) { ix ->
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
                    onRemove = { removing = ix },
                    onEdit = { onEdit(ix.id) },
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

    removing?.let { ix ->
        AlertDialog(
            onDismissRequest = { removing = null },
            title = { Text("Remove ${ix.name}?") },
            text = { Text("Prowlarr deletes it, and the next sync removes it from Radarr and Sonarr too.") },
            confirmButton = {
                TextButton(contentPadding = TextButtonPadding, onClick = {
                    removing = null
                    busyIds[ix.id] = true
                    scope.launch {
                        val msg = runCatching { client.deleteIndexer(ix.id) }.fold({ "Removed ${ix.name}" }, { "Couldn't remove ${ix.name}: ${it.message}" })
                        busyIds.remove(ix.id)
                        reloadAll()
                        snackbar.showSnackbar(msg)
                    }
                }) { ButtonLabel("Remove", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { removing = null }, contentPadding = TextButtonPadding) { ButtonLabel("Cancel") } },
        )
    }
}

@Composable
private fun HealthCard(entries: List<ProwlarrHealth>) {
    val cs = MaterialTheme.colorScheme
    Column(
        Modifier.padding(horizontal = 16.dp, vertical = 8.dp).fillMaxWidth()
            .background(cs.errorContainer, RoundedCornerShape(16.dp)).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        entries.forEach { h ->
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
private fun IndexerRow(ix: ProwlarrIndexer, test: IndexerTest?, busy: Boolean, onToggle: (Boolean) -> Unit, onRemove: () -> Unit, onEdit: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().padding(end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        // The name and stats open the edit page; the switch and bin keep their own jobs.
        Column(
            Modifier.weight(1f).clickable(enabled = !busy, onClickLabel = "Edit", onClick = onEdit)
                .padding(start = 16.dp, end = 4.dp, top = 10.dp, bottom = 10.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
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
        IconButton(onClick = onRemove, enabled = !busy) { Icon(Icons.Filled.Delete, "Remove ${ix.name}", tint = cs.onSurfaceVariant) }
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
private fun EditIndexerScreen(client: ProwlarrClient, id: Int, onBack: () -> Unit, onSaved: (String) -> Unit) {
    val loader = rememberLoader(client, id) { client.editInfo(id) }
    val title = (loader.state as? Load.Ok)?.value?.name ?: "Edit indexer"
    Scaffold(topBar = { BackHeader(title, onBack) }, containerColor = MaterialTheme.colorScheme.background) { padding ->
        Box(Modifier.padding(padding).fillMaxSize().readableWidth()) {
            LoadContent(loader) { edit -> EditIndexerForm(client, edit, onSaved) }
        }
    }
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
    val prioSrc = remember { MutableInteractionSource() }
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
        OutlinedTextField(
            value = name, onValueChange = { name = it }, label = { Text("Name") }, singleLine = true,
            keyboardOptions = tvKeyboard(KeyboardOptions()),
            modifier = Modifier.fillMaxWidth().tvTextInput(nameSrc), interactionSource = nameSrc,
        )
        SwitchRow("Enabled", "Off keeps it in Prowlarr but stops searches and syncing it to Radarr and Sonarr.", enabled) { enabled = it }
        if (edit.supportsRedirect) {
            SwitchRow("Redirect", "Send grabs straight to the site instead of through Prowlarr.", redirect) { redirect = it }
        }
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            OutlinedTextField(
                value = priority, onValueChange = { priority = it.filter(Char::isDigit).take(2) },
                label = { Text("Priority") }, singleLine = true, isError = !prioOk,
                keyboardOptions = tvKeyboard(KeyboardOptions(keyboardType = KeyboardType.Number)),
                modifier = Modifier.fillMaxWidth().tvTextInput(prioSrc), interactionSource = prioSrc,
            )
            Text("1 to 50. Lower wins when two indexers have the same release; 25 is the default.", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
        }
        if (edit.profiles.size > 1) Choice("Sync profile", edit.profiles, profileId) { profileId = it }
        if (edit.downloadClients.isNotEmpty()) {
            Choice("Download client", listOf(0 to "Prowlarr's default") + edit.downloadClients, clientId) { clientId = it }
        }
        if (edit.allTags.isNotEmpty()) Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Tags", style = MaterialTheme.typography.labelLarge)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                edit.allTags.forEach { (tid, label) ->
                    PillChip(label, selected = tags[tid] == true, onClick = { if (tags[tid] == true) tags.remove(tid) else tags[tid] = true })
                }
            }
            Text("Tags link the indexer to a proxy (such as FlareSolverr) or limit which apps get it.", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
        }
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
    Row(
        Modifier.fillMaxWidth().clickable { onChange(!checked) }.padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(label)
            help?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        Spacer(Modifier.width(12.dp))
        AppSwitch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun Choice(label: String, options: List<Pair<Int, String>>, selected: Int?, onPick: (Int) -> Unit) {
    Column {
        Text(label, style = MaterialTheme.typography.labelLarge)
        options.forEach { (v, text) ->
            Row(
                Modifier.fillMaxWidth().clickable { onPick(v) }.padding(vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RadioButton(selected = selected == v, onClick = { onPick(v) })
                Text(text, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
    }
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
    Scaffold(topBar = { BackHeader("Add indexer", onBack) }, containerColor = MaterialTheme.colorScheme.background) { padding ->
        Column(Modifier.padding(padding).fillMaxSize().readableWidth()) {
            PillSearchField(
                value = filter, onValueChange = { filter = it }, placeholder = "Find an indexer",
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
            LoadContent(templates) { all ->
                val q = filter.trim()
                val shown = if (q.isEmpty()) all else all.filter { it.name.contains(q, true) || it.description?.contains(q, true) == true }
                if (shown.isEmpty()) EmptyBox("No indexer matches \"$q\".", androidx.compose.material.icons.Icons.Filled.SearchOff)
                else LazyColumn {
                    items(shown) { t ->
                        Column(Modifier.fillMaxWidth().clickable { picked = t }.padding(horizontal = 16.dp, vertical = 10.dp)) {
                            Text(t.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                listOfNotNull(
                                    t.protocol.replaceFirstChar { it.uppercase() }.ifBlank { null },
                                    t.privacy?.let { privacyLabel(it) }, t.language,
                                ).joinToString(" · "),
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        HorizontalDivider()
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
    // Only the fields someone normally fills in; advanced ones keep Prowlarr's defaults.
    val fields = remember(template) {
        template.fields.filter { !it.hidden && !it.advanced && (it.type in TEXT_TYPES || it.type == "checkbox" || it.type == "select" || it.type == "info") }
    }
    var name by rememberSaveable(template.name) { mutableStateOf(template.name) }
    val values = remember(template) { mutableStateMapOf<String, JsonElement>().apply { fields.forEach { f -> f.value?.let { put(f.name, it) } } } }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val nameSrc = remember { MutableInteractionSource() }

    Scaffold(topBar = { BackHeader(template.name, onBack) }, containerColor = MaterialTheme.colorScheme.background) { padding ->
        Column(
            Modifier.padding(padding).fillMaxSize().readableWidth().verticalScroll(rememberScrollState()).imePadding().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            template.description?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            OutlinedTextField(
                value = name, onValueChange = { name = it }, label = { Text("Name") }, singleLine = true,
                keyboardOptions = tvKeyboard(KeyboardOptions()),
                modifier = Modifier.fillMaxWidth().tvTextInput(nameSrc), interactionSource = nameSrc,
            )
            fields.forEach { f -> FieldInput(f, values[f.name]) { values[f.name] = it } }
            error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) }
            Button(
                enabled = !saving, contentPadding = ButtonPadding, modifier = Modifier.fillMaxWidth(),
                onClick = {
                    saving = true; error = null
                    scope.launch {
                        runCatching { client.addIndexer(template, name.trim(), values.toMap()) }
                            .onSuccess { onAdded(name.trim().ifBlank { template.name }) }
                            .onFailure { error = it.message ?: "Couldn't add it" }
                        saving = false
                    }
                },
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
        "checkbox" -> Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(f.label)
                f.helpText?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant) }
            }
            AppSwitch(checked = (value as? JsonPrimitive)?.booleanOrNull == true, onCheckedChange = { onChange(JsonPrimitive(it)) })
        }
        "select" -> if (f.options.isEmpty()) TextInput(f, value, onChange) else Column {
            Text(f.label, style = MaterialTheme.typography.labelLarge)
            f.options.forEach { (label, v) ->
                Row(
                    Modifier.fillMaxWidth().clickable { onChange(v) }.padding(vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(selected = value == v, onClick = { onChange(v) })
                    Text(label, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
            f.helpText?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant) }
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
    OutlinedTextField(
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
