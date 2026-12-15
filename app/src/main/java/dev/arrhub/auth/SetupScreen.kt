package dev.arrhub.auth

import dev.arrhub.ui.TextButton

import dev.arrhub.tv.tvTextInput
import dev.arrhub.ui.ButtonLabel
import dev.arrhub.ui.readableWidth
import dev.arrhub.ui.ButtonPadding
import dev.arrhub.ui.TextButtonPadding
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cancel
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.*
import dev.arrhub.ui.Button
import dev.arrhub.ui.OutlinedButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.statusBarsPadding
import dev.arrhub.ui.subText
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.compose.material.icons.filled.Dns
import dev.arrhub.AppGraph
import dev.arrhub.jellyfin.JellyfinSetupScreen

private val Green = Color(0xFF2E7D32)

/**
 * First-run setup, and "Edit servers" from Settings. Calls [onDone] once servers are saved.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SetupScreen(
    store: CredentialStore,
    onDone: () -> Unit,
    onBack: (() -> Unit)? = null,
    /** Open "Copy from another device" straight away (from the Settings row). */
    startCopy: Boolean = false,
) {
    val vm: SetupViewModel = viewModel(factory = object : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T = SetupViewModel(store) as T
    })
    val state by vm.state.collectAsState()

    // Optional Jellyfin remote: its own screen, opened from the row under the server cards.
    var showJellyfin by rememberSaveable { mutableStateOf(false) }
    val jellyfin by AppGraph.jellyfinStore.config.collectAsState(initial = null)
    if (showJellyfin) {
        androidx.activity.compose.BackHandler { showJellyfin = false }
        JellyfinSetupScreen(store = AppGraph.jellyfinStore, onDone = { showJellyfin = false }, onBack = { showJellyfin = false })
        return
    }

    val context = androidx.compose.ui.platform.LocalContext.current
    var copyFromPhone by rememberSaveable { mutableStateOf(startCopy) }
    if (copyFromPhone) {
        CopyFromDeviceDialog(
            onReceived = { contents ->
                contents.settings?.let { AppSettings.apply(context, it) }
                vm.applyRestore(contents, keepDeviceId = true)
                copyFromPhone = false
            },
            onDismiss = { copyFromPhone = false },
        )
    }

    Scaffold(
        topBar = {
            // Same header as the other secondary screens; first-run setup has nowhere to go back to.
            if (onBack != null) dev.arrhub.ui.BackHeader("Connect your servers", onBack)
            else Column(Modifier.statusBarsPadding().padding(start = 20.dp, end = 20.dp, top = 36.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                // First run: the app's name in the accent over a large title.
                Text("Plundarr", style = MaterialTheme.typography.titleMedium.copy(fontSize = 15.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold), color = MaterialTheme.colorScheme.primary)
                Text("Connect your servers", style = MaterialTheme.typography.headlineMedium.copy(fontSize = 30.sp, lineHeight = 33.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold, letterSpacing = (-0.6).sp))
            }
        },
    ) { padding ->
        Column(
            Modifier
                .padding(padding)
                .fillMaxSize()
                .readableWidth()
                .verticalScroll(rememberScrollState())
                .imePadding()
                .padding(horizontal = 20.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(
                "Add Radarr, Sonarr or both, and Prowlarr if you use it. Open a card to fill it in. Find each API key " +
                    "in the server's Settings > General. You'll stay signed in until you log out.",
                style = MaterialTheme.typography.bodyLarge.copy(fontSize = 15.sp, lineHeight = 22.sp),
                color = MaterialTheme.colorScheme.subText,
            )
            // Phones and TVs alike: the new device shows a QR code and a phone that's set up scans it and sends.
            OutlinedButton(onClick = { copyFromPhone = true }, modifier = Modifier.fillMaxWidth(), contentPadding = ButtonPadding) { ButtonLabel("Copy from another device") }
            RestoreFromBackupButton(onRestored = vm::applyRestore, modifier = Modifier.fillMaxWidth())
            state.notice?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary) }

            ArrService.entries.forEach { svc ->
                ServiceCard(
                    form = state.forms.getValue(svc),
                    onToggleExpanded = { vm.toggleExpanded(svc) },
                    onEdit = { change -> vm.edit(svc, change) },
                    onHost = { vm.onHostChanged(svc, it) },
                    onPort = { vm.onPortChanged(svc, it) },
                    onHttps = { vm.onHttpsChanged(svc, it) },
                    onTest = { vm.test(svc) },
                )
            }

            // Same card style as the server cards above it.
            Card(Modifier.fillMaxWidth().clickable { showJellyfin = true }) {
                ListItem(
                    colors = ListItemDefaults.colors(containerColor = androidx.compose.ui.graphics.Color.Transparent),
                    leadingContent = { Icon(Icons.Filled.Dns, null, tint = dev.arrhub.jellyfin.JellyfinAccent) },
                    headlineContent = { Text("Jellyfin (optional)") },
                    supportingContent = {
                        val jf = jellyfin
                        Text(
                            when {
                                jf == null -> "Watch your library and control Jellyfin players. Skip this if you don't use Jellyfin."
                                !jf.isReady -> "${jf.host} · tap to sign in"
                                else -> "Connected to ${jf.serverName ?: jf.host}"
                            }
                        )
                    },
                    trailingContent = { if (jellyfin?.isReady == true) StatusIcon(FieldStatus.OK) },
                )
            }

            state.error?.let {
                Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
            }

            Button(
                onClick = { vm.save(onDone) },
                enabled = !state.saving,
                modifier = Modifier.fillMaxWidth(), contentPadding = ButtonPadding) {
                if (state.saving) {
                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(8.dp))
                    ButtonLabel("Testing…")
                } else ButtonLabel("Test and save")
            }
            if (state.offerSaveAnyway) {
                Text(
                    "The server may just be offline right now. You can save these details and it will connect later.",
                    style = MaterialTheme.typography.bodySmall,
                )
                TextButton(onClick = { vm.save(onDone, force = true) }, modifier = Modifier.fillMaxWidth(), contentPadding = TextButtonPadding) {
                    ButtonLabel("Save anyway")
                }
            }
        }
    }
}

/** Green tick circle for OK, red X circle for wrong, nothing when untouched. */
@Composable
private fun StatusIcon(status: FieldStatus, modifier: Modifier = Modifier) {
    when (status) {
        FieldStatus.OK -> Icon(Icons.Filled.CheckCircle, "OK", tint = Green, modifier = modifier.size(22.dp))
        FieldStatus.ERROR -> Icon(Icons.Filled.Cancel, "Needs fixing", tint = MaterialTheme.colorScheme.error, modifier = modifier.size(22.dp))
        FieldStatus.NONE -> Unit
    }
}

@Composable
private fun ServiceCard(
    form: ServiceForm,
    onToggleExpanded: () -> Unit,
    onEdit: ((ServiceForm) -> ServiceForm) -> Unit,
    onHost: (String) -> Unit,
    onPort: (String) -> Unit,
    onHttps: (Boolean) -> Unit,
    onTest: () -> Unit,
) {
    var showKey by rememberSaveable(form.service) { mutableStateOf(false) }

    Card(Modifier.fillMaxWidth()) {
        // Header: always visible. Tap to expand or collapse.
        Row(
            Modifier
                .fillMaxWidth()
                .clickable {
                    // Always reachable with a remote: on an off card (Prowlarr starts off) it turns the card on.
                    if (form.enabled) onToggleExpanded() else onEdit { it.copy(enabled = true, expanded = true) }
                }
                .padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(if (form.service.isLibrary) form.service.displayName else "${form.service.displayName} (optional)", style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.width(8.dp))
                    if (form.enabled) {
                        if (form.test == TestState.Running) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                        else StatusIcon(form.cardStatus)
                    }
                }
                Text(
                    if (form.enabled && form.host.isNotBlank() && !form.expanded) "${form.summary} · ${form.host.trim()}" else form.summary,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            dev.arrhub.ui.AppSwitch(checked = form.enabled, onCheckedChange = { on -> onEdit { it.copy(enabled = on, expanded = on) } })
            if (form.enabled) {
                IconButton(onClick = onToggleExpanded) {
                    Icon(
                        if (form.expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                        contentDescription = if (form.expanded) "Collapse" else "Expand",
                    )
                }
            }
        }

        AnimatedVisibility(visible = form.enabled && form.expanded) {
            Column(
                Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                run { val tvSrc = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }; OutlinedTextField(
                    value = form.host,
                    onValueChange = onHost,
                    label = { Text("Public address or IP") },
                    placeholder = { Text("r.example.com or 203.0.113.5") },
                    supportingText = {
                        Text(
                            if (form.hostStatus == FieldStatus.ERROR) form.hostError ?: ""
                            else "No http:// needed. You can also paste a full URL."
                        )
                    },
                    isError = form.hostStatus == FieldStatus.ERROR,
                    trailingIcon = { StatusIcon(form.hostStatus) },
                    singleLine = true,
                    keyboardOptions = dev.arrhub.tv.tvKeyboard(KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next, autoCorrectEnabled = false)),
                    modifier = Modifier.fillMaxWidth().tvTextInput(tvSrc), interactionSource = tvSrc
                ) }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    run { val tvSrc = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }; OutlinedTextField(
                        value = form.port,
                        onValueChange = onPort,
                        label = { Text("Port") },
                        isError = form.portStatus == FieldStatus.ERROR,
                        trailingIcon = { StatusIcon(form.portStatus) },
                        singleLine = true,
                        keyboardOptions = dev.arrhub.tv.tvKeyboard(KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Next)),
                        modifier = Modifier.weight(1f).tvTextInput(tvSrc), interactionSource = tvSrc
                    ) }
                    Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                        Text("HTTPS", Modifier.weight(1f))
                        dev.arrhub.ui.AppSwitch(checked = form.useHttps, onCheckedChange = onHttps)
                    }
                }
                if (!form.useHttps && form.host.isNotBlank()) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.Warning, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.tertiary)
                        Spacer(Modifier.width(6.dp))
                        Text(
                            "Without HTTPS your API key is sent unencrypted over the internet.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.tertiary,
                        )
                    }
                }
                run { val tvSrc = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }; OutlinedTextField(
                    value = form.apiKey,
                    onValueChange = { v -> onEdit { it.copy(apiKey = v.trim()) } },
                    label = { Text("API key") },
                    isError = form.apiKeyStatus == FieldStatus.ERROR,
                    supportingText = {
                        when {
                            form.apiKeyStatus == FieldStatus.ERROR && form.apiKeyError != null -> Text(form.apiKeyError!!)
                            form.apiKeyLooksOdd -> Text("Keys are 32 letters and numbers. Check for a missing character.")
                            else -> Text("${form.service.displayName} > Settings > General > API Key")
                        }
                    },
                    singleLine = true,
                    visualTransformation = if (showKey) VisualTransformation.None else PasswordVisualTransformation(),
                    keyboardOptions = dev.arrhub.tv.tvKeyboard(KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done, autoCorrectEnabled = false)),
                    trailingIcon = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            StatusIcon(form.apiKeyStatus)
                            IconButton(onClick = { showKey = !showKey }) {
                                Icon(
                                    if (showKey) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                                    contentDescription = if (showKey) "Hide API key" else "Show API key",
                                )
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth().tvTextInput(tvSrc), interactionSource = tvSrc
                ) }
                run { val tvSrc = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }; OutlinedTextField(
                    value = form.urlBase,
                    onValueChange = { v -> onEdit { it.copy(urlBase = v.trim()) } },
                    label = { Text("URL base (optional)") },
                    placeholder = { Text("/${form.service.name.lowercase()}") },
                    supportingText = { Text("Leave empty unless you set one in Settings > General") },
                    isError = form.urlBaseStatus == FieldStatus.ERROR,
                    trailingIcon = { StatusIcon(form.urlBaseStatus) },
                    singleLine = true,
                    keyboardOptions = dev.arrhub.tv.tvKeyboard(KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false)),
                    modifier = Modifier.fillMaxWidth().tvTextInput(tvSrc), interactionSource = tvSrc
                ) }

                OutlinedButton(
                    onClick = onTest,
                    enabled = form.test != TestState.Running,
                    modifier = Modifier.fillMaxWidth(), contentPadding = ButtonPadding) { ButtonLabel("Test connection") }
                TestResult(form.test)
            }
        }
    }
}

@Composable
private fun TestResult(test: TestState) {
    when (test) {
        TestState.Idle -> Unit
        TestState.Running -> Row(verticalAlignment = Alignment.CenterVertically) {
            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
            Spacer(Modifier.width(8.dp))
            Text("Testing…", style = MaterialTheme.typography.bodySmall)
        }
        is TestState.Ok -> Row(verticalAlignment = Alignment.CenterVertically) {
            StatusIcon(FieldStatus.OK)
            Spacer(Modifier.width(8.dp))
            Text(
                "Connected to ${test.status.instanceName.ifBlank { test.status.appName }} ${test.status.version}",
                style = MaterialTheme.typography.bodySmall,
            )
        }
        is TestState.Failed -> Row(verticalAlignment = Alignment.CenterVertically) {
            StatusIcon(FieldStatus.ERROR)
            Spacer(Modifier.width(8.dp))
            Text(test.message, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
    }
}
