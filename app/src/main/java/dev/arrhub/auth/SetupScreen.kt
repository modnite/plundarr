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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

private val Green = Color(0xFF2E7D32)

/**
 * First-run setup. Settings has a page per server instead ([ServerPage]). Calls [onDone] once servers are saved.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SetupScreen(
    store: CredentialStore,
    onDone: () -> Unit,
) {
    val vm: SetupViewModel = viewModel(factory = object : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T = SetupViewModel(store) as T
    })
    val state by vm.state.collectAsState()

    // Optional Jellyfin remote: its own screen, opened from the row under the server cards.
    var showJellyfin by rememberSaveable { mutableStateOf(false) }
    var fromServer by rememberSaveable { mutableStateOf(false) }
    val jellyfin by AppGraph.jellyfinStore.config.collectAsState(initial = null)
    if (showJellyfin) {
        androidx.activity.compose.BackHandler { showJellyfin = false; fromServer = false }
        JellyfinSetupScreen(
            store = AppGraph.jellyfinStore,
            onDone = {
                showJellyfin = false
                // Plundarr Server filled in the rest, so signing in was the last step.
                if (fromServer) { fromServer = false; vm.save(onDone, false) }
            },
            onBack = { showJellyfin = false; fromServer = false },
        )
        return
    }

    val context = androidx.compose.ui.platform.LocalContext.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var serverBusy by remember { mutableStateOf(false) }
    var serverError by remember { mutableStateOf<String?>(null) }
    fun scanServer() {
        serverError = null
        val options = com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions.Builder().setBarcodeFormats(com.google.mlkit.vision.barcode.common.Barcode.FORMAT_QR_CODE).build()
        com.google.mlkit.vision.codescanner.GmsBarcodeScanning.getClient(context, options).startScan()
            .addOnSuccessListener { barcode ->
                val ticket = QrSync.parseServer(barcode.rawValue)
                if (ticket == null) { serverError = "That isn't a Plundarr Server code. It shows in Plundarr on the computer, under Settings, People and devices, Add a device."; return@addOnSuccessListener }
                serverBusy = true
                scope.launch {
                    try {
                        val contents = QrSync.redeem(ticket)
                        vm.applyRestore(contents)
                        val jf = contents.jellyfin
                        if (jf == null) vm.save(onDone, false) else {
                            AppGraph.jellyfinStore.config.first { it?.host == jf.host && it.port == jf.port }
                            fromServer = true
                            showJellyfin = true
                        }
                    } catch (e: BackupException) {
                        serverError = e.message
                    } finally { serverBusy = false }
                }
            }
            .addOnFailureListener { serverError = "The scanner couldn't start. Google Play services may still be downloading it. Try again in a minute." }
    }
    var copyFromPhone by rememberSaveable { mutableStateOf(false) }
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

    // The mockup's layout: one segmented switch for the four servers, the chosen one's fields under it,
    // the main button, and Copy / Restore at the bottom. No cards.
    val tabs = ArrService.entries.filter { it.isLibrary } + listOf<ArrService?>(null) + ArrService.entries.filter { !it.isLibrary }
    var tab by rememberSaveable { mutableStateOf(0) }
    Column(Modifier.fillMaxSize().imePadding()) {
        // Copy / Restore sit at the bottom of the screen when there is room, and scroll with the rest when not.
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
        val viewport = maxHeight
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        Column(
            Modifier
                .heightIn(min = viewport)
                .fillMaxWidth()
                .readableWidth()
                .padding(start = 20.dp, end = 20.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
        Column(verticalArrangement = Arrangement.spacedBy(18.dp)) {
            Column(Modifier.statusBarsPadding().padding(top = 36.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                // First run: the app's name in the accent over a large title.
                Text("Plundarr", style = MaterialTheme.typography.titleMedium.copy(fontSize = 15.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold), color = dev.arrhub.ui.LocalAccent.current)
                Text("Connect your servers", style = MaterialTheme.typography.headlineMedium.copy(fontSize = 30.sp, lineHeight = 33.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold, letterSpacing = (-0.6).sp))
            }
            Text(
                "Add Radarr, Sonarr or both. Jellyfin and Prowlarr are optional. You'll stay signed in until you log out.",
                style = MaterialTheme.typography.bodyLarge.copy(fontSize = 15.sp, lineHeight = 22.sp),
                color = MaterialTheme.colorScheme.subText,
            )
            dev.arrhub.ui.SegmentedSwitch(
                tabs.map { it?.displayName ?: "Jellyfin" }, tab, { tab = it },
                fontSize = 14.sp,
            )
            state.notice?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = dev.arrhub.ui.LocalAccent.current) }

            val svc = tabs[tab.coerceIn(0, tabs.lastIndex)]
            if (svc != null) ServiceForm(
                form = state.forms.getValue(svc),
                onEdit = { change -> vm.edit(svc, change) },
                onHost = { vm.onHostChanged(svc, it) },
                onPort = { vm.onPortChanged(svc, it) },
                onHttps = { vm.onHttpsChanged(svc, it) },
                onTest = { vm.test(svc) },
            ) else {
                // Jellyfin has its own sign-in screen; this tab says where it stands and opens it.
                val jf = jellyfin
                Text(
                    when {
                        jf == null -> "Watch your library and control Jellyfin players. Skip this if you don't use Jellyfin."
                        !jf.isReady -> "${jf.host} · sign in to turn it on."
                        else -> "Connected to ${jf.serverName ?: jf.host}."
                    },
                    style = MaterialTheme.typography.bodyMedium.copy(fontSize = 15.sp), color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedButton(onClick = { showJellyfin = true }, modifier = Modifier.fillMaxWidth().height(48.dp), contentPadding = ButtonPadding) {
                    ButtonLabel(when { jf == null -> "Set up Jellyfin"; !jf.isReady -> "Sign in"; else -> "Change Jellyfin" })
                }
            }

            SaveServers(state, "Test and save") { force -> vm.save(onDone, force) }
        }
            // Phones and TVs alike: the new device shows a QR code and a phone that's set up scans it and sends.
            Column(Modifier.padding(top = 24.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                serverError?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) }
                // A TV has no camera; it copies from a phone instead.
                if (!dev.arrhub.tv.LocalIsTv.current) OutlinedButton(onClick = { scanServer() }, enabled = !serverBusy, modifier = Modifier.fillMaxWidth().height(48.dp), contentPadding = ButtonPadding) { ButtonLabel(if (serverBusy) "Connecting…" else "Plundarr Server") }
                OutlinedButton(onClick = { copyFromPhone = true }, modifier = Modifier.fillMaxWidth().height(48.dp), contentPadding = ButtonPadding) { ButtonLabel("Copy from another device") }
                RestoreFromBackupButton(onRestored = vm::applyRestore, modifier = Modifier.fillMaxWidth().height(48.dp))
            }
        }
        }
        }
    }
}

/** Settings > Servers > Radarr, Sonarr or Prowlarr: that server's own page. Saving touches only this server. */
@Composable
fun ServerPage(store: CredentialStore, service: ArrService, onDone: () -> Unit, onBack: () -> Unit) {
    val vm: SetupViewModel = viewModel(key = "servers", factory = object : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T = SetupViewModel(store) as T
    })
    val state by vm.state.collectAsState()
    // What is saved, each time the page opens; edits in progress survive turning the phone.
    var loaded by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) { if (!loaded) { vm.load(service); loaded = true } }
    Column(Modifier.fillMaxSize().imePadding()) {
        dev.arrhub.ui.BackHeader(service.displayName, onBack)
        Column(
            Modifier.weight(1f).fillMaxWidth().readableWidth().verticalScroll(rememberScrollState()).navigationBarsPadding()
                .padding(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            ServiceForm(
                form = state.forms.getValue(service),
                onEdit = { change -> vm.edit(service, change) },
                onHost = { vm.onHostChanged(service, it) },
                onPort = { vm.onPortChanged(service, it) },
                onHttps = { vm.onHttpsChanged(service, it) },
                onTest = { vm.test(service) },
            )
            state.notice?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = dev.arrhub.ui.LocalAccent.current) }
            SaveServers(state, if (state.forms.getValue(service).enabled) "Test and save" else "Save") { force -> vm.saveOne(service, onDone, force) }
        }
    }
}

/** What went wrong, the main button, and "Save anyway" after a failed test. */
@Composable
private fun SaveServers(state: SetupUiState, label: String, save: (force: Boolean) -> Unit) {
    state.error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) }
    Button(onClick = { save(false) }, enabled = !state.saving, modifier = Modifier.fillMaxWidth().height(52.dp), contentPadding = ButtonPadding) {
        if (state.saving) {
            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = LocalContentColor.current)
            Spacer(Modifier.width(8.dp))
            ButtonLabel("Testing…")
        } else ButtonLabel(label)
    }
    if (state.offerSaveAnyway) {
        Text("The server may just be offline right now. You can save these details and it will connect later.", style = MaterialTheme.typography.bodySmall)
        TextButton(onClick = { save(true) }, modifier = Modifier.fillMaxWidth(), contentPadding = TextButtonPadding) { ButtonLabel("Save anyway") }
    }
}

/** Green tick circle for OK, red X circle for wrong, nothing when untouched. */
@Composable
private fun StatusIcon(status: FieldStatus, modifier: Modifier = Modifier) {
    when (status) {
        FieldStatus.OK -> Icon(dev.arrhub.ui.Glyph.Downloaded, "OK", tint = Green, modifier = modifier.size(22.dp))
        FieldStatus.ERROR -> Icon(dev.arrhub.ui.Glyph.Close, "Needs fixing", tint = MaterialTheme.colorScheme.error, modifier = modifier.size(22.dp))
        FieldStatus.NONE -> Unit
    }
}

@Composable
private fun ServiceForm(
    form: ServiceForm,
    onEdit: ((ServiceForm) -> ServiceForm) -> Unit,
    onHost: (String) -> Unit,
    onPort: (String) -> Unit,
    onHttps: (Boolean) -> Unit,
    onTest: () -> Unit,
) {
    var showKey by rememberSaveable(form.service) { mutableStateOf(false) }
    var showBase by rememberSaveable(form.service) { mutableStateOf(false) }
    val name = form.service.displayName
    Column(verticalArrangement = Arrangement.spacedBy(18.dp)) {
        // Whether this server is used at all: Radarr and Sonarr start on, Prowlarr off.
        dev.arrhub.ui.SwitchLine("Use $name", form.enabled, { on -> onEdit { it.copy(enabled = on, expanded = on) } })
        if (!form.enabled) {
            Text(form.summary, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            return@Column
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            run { val tvSrc = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }; dev.arrhub.ui.AppField(
                value = form.host,
                onValueChange = onHost,
                label = { Text("Public address or IP") },
                placeholder = { Text("${form.service.name.lowercase()}.example.com") },
                supportingText = if (form.hostStatus == FieldStatus.ERROR) ({ Text(form.hostError ?: "") }) else null,
                isError = form.hostStatus == FieldStatus.ERROR,
                trailingIcon = if (form.hostStatus == FieldStatus.NONE) null else ({ StatusIcon(form.hostStatus, Modifier.padding(end = 12.dp)) }),
                keyboardOptions = dev.arrhub.tv.tvKeyboard(KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next, autoCorrectEnabled = false)),
                modifier = Modifier.weight(1f).tvTextInput(tvSrc), interactionSource = tvSrc,
            ) }
            run { val tvSrc = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }; dev.arrhub.ui.AppField(
                value = form.port,
                onValueChange = onPort,
                label = { Text("Port") },
                isError = form.portStatus == FieldStatus.ERROR,
                keyboardOptions = dev.arrhub.tv.tvKeyboard(KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Next)),
                modifier = Modifier.width(96.dp).tvTextInput(tvSrc), interactionSource = tvSrc,
            ) }
        }
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            dev.arrhub.ui.SwitchLine("HTTPS", form.useHttps, onHttps)
            if (!form.useHttps && form.host.isNotBlank()) Text(
                "Without HTTPS your API key is sent unencrypted over the internet.",
                style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp), color = dev.arrhub.ui.StatusColors.warn,
            )
        }
        run { val tvSrc = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }; dev.arrhub.ui.AppField(
            value = form.apiKey,
            onValueChange = { v -> onEdit { it.copy(apiKey = v.trim()) } },
            label = { Text("API key") },
            placeholder = { Text("From Settings, General") },
            isError = form.apiKeyStatus == FieldStatus.ERROR,
            supportingText = when {
                form.apiKeyStatus == FieldStatus.ERROR && form.apiKeyError != null -> ({ Text(form.apiKeyError!!) })
                form.apiKeyLooksOdd -> ({ Text("Keys are 32 letters and numbers. Check for a missing character.") })
                else -> null
            },
            visualTransformation = if (showKey) VisualTransformation.None else PasswordVisualTransformation(),
            keyboardOptions = dev.arrhub.tv.tvKeyboard(KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done, autoCorrectEnabled = false)),
            trailingIcon = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    StatusIcon(form.apiKeyStatus)
                    dev.arrhub.ui.PlainIconButton(
                        if (showKey) dev.arrhub.ui.Glyph.EyeOff else dev.arrhub.ui.Glyph.Eye,
                        if (showKey) "Hide API key" else "Show API key", { showKey = !showKey },
                    )
                }
            },
            modifier = Modifier.fillMaxWidth().tvTextInput(tvSrc), interactionSource = tvSrc,
        ) }
        // Rarely needed, so it stays out of the way until asked for (or already set).
        if (showBase || form.urlBase.isNotBlank() || form.urlBaseStatus == FieldStatus.ERROR) {
            run { val tvSrc = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }; dev.arrhub.ui.AppField(
                value = form.urlBase,
                onValueChange = { v -> onEdit { it.copy(urlBase = v.trim()) } },
                label = { Text("URL base (optional)") },
                placeholder = { Text("/${form.service.name.lowercase()}") },
                supportingText = { Text("Leave empty unless you set one in Settings > General") },
                isError = form.urlBaseStatus == FieldStatus.ERROR,
                keyboardOptions = dev.arrhub.tv.tvKeyboard(KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false)),
                modifier = Modifier.fillMaxWidth().tvTextInput(tvSrc), interactionSource = tvSrc,
            ) }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(Modifier.weight(1f)) { TestResult(form.test) }
            if (!showBase && form.urlBase.isBlank()) TextButton(onClick = { showBase = true }, contentPadding = TextButtonPadding) { ButtonLabel("URL base") }
            TextButton(onClick = onTest, enabled = form.test != TestState.Running, contentPadding = TextButtonPadding) { ButtonLabel("Test $name") }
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
