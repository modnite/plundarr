package dev.arrhub.auth

import kotlinx.coroutines.flow.first
import dev.arrhub.ui.softTap
import dev.arrhub.ui.TextButton

import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.draw.clip

import dev.arrhub.tv.tvTextInput
import dev.arrhub.tv.isTv
import dev.arrhub.ui.ButtonLabel
import dev.arrhub.ui.readableWidth
import dev.arrhub.ui.ButtonPadding
import dev.arrhub.ui.TextButtonPadding
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.*
import dev.arrhub.ui.AlertDialog
import dev.arrhub.ui.Button
import dev.arrhub.ui.OutlinedButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import dev.arrhub.AppGraph

/**
 * Settings > Copy and back up > Save backup. The user picks which servers go in the backup and whether API keys
 * are included, sets a passphrase, then chooses where to save the file (Drive, Downloads, etc.).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BackupScreen(store: CredentialStore, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val saved by store.allConfigs.collectAsState(initial = emptyMap())

    val jellyfin by AppGraph.jellyfinStore.config.collectAsState(initial = null)
    var includeJellyfin by remember { mutableStateOf(true) }
    var includeSettings by remember { mutableStateOf(true) }
    var selected by remember { mutableStateOf(setOf<ArrService>()) }
    LaunchedEffect(saved.keys) { selected = saved.keys }         // default: everything
    var includeKeys by remember { mutableStateOf(true) }
    var protect by remember { mutableStateOf(true) }
    var pass by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }

    val passError = when {
        pass.isEmpty() -> null
        pass.length < BackupCodec.MIN_PASSPHRASE -> "At least ${BackupCodec.MIN_PASSPHRASE} characters"
        confirm.isNotEmpty() && confirm != pass -> "Passphrases don't match"
        else -> null
    }
    val passOk = !protect || (pass.length >= BackupCodec.MIN_PASSPHRASE && pass == confirm)
    val jellyfinChosen = jellyfin != null && includeJellyfin
    val canBackup = !busy && (selected.isNotEmpty() || jellyfinChosen || includeSettings) && passOk

    val createFile = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        busy = true
        scope.launch {
            message = runCatching {
                val chosen = saved.values.filter { it.service in selected }
                    .map { if (includeKeys) it else it.copy(apiKey = "") }
                // Jellyfin holds an API key or sign-in token, never a password.
                val jf = jellyfin?.takeIf { includeJellyfin }?.let { if (includeKeys) it else it.copy(token = "") }
                val settings = if (includeSettings) AppSettings.snapshot(context) else null
                val bytes = withContext(Dispatchers.Default) { BackupCodec.encode(chosen, if (protect) pass.toCharArray() else null, jf, settings) }
                withContext(Dispatchers.IO) {
                    context.contentResolver.openOutputStream(uri, "wt")!!.use { it.write(bytes) }
                }
                "Backed up ${(chosen.map { it.service.displayName } + listOfNotNull(jf?.let { "Jellyfin" }, settings?.let { "app settings" })).joinToString(", ")}."
            }.getOrElse { "Backup failed: ${it.message}" }
            busy = false
        }
    }

    // The mockup: switch lines for what goes in the file, the passphrase, then Save and Restore at the bottom.
    Column(Modifier.fillMaxSize().imePadding()) {
        dev.arrhub.ui.BackHeader("Save backup", onBack)
        Column(
            Modifier.weight(1f).fillMaxWidth().readableWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(top = 8.dp),
        ) {
            dev.arrhub.ui.SectionLabel("Choose what to back up", Modifier.padding(bottom = 4.dp))
            if (saved.isEmpty() && jellyfin == null) Text("No servers are set up yet.", modifier = Modifier.padding(vertical = 12.dp))
            ArrService.entries.filter { it in saved }.forEach { svc ->
                Line(svc.displayName, null, svc in selected) { on -> selected = if (on) selected + svc else selected - svc }
            }
            if (jellyfin != null) Line("Jellyfin", null, includeJellyfin) { includeJellyfin = it }
            Line("App settings", "Theme, accent, layout, notifications", includeSettings) { includeSettings = it }
            Line(
                if (jellyfinChosen) "Include API keys and Jellyfin sign-in" else "Include API keys",
                if (includeKeys) "Restoring signs you straight back in" else "Only addresses are saved; you re-enter keys when restoring",
                includeKeys,
            ) { includeKeys = it }
            Line(
                "Protect with a passphrase",
                if (protect) "Can't be recovered if forgotten" else "No passphrase: restoring is one tap",
                protect, divider = false,
            ) { protect = it }
            if (!protect && includeKeys) Text(
                "Your API keys will be readable by anyone who gets this file, such as through a shared Drive " +
                    "folder or email. With a key, someone can control your Radarr and Sonarr" +
                    (if (jellyfinChosen) ", and your Jellyfin server and players. " else ". ") +
                    "Store it somewhere private, or turn off \"Include API keys\".",
                style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp), color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(top = 4.dp),
            )
            if (protect) Column(Modifier.padding(top = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                run { val tvSrc = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }; dev.arrhub.ui.AppField(
                    value = pass, onValueChange = { pass = it }, label = { Text("Passphrase") },
                    placeholder = { Text("Enter it twice to confirm") },
                    singleLine = true, visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = dev.arrhub.tv.tvKeyboard(KeyboardOptions(keyboardType = KeyboardType.Password)),
                    modifier = Modifier.fillMaxWidth().tvTextInput(tvSrc), interactionSource = tvSrc
                ) }
                if (pass.isNotEmpty()) run { val tvSrc = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }; dev.arrhub.ui.AppField(
                    value = confirm, onValueChange = { confirm = it },
                    placeholder = { Text("Again, to confirm") },
                    singleLine = true, visualTransformation = PasswordVisualTransformation(),
                    isError = passError != null, supportingText = passError?.let { e -> { Text(e) } },
                    keyboardOptions = dev.arrhub.tv.tvKeyboard(KeyboardOptions(keyboardType = KeyboardType.Password)),
                    modifier = Modifier.fillMaxWidth().tvTextInput(tvSrc), interactionSource = tvSrc
                ) }
            }
            message?.let { Text(it, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 16.dp)) }
            Spacer(Modifier.height(24.dp))
        }
        Column(
            Modifier.fillMaxWidth().readableWidth().navigationBarsPadding().padding(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Button(
                onClick = { createFile.launch("plundarr-backup-${LocalDate.now()}.json") },
                enabled = canBackup, modifier = Modifier.fillMaxWidth().height(52.dp), contentPadding = ButtonPadding) { ButtonLabel(if (busy) "Saving…" else "Save backup") }
        }
    }
}

/** Settings > Copy and back up: send this setup to another device or bring one here, and the backup file. */
@Composable
fun CopyBackupPage(store: CredentialStore, onBack: (() -> Unit)?, onSaveBackup: () -> Unit) = dev.arrhub.ui.SettingsFrame("Copy and back up", onBack) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val isTv = dev.arrhub.tv.LocalIsTv.current
    var sending by remember { mutableStateOf(false) }
    var copying by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }

    dev.arrhub.ui.SlimHeading("Another device", top = if (isTv) 0.dp else 8.dp, bottom = if (isTv) 4.dp else 12.dp)
    // Sending scans the other device's code, so it needs a camera: phones only.
    if (!isTv) dev.arrhub.ui.SlimRow("Send", { sending = true }, glyph = dev.arrhub.ui.Glyph.Backup, sub = "Scan the code on a phone or TV", chevron = true)
    dev.arrhub.ui.SlimRow("Copy here", { copying = true }, glyph = dev.arrhub.ui.Glyph.Devices, sub = "Bring the setup from another device", chevron = true, divider = !isTv)
    if (!isTv) {
        var connecting by remember { mutableStateOf(false) }
        dev.arrhub.ui.SlimRow(
            "Plundarr Server",
            {
                if (!connecting) QrSync.scanServer(context, { message = it }) { ticket ->
                    connecting = true
                    scope.launch {
                        message = try { QrSync.moveTo(context, store, ticket) } catch (e: BackupException) { e.message }
                        connecting = false
                    }
                }
            },
            glyph = dev.arrhub.ui.Glyph.Servers, sub = if (connecting) "Connecting…" else "Scan the code from Add a device", chevron = true, divider = false,
        )
    }
    dev.arrhub.ui.SlimHeading("Backup file", top = 26.dp, bottom = if (isTv) 4.dp else 12.dp)
    dev.arrhub.ui.SlimRow("Save backup", onSaveBackup, glyph = dev.arrhub.ui.Glyph.Download, sub = "Choose what to include", chevron = true)
    // Restoring here saves straight away what the file holds (servers without a key wait in Servers).
    RestoreFromBackup(onRestored = { c -> scope.launch { message = "Restored " + storeContents(store, c, replace = false) } }) { start, error ->
        dev.arrhub.ui.SlimRow(
            "Restore from backup", start, glyph = dev.arrhub.ui.Glyph.Restart, sub = error ?: "Pick a saved file", chevron = true, divider = false,
            subColor = if (error != null) MaterialTheme.colorScheme.error else androidx.compose.ui.graphics.Color.Unspecified,
        )
    }
    message?.let { Text(it, style = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.sp, lineHeight = 20.sp), color = dev.arrhub.ui.LocalAccent.current, modifier = Modifier.padding(top = 20.dp)) }

    if (sending) SendPage { sending = false }
    if (copying) CopyFromDeviceDialog(
        onReceived = { c ->
            copying = false
            c.settings?.let { AppSettings.apply(context, it) }
            scope.launch { message = "Copied " + storeContents(store, c, replace = true) }
        },
        onDismiss = { copying = false },
    )
}

/**
 * Saves what a backup or another device brought and says what it was: "Radarr, Sonarr and app settings."
 * [replace]: a copy from another device replaces the servers here, and its Jellyfin sign-in was already made
 * for this device. A backup only adds, and gets its own Jellyfin device ID.
 */
internal suspend fun storeContents(store: CredentialStore, contents: BackupContents, replace: Boolean): String {
    val ready = contents.servers.filter { it.apiKey.isNotBlank() }
    ready.forEach { store.save(it) }
    if (replace && ready.any { it.service.isLibrary }) ArrService.entries.filter { s -> contents.servers.none { it.service == s } }.forEach { store.clear(it) }
    // A server's setup file has Jellyfin's address but no sign-in: it must not replace one that works here.
    val signedIn = AppGraph.jellyfinStore.config.first()?.isReady == true
    contents.jellyfin?.takeIf { it.isReady || !signedIn }?.let { AppGraph.jellyfinStore.save(if (replace) it else it.copy(deviceId = dev.arrhub.jellyfin.JellyfinConfig.newDeviceId())) }
    val noKey = contents.servers.filter { it.apiKey.isBlank() }.map { it.service.displayName }
    val got = ready.map { it.service.displayName } + listOfNotNull(contents.jellyfin?.takeIf { it.isReady }?.let { "Jellyfin" }, contents.settings?.let { "app settings" })
    return got.joinToString(", ").ifEmpty { "nothing" } + "." + (if (noKey.isNotEmpty()) " Add the API key for ${noKey.joinToString(" and ")} in Servers." else "")
}

/** A switch line with an optional grey detail under the name, and a hairline. */
@Composable
private fun Line(title: String, detail: String?, checked: Boolean, divider: Boolean = true, onChange: (Boolean) -> Unit) {
    Column {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 51.dp).softTap(Modifier.toggleable(value = checked, role = androidx.compose.ui.semantics.Role.Switch, onValueChange = onChange))
                .padding(vertical = if (detail != null) 10.dp else 0.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(title, style = MaterialTheme.typography.bodyLarge.copy(fontSize = 16.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Medium))
                if (detail != null) Text(detail, style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            dev.arrhub.ui.AppSwitch(checked = checked, onCheckedChange = null)
        }
        if (divider) HorizontalDivider(thickness = 1.dp, color = MaterialTheme.colorScheme.outlineVariant)
    }
}

/**
 * "Restore from backup" button for SetupScreen: pick a file, enter the passphrase, and the
 * decoded servers are handed to [onRestored] to pre-fill the setup form.
 */
@Composable
fun RestoreFromBackupButton(onRestored: (BackupContents) -> Unit, modifier: Modifier = Modifier) = RestoreFromBackup(onRestored) { start, error ->
    OutlinedButton(onClick = start, modifier = modifier, contentPadding = ButtonPadding) { ButtonLabel("Restore from backup") }
    if (error != null) Text(error, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
}

/** Picks a backup file, asks for its passphrase when it has one, and hands over what was in it. [trigger] draws what starts it. */
@Composable
fun RestoreFromBackup(onRestored: (BackupContents) -> Unit, trigger: @Composable (start: () -> Unit, error: String?) -> Unit) {
    val context = LocalContext.current
    val restored: (BackupContents) -> Unit = { contents ->
        contents.settings?.let { AppSettings.apply(context, it) }
        onRestored(contents)
    }
    val scope = rememberCoroutineScope()
    var fileBytes by remember { mutableStateOf<ByteArray?>(null) }
    var pass by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }

    // Reads the chosen file (from the picker, or from the app's own folder on a TV) and restores it.
    fun restoreFrom(read: () -> ByteArray) {
        scope.launch {
            fileBytes = runCatching {
                withContext(Dispatchers.IO) { read() }.also { require(it.size < 1_000_000) }
            }.getOrNull()
            val bytes = fileBytes
            if (bytes == null) { error = "Couldn't read that file."; return@launch }
            // Unprotected backups restore straight away; protected ones open the passphrase dialog.
            runCatching { BackupCodec.needsPassphrase(bytes) }
                .onSuccess { needsPass ->
                    if (!needsPass) {
                        fileBytes = null
                        runCatching { BackupCodec.decode(bytes, null) }
                            .onSuccess(restored).onFailure { error = it.message }
                    }
                }
                .onFailure { fileBytes = null; error = it.message }
        }
    }

    val openFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        restoreFrom { context.contentResolver.openInputStream(uri)!!.use { it.readBytes() } }
    }

    // TVs such as Chromecast with Google TV often have no file picker. A backup copied from a PC into
    // Android/data/<app>/files/ is read directly instead (no storage permission needed).
    fun newestLocalBackup(): java.io.File? =
        context.getExternalFilesDir(null)?.listFiles { f -> f.isFile && f.name.endsWith(".json") && "backup" in f.name }
            ?.maxByOrNull { it.lastModified() }

    fun startRestore() {
        error = null
        val local = newestLocalBackup()
        if (local != null && context.isTv()) { restoreFrom { local.readBytes() }; return }
        try {
            openFile.launch(arrayOf("application/json", "application/octet-stream", "*/*"))
        } catch (_: android.content.ActivityNotFoundException) {
            if (local != null) restoreFrom { local.readBytes() }
            else error = "No file picker on this device. Copy the backup into Android/data/${context.packageName}/files/ and try again."
        }
    }

    trigger(::startRestore, error.takeIf { fileBytes == null })

    fileBytes?.let { bytes ->
        AlertDialog(
            onDismissRequest = { if (!busy) { fileBytes = null; pass = ""; error = null } },
            title = { Text("Enter backup passphrase") },
            text = {
                run { val tvSrc = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }; dev.arrhub.ui.AppField(
                    value = pass, onValueChange = { pass = it; error = null }, label = { Text("Passphrase") },
                    singleLine = true, visualTransformation = PasswordVisualTransformation(),
                    isError = error != null, supportingText = { error?.let { Text(it) } },
                    keyboardOptions = dev.arrhub.tv.tvKeyboard(KeyboardOptions(keyboardType = KeyboardType.Password)), modifier = Modifier.tvTextInput(tvSrc), interactionSource = tvSrc
                ) }
            },
            confirmButton = {
                TextButton(enabled = !busy && pass.isNotEmpty(), onClick = {
                    busy = true
                    scope.launch {
                        runCatching { withContext(Dispatchers.Default) { BackupCodec.decode(bytes, pass.toCharArray()) } }
                            .onSuccess { restored(it); fileBytes = null; pass = "" }
                            .onFailure { error = it.message ?: "Couldn't restore." }
                        busy = false
                    }
                }, contentPadding = TextButtonPadding) { ButtonLabel(if (busy) "Decrypting…" else "Restore") }
            },
            dismissButton = { TextButton(enabled = !busy, onClick = { fileBytes = null; pass = ""; error = null }, contentPadding = TextButtonPadding) { ButtonLabel("Cancel") } },
        )
    }
}
