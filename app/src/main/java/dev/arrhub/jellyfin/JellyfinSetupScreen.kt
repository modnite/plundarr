package dev.arrhub.jellyfin

import dev.arrhub.ui.subText
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import dev.arrhub.ui.softTap
import dev.arrhub.ui.TextButton

import dev.arrhub.tv.tvTextInput
import dev.arrhub.ui.ButtonLabel
import dev.arrhub.ui.DangerLabel
import dev.arrhub.ui.readableWidth
import dev.arrhub.ui.ButtonPadding
import dev.arrhub.ui.TextButtonPadding
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.*
import dev.arrhub.ui.AlertDialog
import dev.arrhub.ui.Button
import dev.arrhub.ui.OutlinedButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.net.URI

/**
 * Optional Jellyfin sign-in for the player remote. Reached from the first-run setup screen and from Settings.
 * Calls [onDone] after saving or removing; [onBack] leaves without changes.
 */
@OptIn(ExperimentalMaterial3Api::class, androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun JellyfinSetupScreen(store: JellyfinStore, onDone: () -> Unit, onBack: () -> Unit, onPlayback: (() -> Unit)? = null, inline: Boolean = false) {
    val scope = rememberCoroutineScope()
    val context = androidx.compose.ui.platform.LocalContext.current
    val existing by store.config.collectAsState(initial = null)
    var loaded by rememberSaveable { mutableStateOf(false) }

    var host by rememberSaveable { mutableStateOf("") }
    var port by rememberSaveable { mutableStateOf("8096") }
    var portEdited by rememberSaveable { mutableStateOf(false) }
    var https by rememberSaveable { mutableStateOf(false) }
    var urlBase by rememberSaveable { mutableStateOf("") }
    var mode by rememberSaveable { mutableStateOf(JellyfinAuth.USER) }
    var byCode by rememberSaveable { mutableStateOf(false) } // "Code": Quick Connect instead of a password
    var apiKey by rememberSaveable { mutableStateOf("") }
    var username by rememberSaveable { mutableStateOf("") }
    var password by remember { mutableStateOf("") } // never saved, not even across rotation
    var showSecret by rememberSaveable { mutableStateOf(false) }
    var signedNow by remember { mutableStateOf(0) } // counts sign-ins, to close the TV's page
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var confirmRemove by remember { mutableStateOf(false) }
    // Jellyfin turned the saved token away (401). Nothing was deleted: the address and username stay, and
    // only the password is needed to sign in again.
    val rejectedToken by JellyfinAuthState.rejectedToken.collectAsState()
    val signedOut = JellyfinAuthState.needsSignIn(existing, rejectedToken)
    val passwordFocus = remember { androidx.compose.ui.focus.FocusRequester() }

    // Pre-fill once from what's saved (including an address-only draft from a backup).
    LaunchedEffect(existing) {
        val c = existing ?: return@LaunchedEffect
        if (loaded) return@LaunchedEffect
        loaded = true
        host = c.host; port = c.port.toString(); portEdited = true; https = c.useHttps; urlBase = c.urlBase
        mode = c.auth
        if (c.auth == JellyfinAuth.API_KEY) apiKey = c.token else username = c.userName.orEmpty()
    }

    fun defaultPort(isDomain: Boolean, https: Boolean) = when {
        isDomain -> if (https) "443" else "80"
        https -> "8920"
        else -> "8096"
    }

    fun onHost(input: String) {
        val trimmed = input.trim()
        // Accept a pasted full URL like https://jf.example.com:8920/jellyfin
        if (trimmed.contains("://")) {
            runCatching { URI(trimmed) }.getOrNull()?.takeIf { it.host != null }?.let { u ->
                host = u.host.trim('[', ']')
                https = u.scheme.equals("https", true)
                port = if (u.port > 0) u.port.toString() else if (https) "443" else "80"
                portEdited = true
                u.path?.trim('/')?.takeIf { it.isNotEmpty() }?.let { urlBase = "/$it" }
                return
            }
        }
        val wasDomain = dev.arrhub.auth.ServiceForm.isDomain(host)
        host = trimmed
        if (!portEdited) {
            // Same rule as Radarr and Sonarr: a public domain goes through a reverse proxy on 443 (or 80),
            // an IP or LAN name (nas.local) uses Jellyfin's own port.
            val isDomain = dev.arrhub.auth.ServiceForm.isDomain(trimmed)
            if (isDomain != wasDomain) https = isDomain
            port = defaultPort(isDomain, https)
        }
    }


    val portNum = port.toIntOrNull()?.takeIf { it in 1..65535 }
    val secretOk = if (mode == JellyfinAuth.API_KEY) apiKey.isNotBlank() else username.isNotBlank()
    // A saved user token is re-used when the password is left empty and the user is the same, even if the
    // address changed (it's checked against the new address before saving).
    val reuseToken = mode == JellyfinAuth.USER && password.isEmpty() && !signedOut && existing?.let {
        it.isReady && it.auth == JellyfinAuth.USER && it.userName == username.trim()
    } == true
    val canSave = !busy && host.isNotBlank() && portNum != null && secretOk // an account may have no password

    fun save() {
        busy = true; error = null
        scope.launch {
            try {
                val base = JellyfinConfig(
                    host = host.trim(), port = portNum!!, useHttps = https, urlBase = urlBase.trim(),
                    deviceId = existing?.deviceId ?: JellyfinConfig.newDeviceId(),
                )
                suspend fun attempt(base: JellyfinConfig): JellyfinConfig = when {
                    mode == JellyfinAuth.API_KEY -> JellyfinClient.testApiKey(base.copy(token = apiKey.trim())).let { tested ->
                        // Playback needs a user. Keep the earlier choice, or pick the only user automatically.
                        val keep = existing?.takeIf { it.auth == JellyfinAuth.API_KEY && it.userId != null }
                        val only = if (keep == null) runCatching { JellyfinClient(tested).users().singleOrNull() }.getOrNull() else null
                        tested.copy(userId = keep?.userId ?: only?.id, userName = keep?.userName ?: only?.name)
                            .withPlaybackPrefsFrom(existing)
                    }
                    reuseToken -> try {
                        JellyfinClient.checkToken(
                            existing!!.copy(host = base.host, port = base.port, useHttps = base.useHttps, urlBase = base.urlBase)
                        )
                    } catch (e: JellyfinException) {
                        if (e.code == 401) throw JellyfinException("Sign in again: enter your password.", 401, e) else throw e
                    }
                    else -> JellyfinClient.signIn(base, username.trim(), password).withPlaybackPrefsFrom(existing)
                }
                val config = try {
                    attempt(dev.arrhub.auth.OwnKey.at(base))
                } catch (e: JellyfinException) {
                    // Domains behind Cloudflare (and many reverse proxies) only answer on 443/80, so a custom
                    // port like 8096 just times out. Try HTTPS on 443 once before giving up.
                    val unreachable = e.cause is java.net.SocketTimeoutException || e.cause is java.net.ConnectException
                    val isDomain = base.host.any(Char::isLetter) && !base.host.contains(':')
                    // Plain HTTP on 80 often only redirects to HTTPS (and a redirected sign-in loses its password),
                    // so any failure there is retried over HTTPS too.
                    val plain80 = base.port == 80 && !base.useHttps
                    if (!(unreachable || plain80) || !isDomain || base.port == 443 || (base.port == 80 && !plain80)) throw e
                    android.util.Log.w(LOG_TAG, "port ${base.port} unreachable on a domain; retrying HTTPS on 443")
                    val retried = runCatching { attempt(dev.arrhub.auth.OwnKey.at(base.copy(useHttps = true, port = 443))) }.getOrNull()
                        ?: throw JellyfinException(
                            (e.message ?: "Couldn't connect.") + " If this address goes through Cloudflare or a reverse proxy, " +
                                "only ports 443 and 80 work: turn on HTTPS and use port 443, or use the server's LAN IP.",
                            e.code, e,
                        )
                    https = true; port = "443"
                    retried
                }
                // Switching away from a user sign-in: end the old session on the server.
                existing?.takeIf { it.isReady && it.token != config.token }?.let { JellyfinClient(it).signOut() }
                store.save(config)
                urlBase = config.urlBase
                dev.arrhub.auth.OwnKey.signedIn(config)
                password = ""
                signedNow++
                onDone()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.w(LOG_TAG, "${if (mode == JellyfinAuth.API_KEY) "API key test" else "sign-in"} failed: ${e.javaClass.simpleName}: ${e.message}")
                error = e.message ?: "Couldn't connect to Jellyfin."
            } finally {
                busy = false
            }
        }
    }

    // Quick Connect: no password needed (handy on a TV). Shows a code to approve in any signed-in Jellyfin app.
    var qcCode by remember { mutableStateOf<String?>(null) }
    var qcJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    fun quickConnect() {
        error = null
        qcJob?.cancel()
        qcJob = scope.launch {
            try {
                val base = dev.arrhub.auth.OwnKey.at(JellyfinConfig(
                    host = host.trim(), port = portNum ?: return@launch, useHttps = https, urlBase = urlBase.trim(),
                    deviceId = existing?.deviceId ?: JellyfinConfig.newDeviceId(),
                ))
                val (code, secret) = JellyfinClient.quickConnectStart(base)
                qcCode = code
                val config = JellyfinClient.quickConnectFinish(base, secret)
                    ?: throw JellyfinException("The code expired. Try Quick Connect again.")
                existing?.takeIf { it.isReady && it.token != config.token }?.let { runCatching { JellyfinClient(it).signOut() } }
                config.withPlaybackPrefsFrom(existing).let { store.save(it); urlBase = it.urlBase; dev.arrhub.auth.OwnKey.signedIn(it) }
                qcCode = null
                signedNow++
                onDone()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                qcCode = null
                error = e.message ?: "Quick Connect failed."
            }
        }
    }

    // Signed in: how the connection is doing, then rows for who watches, the sign-in, playback and Remove, with
    // the sign-in form one tap away. Not signed in yet: the form.
    var editingLink by rememberSaveable { mutableStateOf(false) }
    val signedIn = existing?.isReady == true && !signedOut
    val saved = existing?.takeIf { it.isReady }
    val link by produceState<LinkState>(LinkState.Checking, saved) {
        value = LinkState.Checking
        value = try {
            LinkState.Ok(JellyfinClient.checkToken(saved ?: return@produceState).serverName)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w(LOG_TAG, "saved connection check failed: ${e.javaClass.simpleName}: ${e.message}")
            LinkState.Failed(e.message ?: "Couldn't reach Jellyfin.", signedOut = (e as? JellyfinException)?.code == 401)
        }
    }
    androidx.activity.compose.BackHandler(enabled = signedIn && editingLink) { editingLink = false }
    val tv = dev.arrhub.tv.LocalIsTv.current
    if (tv) {
        val cs = MaterialTheme.colorScheme
        // The sign-in page: with a code (nothing to type), a name and password, or an API key.
        var signing by rememberSaveable { mutableStateOf(false) }
        val reached = host.isNotBlank() && portNum != null
        fun sign() { signing = true; error = null; if (mode == JellyfinAuth.USER) { byCode = true; quickConnect() } }
        // Signed out by the server, or only the address was copied: straight to signing in.
        LaunchedEffect(loaded) { if (loaded && !signedIn && !inline && reached) sign() }
        LaunchedEffect(signedNow) { if (signedNow > 0) { signing = false; editingLink = false } }
        // A code that couldn't be had leaves the password.
        LaunchedEffect(error) { if (error != null && signing && byCode) byCode = false }
        val address: @Composable (androidx.compose.ui.focus.FocusRequester?) -> Unit = { start ->
            val gap = if (start != null) 10.dp else 14.dp
            dev.arrhub.ui.Field("Address or IP", host, ::onHost, if (start != null) Modifier.focusRequester(start) else Modifier, placeholder = "watch.example.com", type = KeyboardType.Uri, below = gap)
            dev.arrhub.ui.PortAndHttps(
                port, { port = it.filter(Char::isDigit).take(5); portEdited = true }, https,
                { https = it; if (!portEdited) port = defaultPort(dev.arrhub.auth.ServiceForm.isDomain(host), it) }, bad = port.isNotEmpty() && portNum == null,
            )
            if (!https && host.isNotBlank() && !dev.arrhub.auth.atHome(host)) dev.arrhub.ui.Prose("Without HTTPS your Jellyfin key or password is sent unencrypted over the internet.", Modifier.padding(bottom = gap), 14.5.sp)
            dev.arrhub.ui.Field("URL base", urlBase, { urlBase = it.trim() }, placeholder = "Empty", type = KeyboardType.Uri, last = true, help = "Leave empty unless you set one in Jellyfin.", below = 0.dp)
            if (error != null && !signing) dev.arrhub.ui.Prose(error!!, Modifier.padding(top = 8.dp), 15.sp, cs.error)
        }
        val next: () -> Unit = { if (reached) sign() else error = "Fill in the address first." }
        val config = existing
        val words = when (val s = link) {
            LinkState.Checking -> "Checking your server…"
            is LinkState.Ok -> "Connected to ${s.serverName ?: "your server"}" + (config?.userName?.let { ", signed in as $it." } ?: ".")
            is LinkState.Failed -> "Can't reach it right now. ${s.reason}"
        }
        val wordsColor = if (link is LinkState.Failed) cs.error else cs.subText
        if (inline) {
            if (signedIn && !editingLink) {
                dev.arrhub.ui.Prose(words, Modifier.padding(top = 6.dp, bottom = 18.dp), 17.sp, wordsColor)
                dev.arrhub.ui.ButtonRow(Modifier.fillMaxWidth(), gap = 10.dp) {
                    dev.arrhub.ui.MainButton("Change server", { editingLink = true }, icon = dev.arrhub.ui.Glyph.Settings)
                    dev.arrhub.ui.SideButton("Sign out of Jellyfin", { confirmRemove = true }, icon = dev.arrhub.ui.Glyph.LogOut)
                }
            } else {
                address(null)
                dev.arrhub.ui.ButtonRow(Modifier.fillMaxWidth().padding(top = 14.dp), gap = 10.dp) {
                    dev.arrhub.ui.MainButton("Sign in", next, icon = dev.arrhub.ui.Glyph.Check)
                    dev.arrhub.ui.SideButton("Cancel", onBack)
                }
            }
        } else if (signedIn && !editingLink) dev.arrhub.ui.AppSheet(onBack, "Watching") { sheet ->
            dev.arrhub.ui.Prose(words, Modifier.padding(bottom = 8.dp), 17.sp, wordsColor)
            @Composable fun line(title: String, sub: String, value: String? = null, modifier: Modifier = Modifier, onClick: () -> Unit) =
                dev.arrhub.ui.SlimRow(title, onClick, modifier, sub = sub, value = value, chevron = true, height = 70.dp)
            val key = config!!.auth == JellyfinAuth.API_KEY
            val users by produceState<List<JfUser>>(emptyList(), config.token) { if (key) value = runCatching { JellyfinClient(config).users() }.getOrDefault(emptyList()) }
            var picking by remember { mutableStateOf(false) }
            // With a person's own sign-in, watching as somebody else means signing in as them.
            line("Watch as", "Whose place in each title is kept", config.userName ?: "Choose", Modifier.focusRequester(sheet.start)) { if (key) picking = users.isNotEmpty() else sign() }
            if (onPlayback != null) line("Playback", "Quality, subtitles, skipping", onClick = onPlayback)
            line("Change server", "Address and sign-in") { editingLink = true }
            line("Sign out of Jellyfin", "Movies and shows stay") { confirmRemove = true }
            if (picking) dev.arrhub.ui.PickSheet("Who is watching?", users.map { it.name }, users.indexOfFirst { it.id == config.userId }, { picking = false }, note = "Plundarr keeps this person’s place in every movie and show.") { i ->
                scope.launch { store.save(config.copy(userId = users[i].id, userName = users[i].name)) }
            }
        } else dev.arrhub.ui.AppSheet({ if (signedIn) editingLink = false else onBack() }, "Watching", foot = { _ ->
            dev.arrhub.ui.MainButton("Sign in", next, icon = dev.arrhub.ui.Glyph.Check)
            if (existing != null) dev.arrhub.ui.SideButton("Remove", { confirmRemove = true }, icon = dev.arrhub.ui.Glyph.Trash)
            else dev.arrhub.ui.SideButton("Cancel", onBack)
        }) { sheet -> address(sheet.start) }
        if (signing) dev.arrhub.ui.FullPage({ qcJob?.cancel(); qcCode = null; signing = false; error = null }) {
            val leave = { qcJob?.cancel(); qcCode = null; signing = false; error = null }
            val first = remember { androidx.compose.ui.focus.FocusRequester() }
            LaunchedEffect(byCode, mode) { repeat(5) { kotlinx.coroutines.delay(80); if (runCatching { first.requestFocus() }.isSuccess) return@LaunchedEffect } }
            val named = { qcJob?.cancel(); qcCode = null; byCode = false; mode = JellyfinAuth.USER; error = null }
            val coded = { mode = JellyfinAuth.USER; error = null; byCode = true; quickConnect() }
            Column(Modifier.padding(start = 64.dp, top = 70.dp, end = 48.dp).then(if (byCode && mode == JellyfinAuth.USER) Modifier else Modifier.width(600.dp)).verticalScroll(androidx.compose.foundation.rememberScrollState())) {
                dev.arrhub.ui.SlimText("Sign in to Jellyfin", 32.sp, androidx.compose.ui.text.font.FontWeight.Normal, fit = true)
                if (byCode && mode == JellyfinAuth.USER) {
                    dev.arrhub.ui.Prose("On your phone or computer, open Jellyfin, go to your profile, choose Quick Connect and enter this code.", Modifier.width(640.dp).padding(top = 10.dp, bottom = 34.dp), 18.5.sp)
                    Box(Modifier.height(110.dp), contentAlignment = Alignment.CenterStart) {
                        val got = qcCode
                        if (got != null) androidx.compose.material3.Text(got.chunked(3).joinToString(" "), maxLines = 1, style = MaterialTheme.typography.displayLarge.copy(fontSize = 92.sp, lineHeight = 100.sp, letterSpacing = 4.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Medium))
                        else dev.arrhub.ui.SlimText("Getting a code…", 32.sp, androidx.compose.ui.text.font.FontWeight.Normal, cs.onSurfaceVariant)
                    }
                    dev.arrhub.ui.SlimText("The TV signs in by itself after that", 18.sp, androidx.compose.ui.text.font.FontWeight.Normal, cs.onSurfaceVariant, Modifier.padding(top = 10.dp, bottom = 34.dp), fit = true)
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        dev.arrhub.ui.MainButton("Use a password", named, Modifier.width(210.dp).focusRequester(first), icon = dev.arrhub.ui.Glyph.People)
                        dev.arrhub.ui.SideButton("Cancel", leave, Modifier.width(140.dp))
                    }
                    return@Column
                }
                androidx.compose.foundation.layout.Spacer(Modifier.height(22.dp))
                val key = mode == JellyfinAuth.API_KEY
                if (key) dev.arrhub.ui.Field("API key", apiKey, { apiKey = it.trim() }, Modifier.focusRequester(first), secret = true, last = true, placeholder = "Press OK to type", help = "In Jellyfin, under Dashboard, API Keys. It can control every player on the server.")
                else {
                    dev.arrhub.ui.Field("Username", username, { username = it }, if (username.isBlank()) Modifier.focusRequester(first) else Modifier, placeholder = "Press OK to type")
                    dev.arrhub.ui.Field(
                        "Password", password, { password = it }, if (username.isBlank()) Modifier else Modifier.focusRequester(first), secret = true, last = true, placeholder = "Press OK to type",
                        help = if (reuseToken) "Leave it empty to keep the current sign-in." else "Used once to sign in. Plundarr never keeps your password.",
                    )
                }
                error?.let { dev.arrhub.ui.Prose(it, Modifier.padding(top = 4.dp), 16.sp, cs.error) }
                dev.arrhub.ui.ButtonRow(Modifier.fillMaxWidth().padding(top = 20.dp), gap = 12.dp) {
                    dev.arrhub.ui.MainButton(if (busy) "Connecting…" else if (key) "Test and save" else "Sign in", {
                        if (canSave) save() else if (!busy) error = if (key) "Type the API key first." else "Type the name first."
                    }, icon = dev.arrhub.ui.Glyph.Check)
                    dev.arrhub.ui.SideButton("Use a code", coded, icon = dev.arrhub.ui.Glyph.Servers)
                    if (key) dev.arrhub.ui.SideButton("Use a password", named)
                    else dev.arrhub.ui.SideButton("Use an API key", { byCode = false; mode = JellyfinAuth.API_KEY; error = null })
                }
            }
        }
        if (confirmRemove) dev.arrhub.ui.Ask(
            "Sign out of Jellyfin?", "Movies and shows stay in the list. Playing them here needs a new sign-in.", "Sign out",
            danger = true, icon = dev.arrhub.ui.Glyph.LogOut, no = "Stay signed in", onDismiss = { confirmRemove = false },
        ) { scope.launch { existing?.let { JellyfinClient(it).signOut() }; store.clear(); editingLink = false; onDone(); dev.arrhub.auth.OwnKey.forget() } }
        return
    }
    val code = qcCode
    if (code != null) {
        val stop = { qcJob?.cancel(); qcCode = null }
        androidx.activity.compose.BackHandler { stop() }
        dev.arrhub.ui.SettingsFrame("Sign in with a code", stop, backTo = "Watching", foot = { dev.arrhub.ui.SideButton("Cancel", stop) }) {
            dev.arrhub.ui.Prose("In Jellyfin, on a phone or computer where you are signed in, open your profile, choose Quick Connect and enter this code.")
            Box(Modifier.fillMaxWidth().padding(top = 44.dp, bottom = 10.dp), contentAlignment = Alignment.Center) {
                dev.arrhub.ui.SlimText(code.chunked(3).joinToString(" "), 68.sp, androidx.compose.ui.text.font.FontWeight.Medium, fit = true)
            }
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                dev.arrhub.ui.SlimText("Plundarr signs in by itself after that", 16.sp, androidx.compose.ui.text.font.FontWeight.Normal, MaterialTheme.colorScheme.onSurfaceVariant, fit = true)
            }
        }
        return
    }
    if (signedIn && !editingLink) dev.arrhub.ui.SettingsFrame(
        "Watching", onBack, sub = "Your Jellyfin server", backTo = "Servers",
        foot = { dev.arrhub.ui.SideButton("Remove Jellyfin", { confirmRemove = true }, icon = dev.arrhub.ui.Glyph.Trash, enabled = !busy) },
    ) {
        dev.arrhub.ui.TickLine(
            when (val s = link) {
                LinkState.Checking -> "Checking your server…"
                is LinkState.Ok -> "Connected to ${s.serverName ?: "your server"}"
                is LinkState.Failed -> "Can't reach it right now. ${s.reason}"
            },
            Modifier.padding(bottom = 10.dp), bad = link is LinkState.Failed,
        )
        val config = existing!!
        @Composable fun line(title: String, sub: String, value: String? = null, bad: Boolean = false, onClick: (() -> Unit)?) = dev.arrhub.ui.SlimRow(
            title, onClick, sub = sub, value = value, chevron = onClick != null, height = 72.dp, size = 18.sp, subSize = 15.sp, subColor = if (bad) MaterialTheme.colorScheme.error else Color.Unspecified,
        )
        if (config.auth == JellyfinAuth.API_KEY) {
            val users by produceState<List<JfUser>?>(null, config.token) { value = runCatching { JellyfinClient(config).users() }.getOrDefault(emptyList()) }
            var picking by remember { mutableStateOf(false) }
            val list = users.orEmpty()
            line("Watch as", "Whose place in each title is kept", config.userName ?: "Choose", config.userId == null, if (list.isNotEmpty()) ({ picking = true }) else null)
            if (picking) dev.arrhub.ui.PickSheet("Watch as", list.map { it.name }, list.indexOfFirst { it.id == config.userId }, { picking = false }) { i ->
                scope.launch { store.save(config.copy(userId = list[i].id, userName = list[i].name)) }
            }
        } else line("Watch as", "Whose place in each title is kept", config.userName, onClick = null)
        if (onPlayback != null) line("Playback", "Quality, subtitles, skipping", onClick = onPlayback)
        line("Change server or sign-in", "Name, code or API key") { editingLink = true }
    } else {
        val reached = host.isNotBlank() && portNum != null
        dev.arrhub.ui.SettingsFrame(
            "Watching", { if (signedIn) editingLink = false else onBack() }, sub = "Your Jellyfin server", backTo = if (signedIn) "Back" else if (onPlayback != null) "Servers" else "Back",
            foot = {
                if (mode == JellyfinAuth.USER && byCode) dev.arrhub.ui.MainButton("Get a code", ::quickConnect, icon = dev.arrhub.ui.Glyph.Check, enabled = !busy && reached)
                else dev.arrhub.ui.MainButton(if (busy) "Connecting…" else if (mode == JellyfinAuth.USER) "Sign in" else "Test and save", ::save, icon = dev.arrhub.ui.Glyph.Check, enabled = canSave)
                if (existing != null && !signedIn) dev.arrhub.ui.SideButton("Remove", { confirmRemove = true }, icon = dev.arrhub.ui.Glyph.Trash, enabled = !busy)
            },
        ) {
            val failed = link as? LinkState.Failed
            if (saved != null && (signedOut || failed != null)) dev.arrhub.ui.Prose(
                when {
                    !signedOut && failed?.signedOut != true -> "Saved, but Jellyfin can't be reached right now. ${failed?.reason.orEmpty()}"
                    saved.auth == JellyfinAuth.USER -> "Jellyfin signed this device out. Enter your password to sign in again."
                    else -> "Jellyfin no longer accepts this API key. Enter a new one."
                },
                Modifier.padding(bottom = 12.dp), 15.sp, MaterialTheme.colorScheme.error,
            )
            dev.arrhub.ui.Field("Public address or IP", host, ::onHost, placeholder = "watch.example.com", type = KeyboardType.Uri)
            dev.arrhub.ui.PortAndHttps(
                port, { port = it.filter(Char::isDigit).take(5); portEdited = true }, https,
                { https = it; if (!portEdited) port = defaultPort(dev.arrhub.auth.ServiceForm.isDomain(host), it) }, bad = port.isNotEmpty() && portNum == null,
            )
            if (!https && host.isNotBlank()) dev.arrhub.ui.Prose("Without HTTPS your Jellyfin key or password is sent unencrypted over the internet.", Modifier.padding(bottom = 14.dp), 14.5.sp)
            dev.arrhub.ui.SlimHeading("Sign in with", top = 0.dp)
            dev.arrhub.ui.SegmentedSwitch(
                listOf("Name", "Code", "API key"), if (mode == JellyfinAuth.API_KEY) 2 else if (byCode) 1 else 0,
                { byCode = it == 1; mode = if (it == 2) JellyfinAuth.API_KEY else JellyfinAuth.USER; error = null }, Modifier.padding(bottom = 14.dp),
            )
            if (mode == JellyfinAuth.API_KEY) dev.arrhub.ui.Field(
                "API key", apiKey, { apiKey = it.trim() }, secret = true, placeholder = "Paste it here", help = "In Jellyfin, under Dashboard, API Keys. It can control every player on the server.",
            ) else if (byCode) dev.arrhub.ui.Prose("Plundarr shows a code, and you enter it in Jellyfin where you are already signed in. No password needed.", Modifier.padding(bottom = 14.dp), 15.5.sp)
            else {
                dev.arrhub.ui.Field("Username", username, { username = it })
                dev.arrhub.ui.Field(
                    "Password", password, { password = it }, Modifier.focusRequester(passwordFocus), secret = true, last = true,
                    help = if (reuseToken) "Leave it empty to keep the current sign-in." else "Used once to sign in. Plundarr never keeps your password.",
                )
                // Signed out by the server: server and username are already filled in, so go straight to the password.
                LaunchedEffect(signedOut, loaded) { if (signedOut && loaded) runCatching { passwordFocus.requestFocus() } }
            }
            dev.arrhub.ui.Field("URL base", urlBase, { urlBase = it.trim() }, placeholder = "Empty", type = KeyboardType.Uri, last = true, help = "Leave empty unless you set one in Jellyfin.")
            error?.let {
                val shown = remember { androidx.compose.foundation.relocation.BringIntoViewRequester() }
                // The button covers the end of the page, where the message is.
                LaunchedEffect(it) { androidx.compose.runtime.withFrameNanos { }; shown.bringIntoView() }
                dev.arrhub.ui.Prose(it, Modifier.bringIntoViewRequester(shown), 15.sp, MaterialTheme.colorScheme.error)
            }
        }
    }

    if (confirmRemove) dev.arrhub.ui.Ask(
        "Remove Jellyfin?", "Play buttons and the TV remote go away, and videos downloaded to this phone are deleted. Movies and shows stay as they are.",
        "Remove", danger = true, icon = dev.arrhub.ui.Glyph.Trash, no = "Keep it", onDismiss = { confirmRemove = false },
    ) {
        scope.launch {
            existing?.let { JellyfinClient(it).signOut() }
            Offline.removeAll(context)
            store.clear()
            onDone()
            dev.arrhub.auth.OwnKey.forget()
        }
    }
}

private sealed interface LinkState {
    data object Checking : LinkState
    data class Ok(val serverName: String?) : LinkState
    data class Failed(val reason: String, val signedOut: Boolean = false) : LinkState
}
