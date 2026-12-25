package dev.arrhub.auth

import dev.arrhub.ui.label
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.offset
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics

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
        QrSync.scanServer(context, { serverError = it }) { ticket ->
            serverBusy = true
            scope.launch {
                try {
                    val contents = QrSync.redeem(context, ticket)
                    contents.settings?.let { AppSettings.apply(context, it) }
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

    if (!dev.arrhub.tv.LocalIsTv.current) {
        PhoneSetup(vm, state, jellyfin, { showJellyfin = true }, onDone, serverBusy, serverError, ::scanServer) { copyFromPhone = true }
        return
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

/** Settings > Servers > Movies, Shows or Indexers: that server's own page. Saving touches only this server. */
@Composable
fun ServerPage(store: CredentialStore, service: ArrService, onDone: () -> Unit, onBack: () -> Unit, back: String = "Servers") {
    val vm: SetupViewModel = viewModel(key = "servers", factory = object : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T = SetupViewModel(store) as T
    })
    val state by vm.state.collectAsState()
    // What is saved, each time the page opens; edits in progress survive turning the phone.
    var loaded by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) { if (!loaded) { vm.load(service); loaded = true } }
    val form = state.forms.getValue(service)
    ServerForm(vm, service, back, onBack) {
        val busy = state.saving || form.test == TestState.Running
        if (state.offerSaveAnyway) {
            dev.arrhub.ui.MainButton(if (busy) "Testing…" else "Test again", { vm.saveOne(service, onDone, false) }, icon = dev.arrhub.ui.Glyph.Restart, enabled = !busy)
            dev.arrhub.ui.SideButton("Save anyway", { vm.saveOne(service, onDone, true) }, enabled = !busy)
        } else {
            dev.arrhub.ui.MainButton(if (state.saving) "Testing…" else "Save", { vm.saveOne(service, onDone, false) }, icon = dev.arrhub.ui.Glyph.Check, enabled = !busy)
            if (form.enabled) dev.arrhub.ui.SideButton("Test", { vm.test(service) }, icon = dev.arrhub.ui.Glyph.Restart, enabled = !busy)
        }
    }
}

/** The address, port and key of one server, with a switch at the top for whether it is used here at all. */
@Composable
private fun ServerForm(vm: SetupViewModel, service: ArrService, back: String, onBack: () -> Unit, foot: @Composable () -> Unit) {
    val state by vm.state.collectAsState()
    val form = state.forms.getValue(service)
    val name = service.displayName
    dev.arrhub.ui.SettingsFrame(
        service.label(), onBack, sub = "Your $name server", backTo = back, foot = foot,
        actions = { Box(Modifier.semantics { contentDescription = "Use $name" }) { dev.arrhub.ui.AppSwitch(form.enabled, { on -> vm.edit(service) { it.copy(enabled = on, expanded = on) } }) } },
    ) {
        if (!form.enabled) {
            dev.arrhub.ui.Prose("$name is switched off. Turn it on at the top to use it here.")
            state.error?.let { dev.arrhub.ui.Prose(it, Modifier.padding(top = 10.dp), 15.sp, MaterialTheme.colorScheme.error) }
            return@SettingsFrame
        }
        val missing = form.showErrors
        dev.arrhub.ui.Field(
            "Public address or IP", form.host, { vm.onHostChanged(service, it) }, placeholder = "${if (service == ArrService.RADARR) "movies" else if (service == ArrService.SONARR) "shows" else "indexers"}.example.com",
            type = KeyboardType.Uri, bad = form.hostStatus == FieldStatus.ERROR, help = if (form.hostStatus == FieldStatus.ERROR) (if (form.host.isBlank()) "The address is needed." else form.hostError) else null,
        )
        dev.arrhub.ui.PortAndHttps(form.port, { vm.onPortChanged(service, it) }, form.useHttps, { vm.onHttpsChanged(service, it) }, bad = form.portStatus == FieldStatus.ERROR)
        if (!form.useHttps && form.host.isNotBlank()) dev.arrhub.ui.Prose("Without HTTPS your API key is sent unencrypted over the internet.", Modifier.offset(y = (-4).dp).padding(bottom = 10.dp), 14.5.sp)
        dev.arrhub.ui.Field(
            "API key", form.apiKey, { v -> vm.edit(service) { it.copy(apiKey = v.trim()) } }, secret = true, placeholder = "Paste it here",
            bad = form.apiKeyLooksOdd || missing && form.apiKeyError != null,
            help = when {
                form.apiKeyLooksOdd -> "Keys are 32 letters and numbers. Check for a missing character."
                missing && form.apiKeyError != null -> "The API key is needed. It is in $name, under Settings, General."
                else -> "In $name, under Settings, General."
            },
        )
        dev.arrhub.ui.Field(
            "URL base", form.urlBase, { v -> vm.edit(service) { it.copy(urlBase = v.trim()) } }, placeholder = "Empty", type = KeyboardType.Uri, last = true,
            bad = form.urlBaseStatus == FieldStatus.ERROR, help = "Leave empty unless you set one in $name.",
        )
        when (val test = form.test) {
            is TestState.Ok -> dev.arrhub.ui.TickLine("Connected to ${test.status.instanceName.ifBlank { test.status.appName }} ${test.status.version}", Modifier.padding(top = 4.dp))
            is TestState.Failed -> {
                val white = MaterialTheme.colorScheme.onSurface
                Text(
                    androidx.compose.ui.text.buildAnnotatedString {
                        pushStyle(androidx.compose.ui.text.SpanStyle(color = white, fontWeight = androidx.compose.ui.text.font.FontWeight.Medium))
                        append(test.message.trimEnd('.') + ".")
                        pop()
                        if (form.isValid) append(" The server may just be offline. You can save these details and it will connect later.")
                    },
                    style = MaterialTheme.typography.bodyLarge.copy(fontSize = 15.sp, lineHeight = 22.5.sp), color = MaterialTheme.colorScheme.subText,
                )
            }
            TestState.Running -> dev.arrhub.ui.Prose("Testing…", size = 15.sp)
            TestState.Idle -> Unit
        }
        state.notice?.let { dev.arrhub.ui.Prose(it, Modifier.padding(top = 8.dp), 15.sp) }
    }
}

/** The first screen on a phone: the servers with how each is doing, then Test and save, or bring the setup from elsewhere. */
@Composable
private fun PhoneSetup(
    vm: SetupViewModel, state: SetupUiState, jellyfin: dev.arrhub.jellyfin.JellyfinConfig?, onJellyfin: () -> Unit, onDone: () -> Unit,
    serverBusy: Boolean, serverError: String?, onServer: () -> Unit, onCopy: () -> Unit,
) {
    var page by rememberSaveable { mutableStateOf<ArrService?>(null) }
    page?.let { service ->
        val leave = { page = null }
        androidx.activity.compose.BackHandler { leave() }
        val form = state.forms.getValue(service)
        ServerForm(vm, service, "Back", leave) {
            dev.arrhub.ui.MainButton("Done", { if (form.enabled && form.host.isNotBlank()) vm.test(service); leave() }, icon = dev.arrhub.ui.Glyph.Check)
            if (form.enabled) dev.arrhub.ui.SideButton("Test", { vm.test(service) }, icon = dev.arrhub.ui.Glyph.Restart, enabled = form.test != TestState.Running)
        }
        return
    }
    val cs = MaterialTheme.colorScheme
    Box(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        androidx.compose.foundation.Image(
            androidx.compose.ui.res.painterResource(dev.arrhub.R.drawable.welcome), null, Modifier.fillMaxWidth().height(360.dp),
            contentScale = androidx.compose.ui.layout.ContentScale.Crop,
        )
        Box(Modifier.fillMaxWidth().height(361.dp).background(androidx.compose.ui.graphics.Brush.verticalGradient(0f to cs.background.copy(alpha = 0.25f), 0.3f to cs.background.copy(alpha = 0f), 1f to cs.background)))
        Column(Modifier.fillMaxWidth().readableWidth().padding(start = 20.dp, end = 20.dp, top = 196.dp).navigationBarsPadding().padding(bottom = 12.dp)) {
            dev.arrhub.ui.SlimText("Plundarr", 42.sp, androidx.compose.ui.text.font.FontWeight.Normal)
            dev.arrhub.ui.Prose("Your movies and shows, in one place. Connect the servers you use, and you stay signed in until you log out.", Modifier.padding(top = 6.dp, bottom = 8.dp), 16.sp)
            @Composable fun line(title: String, glyph: androidx.compose.ui.graphics.vector.ImageVector, sub: String, bad: Boolean, open: () -> Unit) =
                dev.arrhub.ui.SlimRow(title, open, glyph = glyph, sub = sub, subColor = if (bad) cs.error else androidx.compose.ui.graphics.Color.Unspecified, chevron = true, height = 63.dp, size = 18.sp, subSize = 15.sp)
            @Composable fun server(service: ArrService, glyph: androidx.compose.ui.graphics.vector.ImageVector) {
                val f = state.forms.getValue(service)
                val blank = f.host.isBlank() && f.apiKey.isBlank()
                line(service.label(), glyph, service.displayName + " · " + when {
                    blank -> if (service.isLibrary) "Not set up" else "Optional"
                    !f.enabled -> "Not used"
                    f.test is TestState.Ok -> "Connected"
                    f.test == TestState.Running -> "Checking…"
                    f.test is TestState.Failed -> if (f.isValid) "No answer" else "Something is missing"
                    else -> "Not tested yet"
                }, !blank && f.enabled && f.test is TestState.Failed) {
                    if (blank && !f.enabled) vm.edit(service) { it.copy(enabled = true) }
                    page = service
                }
            }
            server(ArrService.RADARR, dev.arrhub.ui.Glyph.Film)
            server(ArrService.SONARR, dev.arrhub.ui.Glyph.Tv)
            line("Watching", dev.arrhub.ui.Glyph.Play, "Jellyfin · " + when { jellyfin == null -> "Optional"; !jellyfin.isReady -> "Sign in to turn it on"; else -> "Connected" }, false, onJellyfin)
            server(ArrService.PROWLARR, dev.arrhub.ui.Glyph.Servers)
            (serverError ?: state.error)?.let { dev.arrhub.ui.Prose(it, Modifier.padding(top = 6.dp), 15.sp, cs.error) }
            if (serverError == null && state.error == null) state.notice?.let { dev.arrhub.ui.Prose(it, Modifier.padding(top = 6.dp), 15.sp) }
            dev.arrhub.ui.MainButton(
                if (state.saving) "Testing…" else if (state.offerSaveAnyway) "Test again" else "Test and save", { vm.save(onDone, false) }, Modifier.fillMaxWidth().padding(top = 16.dp).height(56.dp),
                icon = dev.arrhub.ui.Glyph.Check, enabled = !state.saving, height = 56.dp,
            )
            if (state.offerSaveAnyway) dev.arrhub.ui.SideButton("Save anyway", { vm.save(onDone, true) }, Modifier.fillMaxWidth().padding(top = 10.dp), enabled = !state.saving)
            dev.arrhub.ui.ButtonRow(Modifier.fillMaxWidth().padding(top = 10.dp), gap = 10.dp) {
                Tight("Copy from a device", onCopy, dev.arrhub.ui.Glyph.Devices)
                Tight(if (serverBusy) "Connecting…" else "Plundarr Server", onServer, dev.arrhub.ui.Glyph.Servers, !serverBusy)
            }
            RestoreFromBackup(vm::applyRestore) { start, error ->
                Box(Modifier.fillMaxWidth().padding(top = 4.dp), contentAlignment = androidx.compose.ui.Alignment.Center) { dev.arrhub.ui.WordButton("Restore a backup", start) }
                if (error != null) dev.arrhub.ui.Prose(error, size = 15.sp, color = cs.error)
            }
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

/** Two long names side by side on a narrow phone. */
@Composable
private fun Tight(label: String, onClick: () -> Unit, icon: androidx.compose.ui.graphics.vector.ImageVector, enabled: Boolean = true) =
    dev.arrhub.ui.GlassButton(label, onClick, Modifier, icon, false, enabled, 54.dp, 16.dp, 14.sp, 17.dp, 5.dp, 4.dp)
