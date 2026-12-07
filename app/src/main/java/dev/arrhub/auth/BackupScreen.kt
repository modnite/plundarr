package dev.arrhub.auth

import dev.arrhub.ui.ButtonLabel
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
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import dev.arrhub.AppGraph

/**
 * Settings > Back up servers. The user picks which servers go in the backup and whether API keys
 * are included, sets a passphrase, then chooses where to save the file (Drive, Downloads, etc.).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BackupScreen(store: CredentialStore, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val saved by store.configs.collectAsState(initial = emptyMap())

    val jellyfin by AppGraph.jellyfinStore.config.collectAsState(initial = null)
    var includeJellyfin by remember { mutableStateOf(true) }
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
    val canBackup = !busy && (selected.isNotEmpty() || jellyfinChosen) && passOk

    val createFile = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        busy = true
        scope.launch {
            message = runCatching {
                val chosen = saved.values.filter { it.service in selected }
                    .map { if (includeKeys) it else it.copy(apiKey = "") }
                // Jellyfin holds an API key or sign-in token, never a password.
                val jf = jellyfin?.takeIf { includeJellyfin }?.let { if (includeKeys) it else it.copy(token = "") }
                val bytes = withContext(Dispatchers.Default) { BackupCodec.encode(chosen, if (protect) pass.toCharArray() else null, jf) }
                withContext(Dispatchers.IO) {
                    context.contentResolver.openOutputStream(uri, "wt")!!.use { it.write(bytes) }
                }
                "Backed up ${(chosen.map { it.service.displayName } + listOfNotNull(jf?.let { "Jellyfin" })).joinToString(" and ")}."
            }.getOrElse { "Backup failed: ${it.message}" }
            busy = false
        }
    }

    Scaffold(topBar = {
        TopAppBar(title = { Text("Back up servers") }, navigationIcon = { TextButton(onClick = onBack, contentPadding = TextButtonPadding) { ButtonLabel("Back") } })
    }) { padding ->
        Column(
            Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState()).imePadding().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("Choose what to back up", style = MaterialTheme.typography.titleMedium)
            if (saved.isEmpty() && jellyfin == null) Text("No servers are set up yet.")
            ArrService.entries.filter { it in saved }.forEach { svc ->
                val cfg = saved.getValue(svc)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(
                        checked = svc in selected,
                        onCheckedChange = { on -> selected = if (on) selected + svc else selected - svc },
                    )
                    Column {
                        Text(svc.displayName)
                        Text(cfg.baseUrl, style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            jellyfin?.let { jf ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = includeJellyfin, onCheckedChange = { includeJellyfin = it })
                    Column {
                        Text("Jellyfin remote")
                        Text(jf.baseUrl, style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = includeKeys, onCheckedChange = { includeKeys = it })
                Column {
                    Text(if (jellyfinChosen) "Include API keys and Jellyfin sign-in" else "Include API keys")
                    Text(
                        if (includeKeys) "Restoring signs you straight back in."
                        else "Only addresses are saved. You'll re-enter keys when restoring.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            HorizontalDivider()
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Protect with a passphrase", style = MaterialTheme.typography.titleMedium)
                    Text(
                        if (protect) "The file is encrypted. You'll need the passphrase to restore, and it can't be recovered if forgotten."
                        else "No passphrase: restoring is one tap.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(checked = protect, onCheckedChange = { protect = it })
            }
            if (!protect && includeKeys) {
                Row(verticalAlignment = Alignment.Top) {
                    Icon(Icons.Filled.Warning, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.error)
                    Spacer(Modifier.width(6.dp))
                    Text(
                        "Your API keys will be readable by anyone who gets this file, such as through a shared Drive " +
                            "folder or email. With a key, someone can control your Radarr and Sonarr" +
                            (if (jellyfinChosen) ", and your Jellyfin server and players. " else ". ") +
                            "Store it somewhere private, or turn off \"Include API keys\".",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error,
                    )
                }
            }
            if (protect) OutlinedTextField(
                value = pass, onValueChange = { pass = it }, label = { Text("Passphrase") },
                singleLine = true, visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                modifier = Modifier.fillMaxWidth(),
            )
            if (protect) OutlinedTextField(
                value = confirm, onValueChange = { confirm = it }, label = { Text("Confirm passphrase") },
                singleLine = true, visualTransformation = PasswordVisualTransformation(),
                isError = passError != null, supportingText = { passError?.let { Text(it) } },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                modifier = Modifier.fillMaxWidth(),
            )
            Button(
                onClick = { createFile.launch("plundarr-backup-${LocalDate.now()}.json") },
                enabled = canBackup, modifier = Modifier.fillMaxWidth(), contentPadding = ButtonPadding) { ButtonLabel(if (busy) "Saving…" else "Save backup") }
            message?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
        }
    }
}

/**
 * "Restore from backup" button for SetupScreen: pick a file, enter the passphrase, and the
 * decoded servers are handed to [onRestored] to pre-fill the setup form.
 */
@Composable
fun RestoreFromBackupButton(onRestored: (BackupContents) -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var fileBytes by remember { mutableStateOf<ByteArray?>(null) }
    var pass by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }

    val openFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            fileBytes = runCatching {
                withContext(Dispatchers.IO) {
                    context.contentResolver.openInputStream(uri)!!.use { it.readBytes() }
                }.also { require(it.size < 1_000_000) }
            }.getOrNull()
            val bytes = fileBytes
            if (bytes == null) { error = "Couldn't read that file."; return@launch }
            // Unprotected backups restore straight away; protected ones open the passphrase dialog.
            runCatching { BackupCodec.needsPassphrase(bytes) }
                .onSuccess { needsPass ->
                    if (!needsPass) {
                        fileBytes = null
                        runCatching { BackupCodec.decode(bytes, null) }
                            .onSuccess(onRestored).onFailure { error = it.message }
                    }
                }
                .onFailure { fileBytes = null; error = it.message }
        }
    }

    OutlinedButton(onClick = { error = null; openFile.launch(arrayOf("application/json", "application/octet-stream", "*/*")) },
        modifier = modifier, contentPadding = ButtonPadding) { ButtonLabel("Restore from backup") }
    if (fileBytes == null && error != null) {
        Text(error!!, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
    }

    fileBytes?.let { bytes ->
        AlertDialog(
            onDismissRequest = { if (!busy) { fileBytes = null; pass = ""; error = null } },
            title = { Text("Enter backup passphrase") },
            text = {
                OutlinedTextField(
                    value = pass, onValueChange = { pass = it; error = null }, label = { Text("Passphrase") },
                    singleLine = true, visualTransformation = PasswordVisualTransformation(),
                    isError = error != null, supportingText = { error?.let { Text(it) } },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                )
            },
            confirmButton = {
                TextButton(enabled = !busy && pass.isNotEmpty(), onClick = {
                    busy = true
                    scope.launch {
                        runCatching { withContext(Dispatchers.Default) { BackupCodec.decode(bytes, pass.toCharArray()) } }
                            .onSuccess { onRestored(it); fileBytes = null; pass = "" }
                            .onFailure { error = it.message ?: "Couldn't restore." }
                        busy = false
                    }
                }, contentPadding = TextButtonPadding) { ButtonLabel(if (busy) "Decrypting…" else "Restore") }
            },
            dismissButton = { TextButton(enabled = !busy, onClick = { fileBytes = null; pass = ""; error = null }, contentPadding = TextButtonPadding) { ButtonLabel("Cancel") } },
        )
    }
}
