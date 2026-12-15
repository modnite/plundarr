package dev.arrhub.jellyfin

import dev.arrhub.ui.TextButton

import dev.arrhub.tv.tvTextInput
import dev.arrhub.ui.ButtonLabel
import dev.arrhub.ui.readableWidth
import dev.arrhub.ui.ButtonPadding
import dev.arrhub.ui.TextButtonPadding
import androidx.compose.foundation.layout.*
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

    Scaffold(topBar = { dev.arrhub.ui.BackHeader("Jellyfin", onBack) }) { padding ->
        Column(
            Modifier.padding(padding).fillMaxSize().readableWidth().verticalScroll(rememberScrollState()).imePadding().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                "Optional. Connect Jellyfin to watch your Radarr and Sonarr library right in Plundarr, and to " +
                    "control any Jellyfin player (pause, skip, seek, volume). Everything else works the same without it.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            existing?.takeIf { it.isReady }?.let { saved -> LiveStatus(saved) }

            run { val tvSrc = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }; OutlinedTextField(
                value = host, onValueChange = ::onHost,
                label = { Text("Public address or IP") },
                placeholder = { Text("jf.example.com or 203.0.113.5") },
                supportingText = { Text("No http:// needed. You can also paste a full URL.") },
                singleLine = true,
                keyboardOptions = dev.arrhub.tv.tvKeyboard(KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next, autoCorrectEnabled = false)),
                modifier = Modifier.fillMaxWidth().tvTextInput(tvSrc), interactionSource = tvSrc
            ) }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                run { val tvSrc = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }; OutlinedTextField(
                    value = port, onValueChange = { port = it.filter(Char::isDigit).take(5); portEdited = true },
                    label = { Text("Port") }, isError = port.isNotEmpty() && portNum == null, singleLine = true,
                    keyboardOptions = dev.arrhub.tv.tvKeyboard(KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Next)),
                    modifier = Modifier.weight(1f).tvTextInput(tvSrc), interactionSource = tvSrc
                ) }
                Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                    Text("HTTPS", Modifier.weight(1f))
                    dev.arrhub.ui.AppSwitch(checked = https, onCheckedChange = {
                        https = it
                        if (!portEdited) port = defaultPort(dev.arrhub.auth.ServiceForm.isDomain(host), it)
                    })
                }
            }
            if (!https && host.isNotBlank()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.Warning, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.tertiary)
                    Spacer(Modifier.width(6.dp))
                    Text(
                        "Without HTTPS your Jellyfin key or password is sent unencrypted over the internet.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary,
                    )
                }
            }
            run { val tvSrc = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }; OutlinedTextField(
                value = urlBase, onValueChange = { urlBase = it.trim() },
                label = { Text("URL base (optional)") }, placeholder = { Text("/jellyfin") },
                supportingText = { Text("Only if Jellyfin runs under a path behind a reverse proxy") },
                singleLine = true,
                keyboardOptions = dev.arrhub.tv.tvKeyboard(KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false)),
                modifier = Modifier.fillMaxWidth().tvTextInput(tvSrc), interactionSource = tvSrc
            ) }

            Text("Sign in with", style = MaterialTheme.typography.titleSmall)
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                listOf(JellyfinAuth.API_KEY to "API key", JellyfinAuth.USER to "Username").forEachIndexed { i, (m, label) ->
                    SegmentedButton(
                        selected = mode == m, onClick = { mode = m; error = null },
                        shape = SegmentedButtonDefaults.itemShape(i, 2),
                    ) { ButtonLabel(label) }
                }
            }

            val secretVisual = if (showSecret) VisualTransformation.None else PasswordVisualTransformation()
            val eye: @Composable () -> Unit = {
                IconButton(onClick = { showSecret = !showSecret }) {
                    Icon(if (showSecret) Icons.Filled.VisibilityOff else Icons.Filled.Visibility, if (showSecret) "Hide" else "Show")
                }
            }
            if (mode == JellyfinAuth.API_KEY) {
                run { val tvSrc = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }; OutlinedTextField(
                    value = apiKey, onValueChange = { apiKey = it.trim() }, label = { Text("API key") },
                    supportingText = { Text("Jellyfin > Dashboard > API Keys > +. Can control every player on the server.") },
                    singleLine = true, visualTransformation = secretVisual, trailingIcon = eye,
                    keyboardOptions = dev.arrhub.tv.tvKeyboard(KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done, autoCorrectEnabled = false)),
                    modifier = Modifier.fillMaxWidth().tvTextInput(tvSrc), interactionSource = tvSrc
                ) }
            } else {
                run { val tvSrc = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }; OutlinedTextField(
                    value = username, onValueChange = { username = it }, label = { Text("Username") },
                    singleLine = true,
                    keyboardOptions = dev.arrhub.tv.tvKeyboard(KeyboardOptions(imeAction = ImeAction.Next, autoCorrectEnabled = false)),
                    modifier = Modifier.fillMaxWidth().tvTextInput(tvSrc), interactionSource = tvSrc
                ) }
                run { val tvSrc = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }; OutlinedTextField(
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

            Button(onClick = ::save, enabled = canSave, modifier = Modifier.fillMaxWidth(), contentPadding = ButtonPadding) {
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
                        modifier = Modifier.fillMaxWidth(), contentPadding = ButtonPadding,
                    ) { ButtonLabel("Use Quick Connect") }
                }
            }

            existing?.takeIf { it.isReady }?.let { saved ->
                HorizontalDivider()
                PlaybackSettings(saved, onChange = { scope.launch { store.save(it) } })
            }

            if (existing != null) {
                TextButton(
                    onClick = { confirmRemove = true }, enabled = !busy, modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                    contentPadding = TextButtonPadding,
                ) { ButtonLabel("Remove Jellyfin") }
            }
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

/** Settings for watching in Plundarr. Changes save straight away. */
@Composable
private fun PlaybackSettings(config: JellyfinConfig, onChange: (JellyfinConfig) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Play in Plundarr", style = MaterialTheme.typography.titleSmall)
                Text(
                    "Adds Play, Resume and watched progress to your Radarr and Sonarr library, using what's in Jellyfin.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            dev.arrhub.ui.AppSwitch(checked = config.playbackEnabled, onCheckedChange = { onChange(config.copy(playbackEnabled = it)) })
        }
        if (!config.playbackEnabled) return@Column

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
        Picker(
            label = "Streaming quality",
            value = QUALITIES.firstOrNull { it.first == config.maxBitrate }?.second ?: "Original",
            options = QUALITIES,
            help = "Lower it if videos buffer away from home. Jellyfin then converts on the fly.",
        ) { bitrate -> onChange(config.copy(maxBitrate = bitrate)) }
        val skips = (5..30 step 5).map { it to "$it s" }
        Picker(label = "Skip back", value = "${config.skipBackSec} s", options = skips) { onChange(config.copy(skipBackSec = it)) }
        Picker(
            label = "Skip forward", value = "${config.skipForwardSec} s", options = skips,
            help = "Used by the skip buttons, double-tap and the remote's left and right keys.",
        ) { onChange(config.copy(skipForwardSec = it)) }

        Picker(
            label = "Audio language",
            value = config.audioLanguage.takeIf { it.isNotBlank() }?.let { SubtitleLanguages.byCode(it).name } ?: "The file's default",
            options = listOf("" to "The file's default") + SubtitleLanguages.all.map { it.code to it.name },
            help = "Starts videos with this audio track when they have one (commentary tracks are skipped).",
        ) { onChange(config.copy(audioLanguage = it)) }
        // Subtitles: pick them by language, and fetch missing ones through the server's downloader plugin.
        ToggleRow(
            "Subtitles on automatically",
            "Turns on subtitles in your language when a video has them. When off, lines spoken in another language are still subtitled.",
            config.autoSubtitles,
        ) { onChange(config.copy(autoSubtitles = it)) }
        if (config.autoSubtitles) {
            Picker(
                label = "Subtitle language",
                value = SubtitleLanguages.byCode(config.subtitleLanguage).name,
                options = SubtitleLanguages.all.map { it.code to it.name },
            ) { onChange(config.copy(subtitleLanguage = it)) }
            ToggleRow(
                "Download missing subtitles",
                "When a video has none in your language, Jellyfin looks them up online and saves them with the video.",
                config.downloadSubtitles,
            ) { onChange(config.copy(downloadSubtitles = it)) }
            if (config.downloadSubtitles) {
                val providers by produceState<List<String>?>(null, config.token) {
                    value = runCatching { JellyfinClient(config).subtitleProviders() }.getOrNull()
                }
                // Only say something when the server names its downloader; an empty or hidden list proves nothing
                // (non-admin users may not see it), so it never shows a warning here.
                providers?.takeIf { it.isNotEmpty() }?.let { list ->
                    Text(
                        "Downloads through ${list.joinToString(", ")}.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        // Phone-only player options (the TV player has no touch screen, brightness or background).
        if (!dev.arrhub.tv.LocalIsTv.current) {
            ToggleRow(
                "Full brightness while watching",
                "Turns the screen up to full brightness in the player. Also switchable with the sun button in the player.",
                config.fullBrightness,
            ) { onChange(config.copy(fullBrightness = it)) }
            ToggleRow(
                "Swipe for brightness and volume",
                "In the player, swipe up or down on the left side for brightness, on the right side for volume.",
                config.swipeBrightnessVolume,
            ) { onChange(config.copy(swipeBrightnessVolume = it)) }
            ToggleRow(
                "Swipe to seek",
                "In the player, swipe left or right to move back or forward through the video.",
                config.swipeSeek,
            ) { onChange(config.copy(swipeSeek = it)) }
            ToggleRow(
                "Background play",
                "Keeps the sound playing when the screen turns off or you switch apps, with controls in the notification.",
                config.backgroundPlay,
            ) { onChange(config.copy(backgroundPlay = it)) }
            // Offline downloads come with a username sign-in only.
            if (config.auth == JellyfinAuth.USER) {
                val ctx = androidx.compose.ui.platform.LocalContext.current
                ToggleRow(
                    "Download on Wi-Fi only",
                    "Downloads for offline viewing wait for Wi-Fi, so they don't use mobile data.",
                    config.downloadWifiOnly,
                ) {
                    val next = config.copy(downloadWifiOnly = it)
                    onChange(next)
                    Offline.applyRequirements(ctx, next)
                }
            }
        }
    }
}

@Composable
private fun ToggleRow(title: String, detail: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        dev.arrhub.ui.AppSwitch(checked = checked, onCheckedChange = onChange)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun <T> Picker(label: String, value: String, options: List<Pair<T, String>>, isError: Boolean = false, help: String? = null, onPick: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    ExposedDropdownMenuBox(expanded = open, onExpandedChange = { open = it }) {
        OutlinedTextField(
            value = value, onValueChange = {}, readOnly = true, label = { Text(label) }, isError = isError,
            supportingText = help?.let { { Text(it) } },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(open) },
            modifier = Modifier.fillMaxWidth().menuAnchor(MenuAnchorType.PrimaryNotEditable), keyboardOptions = dev.arrhub.tv.tvKeyboard()
        )
        ExposedDropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            if (options.isEmpty()) DropdownMenuItem(text = { Text("Loading…") }, onClick = {}, enabled = false)
            options.forEach { (v, text) ->
                DropdownMenuItem(text = { Text(text) }, onClick = { open = false; onPick(v) })
            }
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
    val who = saved.userName?.let { " as $it" } ?: " with an API key"
    Row(verticalAlignment = Alignment.CenterVertically) {
        when (val s = state) {
            LinkState.Checking -> CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
            is LinkState.Ok -> Icon(Icons.Filled.CheckCircle, null, tint = Color(0xFF2E7D32), modifier = Modifier.size(18.dp))
            is LinkState.Failed -> Icon(Icons.Filled.Warning, null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(18.dp))
        }
        Spacer(Modifier.width(6.dp))
        Text(
            when (val s = state) {
                LinkState.Checking -> "Checking ${saved.serverName ?: saved.baseUrl}..."
                is LinkState.Ok -> "Connected to ${s.serverName ?: saved.baseUrl}$who"
                is LinkState.Failed -> when {
                    !s.signedOut -> "Saved, but Jellyfin isn't reachable right now. ${s.reason}"
                    saved.auth == JellyfinAuth.USER -> "Jellyfin signed this device out. Enter your password to sign in again."
                    else -> "Jellyfin no longer accepts this API key. Enter a new one."
                }
            },
            style = MaterialTheme.typography.bodySmall,
            color = if (state is LinkState.Failed) MaterialTheme.colorScheme.error else Color.Unspecified,
        )
    }
}
