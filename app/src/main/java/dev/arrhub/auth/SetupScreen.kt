package dev.arrhub.auth

import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.focusGroup
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.FocusRequester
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

    TvSetup(vm, state, onDone, serverError, { showJellyfin = true }) { copyFromPhone = true }
}

/** The first screen on a TV: copy everything from a phone, or type it. */
@Composable
private fun TvSetup(vm: SetupViewModel, state: SetupUiState, onDone: () -> Unit, serverError: String?, onSignIn: () -> Unit, onCopy: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    var byHand by rememberSaveable { mutableStateOf(false) }
    // What was copied is saved at once; the page only stays when something is missing or a server doesn't answer.
    LaunchedEffect(state.notice) { if (state.notice != null && !byHand) { byHand = true; vm.save(onDone, false) } }
    if (byHand) {
        androidx.activity.compose.BackHandler { byHand = false }
        TvByHand(vm, state, onDone) { byHand = false }
        return
    }
    val start = remember { FocusRequester() }
    LaunchedEffect(Unit) { repeat(5) { kotlinx.coroutines.delay(80); if (runCatching { start.requestFocus() }.isSuccess) return@LaunchedEffect } }
    Box(Modifier.fillMaxSize().background(cs.background)) {
        androidx.compose.foundation.Image(
            androidx.compose.ui.res.painterResource(dev.arrhub.R.drawable.welcome), null, Modifier.fillMaxSize(),
            contentScale = androidx.compose.ui.layout.ContentScale.Crop, alignment = androidx.compose.ui.BiasAlignment(0.2f, -0.6f),
        )
        Box(Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Brush.horizontalGradient(0f to cs.background.copy(alpha = 0.87f), 0.55f to cs.background.copy(alpha = 0.4f), 1f to cs.background.copy(alpha = 0f))))
        Column(Modifier.padding(start = 64.dp, top = 84.dp)) {
            dev.arrhub.ui.SlimText("Plundarr", 58.sp, androidx.compose.ui.text.font.FontWeight.Normal)
            dev.arrhub.ui.Prose("Your movies and shows from Radarr, Sonarr and Jellyfin, on this TV.", Modifier.width(430.dp).padding(top = 8.dp, bottom = 26.dp), 19.sp, cs.onSurface)
            dev.arrhub.ui.SideButton("Copy from my phone", onCopy, Modifier.width(300.dp).focusRequester(start), icon = dev.arrhub.ui.Glyph.Devices, height = 60.dp)
            dev.arrhub.ui.SideButton("Sign in to Plundarr", onSignIn, Modifier.padding(top = 12.dp).width(300.dp), icon = dev.arrhub.ui.Glyph.People, height = 60.dp)
            dev.arrhub.ui.SideButton("Enter it by hand", { byHand = true }, Modifier.padding(top = 12.dp).width(300.dp), icon = dev.arrhub.ui.Glyph.Settings, height = 60.dp)
            dev.arrhub.ui.Prose(serverError ?: "Copying is quickest. It needs Plundarr on an Android phone on the same Wi-Fi.", Modifier.padding(top = 20.dp).width(420.dp), 15.5.sp, if (serverError != null) cs.error else cs.subText)
        }
    }
}

/** Typing it on a TV: the four servers on the left, the chosen one's address and key beside them. */
@Composable
private fun TvByHand(vm: SetupViewModel, state: SetupUiState, onDone: () -> Unit, onBack: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    var tab by rememberSaveable { mutableStateOf(0) }
    val tabs = listOf(ArrService.RADARR, ArrService.SONARR, null, ArrService.PROWLARR)
    val glyphs = listOf(dev.arrhub.ui.Glyph.Film, dev.arrhub.ui.Glyph.Tv, dev.arrhub.ui.Glyph.Play, dev.arrhub.ui.Glyph.Servers)
    val here = remember { FocusRequester() }
    LaunchedEffect(Unit) { repeat(5) { kotlinx.coroutines.delay(80); if (runCatching { here.requestFocus() }.isSuccess) return@LaunchedEffect } }
    // After a failed test, the server it is about.
    LaunchedEffect(state.error) {
        if (state.error != null) tabs.indexOfFirst { it != null && state.forms.getValue(it).let { f -> f.enabled && f.test is TestState.Failed } }.takeIf { it >= 0 }?.let { tab = it }
    }
    Column(Modifier.fillMaxSize().padding(start = 48.dp, end = 48.dp, top = 36.dp)) {
        dev.arrhub.ui.SlimText("Enter it by hand", 30.sp, androidx.compose.ui.text.font.FontWeight.Normal, fit = true)
        dev.arrhub.ui.SlimText("Fill in the ones you use. Press OK on a box to type.", 16.5.sp, androidx.compose.ui.text.font.FontWeight.Normal, cs.onSurfaceVariant, Modifier.padding(top = 2.dp, bottom = 14.dp), fit = true)
        Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(42.dp)) {
            Column(Modifier.width(260.dp).focusGroup()) {
                tabs.forEachIndexed { i, service ->
                    val on = i == tab
                    dev.arrhub.ui.SlimRow(
                        service?.label() ?: "Watching", { tab = i },
                        (if (on) Modifier.focusRequester(here).then(Modifier.background(cs.onSurface.copy(alpha = 0.12f), androidx.compose.foundation.shape.RoundedCornerShape(14.dp))) else Modifier)
                            .onFocusChanged { if (it.isFocused) tab = i },
                        glyph = glyphs[i], sub = service?.displayName ?: "Jellyfin", height = 70.dp,
                        trailing = if (service != null && state.forms.getValue(service).test is TestState.Ok) ({ Icon(dev.arrhub.ui.Glyph.Check, "Connected", Modifier.size(20.dp)) }) else null,
                    )
                }
                RestoreFromBackup(vm::applyRestore) { open, error ->
                    dev.arrhub.ui.ActionButton("Restore a backup", dev.arrhub.ui.Glyph.Restart, open, Modifier.padding(top = 22.dp))
                    if (error != null) dev.arrhub.ui.Prose(error, Modifier.padding(top = 8.dp), 14.5.sp, cs.error)
                }
            }
            androidx.compose.runtime.key(tab) {
                val service = tabs[tab]
                Column(Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
                    if (service == null) JellyfinSetupScreen(AppGraph.jellyfinStore, onDone = {}, onBack = onBack, inline = true)
                    else {
                        val buttons = @Composable {
                            state.error?.let { dev.arrhub.ui.Prose(it, Modifier.padding(top = 4.dp), 15.sp, cs.error) }
                            dev.arrhub.ui.ButtonRow(Modifier.fillMaxWidth().padding(top = 14.dp), gap = 10.dp) {
                                dev.arrhub.ui.MainButton(if (state.saving) "Testing…" else if (state.offerSaveAnyway) "Test again" else "Test and save", { vm.save(onDone, false) }, icon = dev.arrhub.ui.Glyph.Check)
                                if (state.offerSaveAnyway) dev.arrhub.ui.SideButton("Save anyway", { vm.save(onDone, true) })
                                dev.arrhub.ui.SideButton("Cancel", onBack)
                            }
                        }
                        ServerFields(vm, service, state.forms.getValue(service), buttons = buttons) { change -> change(); if (!state.forms.getValue(service).enabled) vm.edit(service) { it.copy(enabled = true) } }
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
    if (dev.arrhub.tv.LocalIsTv.current) { TvServerPanel(store, vm, state, service, loaded, onDone, onBack); return }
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

/** One server on a TV: a panel with its address and key, whether it answers, and Remove. */
@Composable
private fun TvServerPanel(store: CredentialStore, vm: SetupViewModel, state: SetupUiState, service: ArrService, loaded: Boolean, onDone: () -> Unit, onBack: () -> Unit) {
    val saved by store.allConfigs.collectAsState(initial = emptyMap())
    val form = state.forms.getValue(service)
    var removing by remember { mutableStateOf(false) }
    // Says at once whether the saved server answers.
    var asked by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(loaded, form.host, saved) {
        val now = saved[service]
        if (loaded && !asked && now != null && form.host == now.host && form.isValid) { asked = true; vm.test(service) }
    }
    dev.arrhub.ui.AppSheet(onBack, service.label(), foot = { _ ->
        dev.arrhub.ui.MainButton(if (state.saving) "Testing…" else if (state.offerSaveAnyway) "Test again" else "Test and save", { vm.saveOne(service, onDone, false) }, icon = dev.arrhub.ui.Glyph.Check)
        if (state.offerSaveAnyway) dev.arrhub.ui.SideButton("Save anyway", { vm.saveOne(service, onDone, true) })
        if (service in saved) dev.arrhub.ui.SideButton("Remove", { removing = true }, icon = dev.arrhub.ui.Glyph.Trash)
        else dev.arrhub.ui.SideButton("Cancel", onBack)
    }) { sheet -> ServerFields(vm, service, form, sheet.start) { it() } }
    if (!removing) return
    val name = service.displayName
    // Without Radarr and Sonarr there is nothing left to show.
    if (service.isLibrary && saved.keys.none { it.isLibrary && it != service }) dev.arrhub.ui.AppSheet({ removing = false }, "$name has to stay", foot = { s -> dev.arrhub.ui.MainButton("OK", { s.close {} }) }) {
        dev.arrhub.ui.Prose("Plundarr needs Radarr or Sonarr. To remove both, choose Log out in Settings.")
    } else dev.arrhub.ui.Ask("Remove $name?", "This TV stops using it. Nothing changes on the server.", "Remove", danger = true, icon = dev.arrhub.ui.Glyph.Trash, no = "Keep it", onDismiss = { removing = false }) {
        vm.edit(service) { it.copy(enabled = false) }
        vm.saveOne(service, onDone, false)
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
        ServerFields(vm, service, form) { it() }
        state.notice?.let { dev.arrhub.ui.Prose(it, Modifier.padding(top = 8.dp), 15.sp) }
    }
}

/** What is typed for one server, and whether it answered. [edit] runs each change. */
@Composable
private fun ServerFields(vm: SetupViewModel, service: ArrService, form: ServiceForm, start: FocusRequester? = null, buttons: @Composable () -> Unit = {}, edit: (change: () -> Unit) -> Unit) {
    val name = service.displayName
    val tv = dev.arrhub.tv.LocalIsTv.current
    val gap = if (start != null) 10.dp else 14.dp
    val base = @Composable {
        dev.arrhub.ui.Field(
            "URL base", form.urlBase, { v -> vm.edit(service) { it.copy(urlBase = v.trim()) } }, placeholder = "Empty", type = KeyboardType.Uri, last = true, below = if (tv) 0.dp else 14.dp,
            bad = form.urlBaseStatus == FieldStatus.ERROR, help = "Leave empty unless you set one in $name.",
        )
    }
    val missing = form.showErrors
    dev.arrhub.ui.Field(
        if (tv) "Address or IP" else "Public address or IP", form.host, { v -> edit { vm.onHostChanged(service, v) } }, if (start != null) Modifier.focusRequester(start) else Modifier, below = gap, placeholder = "${if (service == ArrService.RADARR) "movies" else if (service == ArrService.SONARR) "shows" else "indexers"}.example.com",
        type = KeyboardType.Uri, bad = form.hostStatus == FieldStatus.ERROR, help = if (form.hostStatus == FieldStatus.ERROR) (if (form.host.isBlank()) "The address is needed." else form.hostError) else null,
    )
    dev.arrhub.ui.PortAndHttps(form.port, { v -> edit { vm.onPortChanged(service, v) } }, form.useHttps, { v -> edit { vm.onHttpsChanged(service, v) } }, bad = form.portStatus == FieldStatus.ERROR)
    if (!form.useHttps && form.host.isNotBlank() && !(tv && atHome(form.host))) dev.arrhub.ui.Prose("Without HTTPS your API key is sent unencrypted over the internet.", Modifier.offset(y = (-4).dp).padding(bottom = 10.dp), 14.5.sp)
    dev.arrhub.ui.Field(
        "API key", form.apiKey, { v -> edit { vm.edit(service) { it.copy(apiKey = v.trim()) } } }, below = gap, secret = true, placeholder = "Paste it here",
        bad = form.apiKeyLooksOdd || missing && form.apiKeyError != null,
        help = when {
            form.apiKeyLooksOdd -> "Keys are 32 letters and numbers. Check for a missing character."
            missing && form.apiKeyError != null -> "The API key is needed. It is in $name, under Settings, General."
            else -> "In $name, under Settings, General."
        },
    )
    if (!tv) base()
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
    if (tv) {
        buttons() // before the box hardly anybody needs, so they are on the screen from the start
        androidx.compose.foundation.layout.Spacer(Modifier.height(14.dp))
        base()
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
            dev.arrhub.ui.SideButton("Sign in to Plundarr", onJellyfin, Modifier.fillMaxWidth().padding(top = 10.dp), icon = dev.arrhub.ui.Glyph.People)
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
/** Two long names side by side on a narrow phone. */
@Composable
private fun Tight(label: String, onClick: () -> Unit, icon: androidx.compose.ui.graphics.vector.ImageVector, enabled: Boolean = true) =
    dev.arrhub.ui.GlassButton(label, onClick, Modifier, icon, false, enabled, 54.dp, 16.dp, 14.sp, 17.dp, 5.dp, 4.dp)

/** An address inside the house, where nothing goes over the internet. */
internal fun atHome(host: String): Boolean {
    val h = host.trim()
    return Regex("^(10\\.|192\\.168\\.|127\\.|172\\.(1[6-9]|2\\d|3[01])\\.).*").matches(h) || !ServiceForm.isDomain(h) && h.any { it.isLetter() } && ':' !in h
}
