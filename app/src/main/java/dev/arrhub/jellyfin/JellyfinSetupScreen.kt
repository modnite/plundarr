package dev.arrhub.jellyfin

import dev.arrhub.ui.softTap
import dev.arrhub.ui.TextButton

import dev.arrhub.tv.tvTextInput
import dev.arrhub.ui.ButtonLabel
import dev.arrhub.ui.readableWidth
import dev.arrhub.ui.ButtonPadding
import dev.arrhub.ui.TextButtonPadding
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.unit.sp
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
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun JellyfinSetupScreen(store: JellyfinStore, onDone: () -> Unit, onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    val context = androidx.compose.ui.platform.LocalContext.current
    val existing by store.config.collectAsState(initial = null)
    var loaded by rememberSaveable { mutableStateOf(false) }

    var host by rememberSaveable { mutableStateOf("") }
    var port by rememberSaveable { mutableStateOf("8096") }
    var portEdited by rememberSaveable { mutableStateOf(false) }
    var https by rememberSaveable { mutableStateOf(false) }
    var urlBase by rememberSaveable { mutableStateOf("") }
    var mode by rememberSaveable { mutableStateOf(JellyfinAuth.API_KEY) }
    var apiKey by rememberSaveable { mutableStateOf("") }
    var username by rememberSaveable { mutableStateOf("") }
    var password by remember { mutableStateOf("") } // never saved, not even across rotation
    var showSecret by rememberSaveable { mutableStateOf(false) }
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
    val canSave = !busy && host.isNotBlank() && portNum != null && secretOk &&
        (mode == JellyfinAuth.API_KEY || password.isNotEmpty() || reuseToken)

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
                    attempt(base)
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
                    val retried = runCatching { attempt(base.copy(useHttps = true, port = 443)) }.getOrNull()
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
                password = ""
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
                val base = JellyfinConfig(
                    host = host.trim(), port = portNum ?: return@launch, useHttps = https, urlBase = urlBase.trim(),
                    deviceId = existing?.deviceId ?: JellyfinConfig.newDeviceId(),
                )
                val (code, secret) = JellyfinClient.quickConnectStart(base)
                qcCode = code
                val config = JellyfinClient.quickConnectFinish(base, secret)
                    ?: throw JellyfinException("The code expired. Try Quick Connect again.")
                existing?.takeIf { it.isReady && it.token != config.token }?.let { runCatching { JellyfinClient(it).signOut() } }
                store.save(config.withPlaybackPrefsFrom(existing))
                qcCode = null
                onDone()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                qcCode = null
                error = e.message ?: "Quick Connect failed."
            }
        }
    }

    // Signed in: the mockup's page (status line, the settings as rows, Remove at the bottom), with the
    // sign-in form one tap away. Not signed in yet: the form.
    var editingLink by rememberSaveable { mutableStateOf(false) }
    val signedIn = existing?.isReady == true && !signedOut
    Column(Modifier.fillMaxSize().imePadding()) {
        dev.arrhub.ui.BackHeader("Jellyfin", onBack)
        Column(
            Modifier.weight(1f).fillMaxWidth().readableWidth().verticalScroll(rememberScrollState()).padding(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            existing?.takeIf { it.isReady }?.let { saved -> LiveStatus(saved) }
            if (signedIn && !editingLink) {
                PlaybackSettings(existing!!, onChange = { scope.launch { store.save(it) } })
                Column(Modifier.padding(top = 18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedButton(onClick = { editingLink = true }, modifier = Modifier.fillMaxWidth().height(48.dp), contentPadding = ButtonPadding) { ButtonLabel("Change server or sign-in") }
                    OutlinedButton(onClick = { confirmRemove = true }, enabled = !busy, modifier = Modifier.fillMaxWidth().height(48.dp), contentPadding = ButtonPadding) { ButtonLabel("Remove Jellyfin") }
                }
                return@Column
            }
            if (existing == null) Text(
                "Optional. Connect Jellyfin to watch your Radarr and Sonarr library right in Plundarr, and to " +
                    "control any Jellyfin player (pause, skip, seek, volume). Everything else works the same without it.",
                style = MaterialTheme.typography.bodyMedium.copy(fontSize = 15.sp, lineHeight = 22.sp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            run { val tvSrc = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }; dev.arrhub.ui.AppField(
                value = host, onValueChange = ::onHost,
                label = { Text("Public address or IP") },
                placeholder = { Text("jf.example.com or 203.0.113.5") },
                supportingText = { Text("No http:// needed. You can also paste a full URL.") },
                singleLine = true,
                keyboardOptions = dev.arrhub.tv.tvKeyboard(KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next, autoCorrectEnabled = false)),
                modifier = Modifier.fillMaxWidth().tvTextInput(tvSrc), interactionSource = tvSrc
            ) }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                run { val tvSrc = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }; dev.arrhub.ui.AppField(
                    value = port, onValueChange = { port = it.filter(Char::isDigit).take(5); portEdited = true },
                    label = { Text("Port") }, isError = port.isNotEmpty() && portNum == null, singleLine = true,
                    keyboardOptions = dev.arrhub.tv.tvKeyboard(KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Next)),
                    modifier = Modifier.width(140.dp).tvTextInput(tvSrc), interactionSource = tvSrc
                ) }
            }
            // Same switch row as the Radarr and Sonarr forms.
            dev.arrhub.ui.SwitchLine("HTTPS", https, {
                https = it
                if (!portEdited) port = defaultPort(dev.arrhub.auth.ServiceForm.isDomain(host), it)
            })
            if (!https && host.isNotBlank()) {
                Text(
                    "Without HTTPS your Jellyfin key or password is sent unencrypted over the internet.",
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp), color = dev.arrhub.ui.StatusColors.warn,
                )
            }
            run { val tvSrc = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }; dev.arrhub.ui.AppField(
                value = urlBase, onValueChange = { urlBase = it.trim() },
                label = { Text("URL base (optional)") }, placeholder = { Text("/jellyfin") },
                supportingText = { Text("Only if Jellyfin runs under a path behind a reverse proxy") },
                singleLine = true,
                keyboardOptions = dev.arrhub.tv.tvKeyboard(KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false)),
                modifier = Modifier.fillMaxWidth().tvTextInput(tvSrc), interactionSource = tvSrc
            ) }

            dev.arrhub.ui.SectionLabel("Sign in with")
            val modes = listOf(JellyfinAuth.API_KEY to "API key", JellyfinAuth.USER to "Username")
            dev.arrhub.ui.SegmentedSwitch(modes.map { it.second }, modes.indexOfFirst { it.first == mode }, { mode = modes[it].first; error = null }, fontSize = 14.sp)

            val secretVisual = if (showSecret) VisualTransformation.None else PasswordVisualTransformation()
            val eye: @Composable () -> Unit = {
                IconButton(onClick = { showSecret = !showSecret }) {
                    Icon(if (showSecret) dev.arrhub.ui.Glyph.EyeOff else dev.arrhub.ui.Glyph.Eye, if (showSecret) "Hide" else "Show")
                }
            }
            if (mode == JellyfinAuth.API_KEY) {
                run { val tvSrc = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }; dev.arrhub.ui.AppField(
                    value = apiKey, onValueChange = { apiKey = it.trim() }, label = { Text("API key") },
                    supportingText = { Text("Jellyfin > Dashboard > API Keys > +. Can control every player on the server.") },
                    singleLine = true, visualTransformation = secretVisual, trailingIcon = eye,
                    keyboardOptions = dev.arrhub.tv.tvKeyboard(KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done, autoCorrectEnabled = false)),
                    modifier = Modifier.fillMaxWidth().tvTextInput(tvSrc), interactionSource = tvSrc
                ) }
            } else {
                run { val tvSrc = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }; dev.arrhub.ui.AppField(
                    value = username, onValueChange = { username = it }, label = { Text("Username") },
                    singleLine = true,
                    keyboardOptions = dev.arrhub.tv.tvKeyboard(KeyboardOptions(imeAction = ImeAction.Next, autoCorrectEnabled = false)),
                    modifier = Modifier.fillMaxWidth().tvTextInput(tvSrc), interactionSource = tvSrc
                ) }
                run { val tvSrc = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }; dev.arrhub.ui.AppField(
                    value = password, onValueChange = { password = it }, label = { Text("Password") },
                    supportingText = {
                        Text(
                            if (reuseToken) "Leave empty to keep the current sign-in."
                            else "Used once to sign in. Plundarr keeps Jellyfin's sign-in token, never your password."
                        )
                    },
                    singleLine = true, visualTransformation = secretVisual, trailingIcon = eye,
                    keyboardOptions = dev.arrhub.tv.tvKeyboard(KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done, autoCorrectEnabled = false)),
                    modifier = Modifier.fillMaxWidth().focusRequester(passwordFocus).tvTextInput(tvSrc), interactionSource = tvSrc
                ) }
                // Signed out by the server: server and username are already filled in, so go straight to the password.
                LaunchedEffect(signedOut, loaded) {
                    if (signedOut && loaded) runCatching { passwordFocus.requestFocus() }
                }
            }

            error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) }

            Button(onClick = ::save, enabled = canSave, modifier = Modifier.fillMaxWidth().height(52.dp), contentPadding = ButtonPadding) {
                if (busy) {
                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(8.dp))
                    ButtonLabel("Connecting…")
                } else ButtonLabel(if (signedOut && mode == JellyfinAuth.USER) "Sign in" else "Test and save")
            }
            // Password first; Quick Connect is the fallback.
            if (mode == JellyfinAuth.USER) {
                val code = qcCode
                if (code != null) {
                    Text("Quick Connect code", style = MaterialTheme.typography.titleSmall)
                    Text(code, style = MaterialTheme.typography.displaySmall)
                    Text(
                        "In Jellyfin on a phone or computer where you're signed in, open your profile > Quick Connect and enter this code. " +
                            "Plundarr signs in by itself once it's approved.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    TextButton(onClick = { qcJob?.cancel(); qcCode = null }, contentPadding = TextButtonPadding) { ButtonLabel("Cancel") }
                } else {
                    OutlinedButton(
                        onClick = ::quickConnect, enabled = !busy && host.isNotBlank() && portNum != null,
                        modifier = Modifier.fillMaxWidth().height(48.dp), contentPadding = ButtonPadding,
                    ) { ButtonLabel("Use Quick Connect") }
                }
            }

            if (existing != null) OutlinedButton(
                onClick = { confirmRemove = true }, enabled = !busy, modifier = Modifier.fillMaxWidth().height(48.dp), contentPadding = ButtonPadding,
            ) { ButtonLabel("Remove Jellyfin") }
        }
    }

    if (confirmRemove) {
        AlertDialog(
            onDismissRequest = { confirmRemove = false },
            title = { Text("Remove Jellyfin?") },
            text = { Text("Play buttons and the remote go away, and Jellyfin's address, sign-in and downloads are deleted from this device. Radarr and Sonarr stay signed in.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmRemove = false
                    scope.launch {
                        existing?.let { JellyfinClient(it).signOut() }
                        Offline.removeAll(context)
                        store.clear()
                        onDone()
                    }
                }, contentPadding = TextButtonPadding) { ButtonLabel("Remove", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { confirmRemove = false }, contentPadding = TextButtonPadding) { ButtonLabel("Cancel") } },
        )
    }
}

private val QUALITIES = listOf<Pair<Int?, String>>(
    null to "Original (direct play when possible)",
    40_000_000 to "40 Mbps", 20_000_000 to "20 Mbps", 10_000_000 to "10 Mbps",
    6_000_000 to "6 Mbps", 3_000_000 to "3 Mbps", 1_500_000 to "1.5 Mbps (mobile data)",
)

/** Settings for watching in Plundarr, as the mockup's rows. Changes save straight away. */
@Composable
private fun PlaybackSettings(config: JellyfinConfig, onChange: (JellyfinConfig) -> Unit) {
    val phone = !dev.arrhub.tv.LocalIsTv.current
    val skips = (5..30 step 5).map { it to "$it s" }
    Column {
        if (config.auth == JellyfinAuth.API_KEY) {
            val users by produceState<List<JfUser>?>(null, config.token) {
                value = runCatching { JellyfinClient(config).users() }.getOrDefault(emptyList())
            }
            Picker(
                label = "Watch as",
                value = config.userName ?: "Choose a user",
                options = users.orEmpty().map { it to it.name },
                isError = config.userId == null,
                help = if (config.userId == null) "Pick whose resume points and watched status to use." else null,
            ) { u -> onChange(config.copy(userId = u.id, userName = u.name)) }
        }
        ToggleRow("Play in Plundarr", null, config.playbackEnabled) { onChange(config.copy(playbackEnabled = it)) }
        if (!config.playbackEnabled) return@Column
        Picker(
            label = "Streaming quality",
            value = (QUALITIES.firstOrNull { it.first == config.maxBitrate }?.second ?: "Original").substringBefore(" ("),
            options = QUALITIES,
        ) { bitrate -> onChange(config.copy(maxBitrate = bitrate)) }
        if (phone) ToggleRow("Background play", null, config.backgroundPlay) { onChange(config.copy(backgroundPlay = it)) }
        ToggleRow("Auto skip", "Intros, credits and on to the next episode", config.autoSkip) { onChange(config.copy(autoSkip = it)) }
        // Subtitles: pick them by language, and fetch missing ones through the server's downloader plugin.
        ToggleRow("Subtitles on automatically", null, config.autoSubtitles) { onChange(config.copy(autoSubtitles = it)) }
        if (config.autoSubtitles) {
            Picker(
                label = "Subtitle language",
                value = SubtitleLanguages.byCode(config.subtitleLanguage).name,
                options = SubtitleLanguages.all.map { it.code to it.name },
            ) { onChange(config.copy(subtitleLanguage = it)) }
            val providers by produceState<List<String>?>(null, config.token, config.downloadSubtitles) {
                value = if (config.downloadSubtitles) runCatching { JellyfinClient(config).subtitleProviders() }.getOrNull() else null
            }
            // Only say something when the server names its downloader; an empty or hidden list proves nothing.
            ToggleRow(
                "Download missing subtitles",
                providers?.takeIf { it.isNotEmpty() }?.let { "Through ${it.joinToString(", ")}" },
                config.downloadSubtitles,
            ) { onChange(config.copy(downloadSubtitles = it)) }
        }
        Picker(
            label = "Audio language",
            value = config.audioLanguage.takeIf { it.isNotBlank() }?.let { SubtitleLanguages.byCode(it).name } ?: "The file's default",
            options = listOf("" to "The file's default") + SubtitleLanguages.all.map { it.code to it.name },
        ) { onChange(config.copy(audioLanguage = it)) }
        // Offline downloads come with a username sign-in only.
        if (phone && config.auth == JellyfinAuth.USER) {
            val ctx = androidx.compose.ui.platform.LocalContext.current
            ToggleRow("Download on Wi-Fi only", null, config.downloadWifiOnly) {
                val next = config.copy(downloadWifiOnly = it)
                onChange(next)
                Offline.applyRequirements(ctx, next)
            }
        }
        Picker(label = "Skip back", value = "${config.skipBackSec} s", options = skips) { onChange(config.copy(skipBackSec = it)) }
        Picker(label = "Skip forward", value = "${config.skipForwardSec} s", options = skips) { onChange(config.copy(skipForwardSec = it)) }
        // Phone-only player options (the TV player has no touch screen, brightness or background).
        if (phone) {
            ToggleRow("Swipe to seek", null, config.swipeSeek) { onChange(config.copy(swipeSeek = it)) }
            ToggleRow("Swipe for brightness and volume", null, config.swipeBrightnessVolume) { onChange(config.copy(swipeBrightnessVolume = it)) }
            ToggleRow("Full brightness while watching", null, config.fullBrightness, divider = false) { onChange(config.copy(fullBrightness = it)) }
        }
    }
}

@Composable
private fun ToggleRow(title: String, detail: String?, checked: Boolean, divider: Boolean = true, onChange: (Boolean) -> Unit) {
    Column {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 56.dp)
                .softTap(Modifier.toggleable(value = checked, role = androidx.compose.ui.semantics.Role.Switch, onValueChange = onChange))
                .padding(vertical = if (detail != null) 8.dp else 0.dp),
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

/** A row with its current choice in grey on the right; tapping opens the choices. */
@Composable
private fun <T> Picker(label: String, value: String, options: List<Pair<T, String>>, isError: Boolean = false, help: String? = null, onPick: (T) -> Unit) {
    Column {
        dev.arrhub.ui.ChoiceRow(label, value, options, { it.second }, { onPick(it.first) }, divider = help == null)
        if (help != null) {
            Text(help, style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp), color = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(bottom = 10.dp))
            HorizontalDivider(thickness = 1.dp, color = MaterialTheme.colorScheme.outlineVariant)
        }
    }
}

private sealed interface LinkState {
    data object Checking : LinkState
    data class Ok(val serverName: String?) : LinkState
    data class Failed(val reason: String, val signedOut: Boolean = false) : LinkState
}

/** Checks the saved connection each time the screen opens, instead of trusting that it worked once. */
@Composable
private fun LiveStatus(saved: JellyfinConfig) {
    val state by produceState<LinkState>(LinkState.Checking, saved) {
        value = LinkState.Checking
        value = try {
            LinkState.Ok(JellyfinClient.checkToken(saved).serverName)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w(LOG_TAG, "saved connection check failed: ${e.javaClass.simpleName}: ${e.message}")
            LinkState.Failed(e.message ?: "Couldn't reach Jellyfin.", signedOut = (e as? JellyfinException)?.code == 401)
        }
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        when (val s = state) {
            // The mockup's status line: a small dot, then the words.
            LinkState.Checking -> CircularProgressIndicator(Modifier.size(12.dp), strokeWidth = 2.dp)
            is LinkState.Ok -> Box(Modifier.size(8.dp).background(dev.arrhub.ui.LocalAccent.current, androidx.compose.foundation.shape.CircleShape))
            is LinkState.Failed -> Box(Modifier.size(8.dp).background(MaterialTheme.colorScheme.error, androidx.compose.foundation.shape.CircleShape))
        }
        Spacer(Modifier.width(10.dp))
        Text(
            when (val s = state) {
                LinkState.Checking -> "Checking ${saved.serverName ?: saved.baseUrl}..."
                is LinkState.Ok -> if (saved.userName != null) "Signed in" else "Connected with an API key"
                is LinkState.Failed -> when {
                    !s.signedOut -> "Saved, but Jellyfin isn't reachable right now. ${s.reason}"
                    saved.auth == JellyfinAuth.USER -> "Jellyfin signed this device out. Enter your password to sign in again."
                    else -> "Jellyfin no longer accepts this API key. Enter a new one."
                }
            },
            style = MaterialTheme.typography.bodyMedium.copy(fontSize = 15.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Medium),
            color = if (state is LinkState.Failed) MaterialTheme.colorScheme.error else Color.Unspecified,
        )
    }
}
