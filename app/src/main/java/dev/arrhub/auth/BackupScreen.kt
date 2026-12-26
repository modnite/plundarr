package dev.arrhub.auth

import dev.arrhub.ui.label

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

    dev.arrhub.ui.SettingsFrame(
        "Save a backup", onBack, backTo = "Copy and back up",
        foot = {
            dev.arrhub.ui.MainButton(if (busy) "Saving…" else "Save backup", { createFile.launch("plundarr-backup-${LocalDate.now()}.json") }, icon = dev.arrhub.ui.Glyph.Folder, enabled = canBackup)
        },
    ) {
        @Composable fun line(title: String, sub: String?, checked: Boolean, onChange: (Boolean) -> Unit) = dev.arrhub.ui.SlimSwitchRow(title, checked, onChange, sub = sub, height = 52.dp)
        dev.arrhub.ui.SlimHeading("What goes in it", top = 0.dp)
        ArrService.entries.filter { it in saved }.forEach { svc ->
            line(svc.label(), svc.displayName, svc in selected) { on -> selected = if (on) selected + svc else selected - svc }
        }
        if (jellyfin != null) line("Watching", "Jellyfin", includeJellyfin) { includeJellyfin = it }
        line("App settings", "Theme, layout, notifications", includeSettings) { includeSettings = it }
        line("Keys and sign-in", if (includeKeys) "Restoring signs you straight back in" else "Only the addresses are saved", includeKeys) { includeKeys = it }
        line("Protect with a passphrase", null, protect) { protect = it }
        if (!protect && includeKeys) dev.arrhub.ui.Prose(
            "Anyone who gets this file can read your keys, and with them control your servers. Keep it somewhere private, or leave out Keys and sign-in.",
            Modifier.padding(top = 4.dp), 15.sp, MaterialTheme.colorScheme.error,
        )
        if (protect) {
            dev.arrhub.ui.Field("Passphrase", pass, { pass = it }, Modifier.padding(top = 6.dp), secret = true, below = 10.dp, bad = pass.isNotEmpty() && pass.length < BackupCodec.MIN_PASSPHRASE, help = passError?.takeIf { pass.length < BackupCodec.MIN_PASSPHRASE })
            dev.arrhub.ui.Field(
                "Again", confirm, { confirm = it }, secret = true, last = true, below = 0.dp, bad = passError != null && pass.length >= BackupCodec.MIN_PASSPHRASE,
                help = passError?.takeIf { pass.length >= BackupCodec.MIN_PASSPHRASE } ?: "It can't be recovered if you forget it.",
            )
        }
        message?.let { dev.arrhub.ui.Prose(it, Modifier.padding(top = 14.dp), 15.5.sp) }
    }
}

/** Settings > Copy and back up: send this setup to another device or bring one here, and the backup file. */
@Composable
fun CopyBackupPage(store: CredentialStore, onBack: (() -> Unit)?, onServers: () -> Unit = {}, onSaveBackup: () -> Unit) = dev.arrhub.ui.SettingsFrame("Copy and back up", onBack) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val isTv = dev.arrhub.tv.LocalIsTv.current
    var sending by remember { mutableStateOf(false) }
    var copying by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }

    @Composable fun line(title: String, glyph: androidx.compose.ui.graphics.vector.ImageVector, sub: String, bad: Boolean = false, onClick: () -> Unit) = dev.arrhub.ui.SlimRow(
        title, onClick, glyph = glyph, sub = sub, chevron = true, height = if (isTv) 74.dp else 70.dp, size = 18.sp, subSize = 15.sp, subColor = if (bad) MaterialTheme.colorScheme.error else androidx.compose.ui.graphics.Color.Unspecified,
    )
    if (!isTv) dev.arrhub.ui.SlimHeading("Another device", top = 0.dp)
    // Sending scans the other device's code, so it needs a camera: phones only.
    if (!isTv) line("Send", dev.arrhub.ui.Glyph.Devices, "Scan the code on a phone or TV") { sending = true }
    if (isTv) line("Copy from my phone", dev.arrhub.ui.Glyph.Devices, "Shows a code to scan with Plundarr on the phone") { copying = true }
    // The servers' own pages are where it is typed.
    if (isTv) line("Enter it by hand", dev.arrhub.ui.Glyph.Settings, "Addresses and keys", onClick = onServers)
    if (!isTv) line("Copy here", dev.arrhub.ui.Glyph.Download, "Bring the setup from another device") { copying = true }
    if (!isTv) {
        var connecting by remember { mutableStateOf(false) }
        line("Plundarr Server", dev.arrhub.ui.Glyph.Servers, if (connecting) "Connecting…" else "Scan the code from Add a device") {
            if (!connecting) QrSync.scanServer(context, { message = it }) { ticket ->
                connecting = true
                scope.launch {
                    message = try { QrSync.moveTo(context, store, ticket) } catch (e: BackupException) { e.message }
                    connecting = false
                }
            }
        }
    }
    if (!isTv) dev.arrhub.ui.SlimHeading("Backup file", top = 22.dp)
    line("Save a backup", dev.arrhub.ui.Glyph.Folder, "Choose what goes in it", onClick = onSaveBackup)
    // Restoring here saves straight away what the file holds (servers without a key wait in Servers).
    RestoreFromBackup(onRestored = { c -> scope.launch { message = "Restored " + storeContents(store, c, replace = false) } }) { start, error ->
        line("Restore a backup", dev.arrhub.ui.Glyph.Restart, error ?: "Pick a saved file", error != null, start)
    }
    message?.let { dev.arrhub.ui.Prose(it, Modifier.padding(top = 14.dp), 15.5.sp) }

    if (sending) SendPage { sending = false }
    if (copying) CopyHere(store, { copying = false }) { message = it }
}

/** Shows this device's code and saves what the other device sends; [onResult] gets the words for what came. */
@Composable
fun CopyHere(store: CredentialStore, onDismiss: () -> Unit, onResult: (String) -> Unit) {
    val context = LocalContext.current
    // Outlives the page with the code, which closes as soon as something arrives.
    val scope = remember { kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.Main) }
    CopyFromDeviceDialog(
        onReceived = { c ->
            onDismiss()
            c.settings?.let { AppSettings.apply(context, it) }
            scope.launch { onResult("Copied " + storeContents(store, c, replace = true)) }
        },
        onDismiss = onDismiss,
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
    var fileName by remember { mutableStateOf("This backup") }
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
        fileName = runCatching {
            context.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
        }.getOrNull()?.removeSuffix(".json") ?: "This backup"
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
        val close = { fileBytes = null; pass = ""; error = null }
        dev.arrhub.ui.AppSheet(
            { if (!busy) close() }, "Open the backup",
            foot = { sheet ->
                dev.arrhub.ui.MainButton(if (busy) "Opening…" else "Restore", {
                    busy = true
                    scope.launch {
                        runCatching { withContext(Dispatchers.Default) { BackupCodec.decode(bytes, pass.toCharArray()) } }
                            .onSuccess { found -> sheet.close { restored(found) } }
                            .onFailure { error = it.message ?: "Couldn't restore." }
                        busy = false
                    }
                }, icon = dev.arrhub.ui.Glyph.Restart, enabled = !busy && pass.isNotEmpty())
                dev.arrhub.ui.SideButton("Cancel", { sheet.close {} }, enabled = !busy)
            },
        ) {
            dev.arrhub.ui.Prose("$fileName is protected.", Modifier.padding(bottom = 12.dp), 16.sp)
            dev.arrhub.ui.Field("Passphrase", pass, { pass = it; error = null }, secret = true, last = true, below = 0.dp, bad = error != null, help = error)
        }
    }
}
