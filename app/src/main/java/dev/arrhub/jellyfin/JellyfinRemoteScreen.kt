package dev.arrhub.jellyfin

import dev.arrhub.ui.TextButton

import androidx.compose.material.icons.filled.Cast
import dev.arrhub.ui.ButtonLabel
import dev.arrhub.ui.ButtonPadding
import dev.arrhub.ui.TextButtonPadding
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import dev.arrhub.ui.Button
import dev.arrhub.ui.OutlinedButton
import dev.arrhub.ui.FilledTonalButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import coil3.compose.AsyncImage
import dev.arrhub.ui.EmptyBox
import dev.arrhub.ui.ErrorBox
import dev.arrhub.ui.readableWidth
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private const val POLL_MS = 2_000L

/** Lists Jellyfin players and controls the chosen one. Polls the server while open. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun JellyfinRemoteScreen(config: JellyfinConfig, onBack: () -> Unit, onEditSetup: () -> Unit) {
    val client = remember(config) { JellyfinClient(config) }
    val scope = rememberCoroutineScope()
    var sessions by remember { mutableStateOf<List<JfSession>?>(null) }
    var loadError by remember { mutableStateOf<String?>(null) }
    var selectedId by rememberSaveable { mutableStateOf<String?>(null) }
    var actionError by remember { mutableStateOf<String?>(null) }
    var refreshTick by remember { mutableIntStateOf(0) }

    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(client, refreshTick) {
        // Only poll while the screen is visible, so it doesn't drain the battery in the background.
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { while (true) {
            try {
                val list = client.sessions()
                sessions = list
                loadError = null
                // Jump straight to the player when exactly one controllable one is playing.
                if (selectedId == null) {
                    list.filter { it.controllable && it.nowPlaying != null }.singleOrNull()?.let { selectedId = it.id }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                loadError = e.message ?: "Couldn't reach Jellyfin."
            }
            delay(POLL_MS)
        } }
    }

    /** Sends a command, shows any error, and refreshes right away so the screen catches up. */
    fun send(block: suspend JellyfinClient.() -> Unit) {
        scope.launch {
            try {
                client.block()
                actionError = null
                delay(350)
                refreshTick++
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                actionError = e.message ?: "That didn't work."
            }
        }
    }

    val selected = sessions?.firstOrNull { it.id == selectedId }

    Scaffold(
        topBar = {
            dev.arrhub.ui.BackHeader(
                selected?.deviceName ?: "Jellyfin remote",
                onBack = { if (selectedId != null) selectedId = null else onBack() },
                actions = { dev.arrhub.ui.HeaderIconButton(Icons.Filled.Settings, "Jellyfin settings", onEditSetup) },
            )
        },
        snackbarHost = {
            actionError?.let { msg ->
                Snackbar(
                    Modifier.padding(12.dp),
                    action = { TextButton(onClick = { actionError = null }, contentPadding = TextButtonPadding) { ButtonLabel("OK") } },
                ) { Text(msg) }
            }
        },
    ) { padding ->
        Box(Modifier.padding(padding).fillMaxSize()) {
            val list = sessions
            when {
                list == null && loadError != null -> ErrorBox(loadError!!) { refreshTick++ }
                list == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                selectedId != null && selected == null -> {
                    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("That player isn't connected any more.")
                        Spacer(Modifier.height(12.dp))
                        Button(onClick = { selectedId = null }, contentPadding = ButtonPadding) { ButtonLabel("Other players") }
                    }
                }
                selected != null -> PlayerControls(selected, client, loadError, ::send)
                else -> SessionList(list, loadError) { selectedId = it.id }
            }
        }
    }
}

@Composable
private fun SessionList(sessions: List<JfSession>, staleError: String?, onPick: (JfSession) -> Unit) {
    if (sessions.isEmpty()) {
        EmptyBox("No Jellyfin players are active right now. Open Jellyfin on your TV or computer and it will show up here.", androidx.compose.material.icons.Icons.Filled.Cast)
        return
    }
    LazyColumn(Modifier.fillMaxSize().readableWidth(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (staleError != null) item { Text(staleError, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
        items(sessions, key = { it.id }) { s ->
            Card(
                Modifier.fillMaxWidth().then(if (s.controllable) Modifier.clickable { onPick(s) } else Modifier),
            ) {
                ListItem(
                    leadingContent = { Icon(deviceIcon(s), null) },
                    headlineContent = { Text(s.deviceName, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    supportingContent = {
                        Column {
                            Text(listOfNotNull(s.client.ifBlank { null }, s.userName).joinToString(" · "), style = MaterialTheme.typography.bodySmall)
                            s.nowPlaying?.let { np ->
                                Text(
                                    (if (s.isPaused) "Paused: " else "Playing: ") + listOfNotNull(np.title, np.subtitle).joinToString(" · "),
                                    maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            }
                            if (!s.controllable) Text(
                                "This app doesn't accept remote control",
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    },
                    trailingContent = {
                        if (s.nowPlaying != null) Icon(if (s.isPaused) Icons.Filled.Pause else Icons.Filled.PlayArrow, null)
                    },
                )
            }
        }
    }
}

private fun deviceIcon(s: JfSession): ImageVector {
    val text = (s.client + " " + s.deviceName).lowercase()
    return when {
        listOf("tv", "android tv", "roku", "fire", "webos", "tizen", "kodi").any { it in text } -> Icons.Filled.Tv
        listOf("android", "ios", "iphone", "phone").any { it in text } -> Icons.Filled.PhoneAndroid
        else -> Icons.Filled.Computer
    }
}

@Composable
private fun PlayerControls(
    s: JfSession,
    client: JellyfinClient,
    staleError: String?,
    send: (suspend JellyfinClient.() -> Unit) -> Unit,
) {
    // Ticks twice a second so the progress bar moves between polls.
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { now = System.currentTimeMillis(); delay(500) } }

    var dragging by remember { mutableStateOf<Float?>(null) }
    val np = s.nowPlaying
    val run = np?.runTimeTicks?.takeIf { it > 0 }
    val pos = s.positionAt(now)

    Column(
        Modifier.fillMaxSize().readableWidth(560.dp).verticalScroll(rememberScrollState()).padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (staleError != null) Text(staleError, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)

        if (np != null) {
            AsyncImage(
                model = client.imageUrl(np.id),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.height(220.dp).aspectRatio(if (np.type == "Audio") 1f else 2f / 3f).clip(RoundedCornerShape(12.dp)),
            )
            Text(np.title, style = MaterialTheme.typography.titleLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
            np.subtitle?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }

            if (run != null) {
                val shown = dragging ?: (pos.toFloat() / run).coerceIn(0f, 1f)
                PlainSlider(
                    value = shown,
                    onValueChange = { dragging = it },
                    onValueChangeFinished = {
                        val target = ((dragging ?: shown) * run).toLong()
                        dragging = null
                        send { playstate(s.id, "Seek", target) }
                    },
                    enabled = s.canSeek && s.supportsMediaControl,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(Modifier.fillMaxWidth()) {
                    Text(formatTicks((shown * run).toLong()), style = MaterialTheme.typography.labelMedium)
                    Spacer(Modifier.weight(1f))
                    Text("-" + formatTicks(run - (shown * run).toLong()), style = MaterialTheme.typography.labelMedium)
                }
            }

            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                IconButton(onClick = { send { playstate(s.id, "PreviousTrack") } }) { Icon(Icons.Filled.SkipPrevious, "Previous") }
                IconButton(onClick = { send { playstate(s.id, "Seek", s.positionAt(System.currentTimeMillis()) - 10_000 * TICKS_PER_MS) } }) {
                    Icon(Icons.Filled.Replay10, "Back 10 seconds")
                }
                FilledIconButton(
                    onClick = { send { playstate(s.id, if (s.isPaused) "Unpause" else "Pause") } },
                    modifier = Modifier.size(64.dp), shape = CircleShape,
                ) {
                    Icon(if (s.isPaused) Icons.Filled.PlayArrow else Icons.Filled.Pause, if (s.isPaused) "Play" else "Pause", Modifier.size(36.dp))
                }
                IconButton(onClick = { send { playstate(s.id, "Seek", s.positionAt(System.currentTimeMillis()) + 30_000 * TICKS_PER_MS) } }) {
                    Icon(Icons.Filled.Forward30, "Forward 30 seconds")
                }
                IconButton(onClick = { send { playstate(s.id, "NextTrack") } }) { Icon(Icons.Filled.SkipNext, "Next") }
            }
            OutlinedButton(onClick = { send { playstate(s.id, "Stop") } }, contentPadding = ButtonPadding) {
                Icon(Icons.Filled.Stop, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)); ButtonLabel("Stop")
            }

            TrackPickers(s, np, send)
        } else {
            Text("Nothing is playing on ${s.deviceName}.", style = MaterialTheme.typography.bodyLarge)
            Text(
                "Start something on the player, or use the arrows below to browse.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        VolumeRow(s, send)

        if (s.supports("MoveUp") || s.supports("Select")) {
            HorizontalDivider()
            DPad(s, send, startExpanded = np == null)
        }
    }
}

@Composable
private fun VolumeRow(s: JfSession, send: (suspend JellyfinClient.() -> Unit) -> Unit) {
    val canSet = s.supports("SetVolume") && s.volume != null
    val canStep = s.supports("VolumeUp") || canSet
    if (!canStep && !s.supports("ToggleMute")) return
    var local by remember(s.volume) { mutableStateOf(s.volume?.toFloat()) }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = { send { command(s.id, "ToggleMute") } }) {
            Icon(if (s.isMuted) Icons.AutoMirrored.Filled.VolumeOff else Icons.AutoMirrored.Filled.VolumeUp, if (s.isMuted) "Unmute" else "Mute")
        }
        if (canSet && local != null) {
            PlainSlider(
                value = local!!, onValueChange = { local = it }, valueRange = 0f..100f,
                onValueChangeFinished = { local?.let { v -> send { setVolume(s.id, v.toInt()) } } },
                modifier = Modifier.weight(1f),
            )
            Text("${local!!.toInt()}", Modifier.width(32.dp), style = MaterialTheme.typography.labelMedium)
        } else {
            Spacer(Modifier.weight(1f))
            IconButton(onClick = { send { command(s.id, "VolumeDown") } }) { Icon(Icons.Filled.Remove, "Volume down") }
            IconButton(onClick = { send { command(s.id, "VolumeUp") } }) { Icon(Icons.Filled.Add, "Volume up") }
        }
    }
}

@Composable
private fun TrackPickers(s: JfSession, np: JfNowPlaying, send: (suspend JellyfinClient.() -> Unit) -> Unit) {
    val showAudio = np.audio.size > 1 && s.supports("SetAudioStreamIndex")
    val showSubs = np.subtitles.isNotEmpty() && s.supports("SetSubtitleStreamIndex")
    if (!showAudio && !showSubs) return
    // Track names can be long ("English - Dolby Digital+ 5.1"): let the second chip move to its own line.
    @OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
    androidx.compose.foundation.layout.FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (showAudio) StreamMenu(
            icon = Icons.Filled.Audiotrack, label = np.audio.firstOrNull { it.index == s.audioIndex }?.title ?: "Audio",
            options = np.audio, selected = s.audioIndex, includeOff = false,
        ) { idx -> send { setAudio(s.id, idx) } }
        if (showSubs) StreamMenu(
            icon = Icons.Filled.Subtitles, label = np.subtitles.firstOrNull { it.index == s.subtitleIndex }?.title ?: "Subtitles off",
            options = np.subtitles, selected = s.subtitleIndex, includeOff = true,
        ) { idx -> send { setSubtitles(s.id, idx) } }
    }
}

@Composable
private fun StreamMenu(
    icon: ImageVector, label: String, options: List<JfStream>, selected: Int?, includeOff: Boolean, onPick: (Int) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    Box {
        AssistChip(
            onClick = { open = true },
            label = { ButtonLabel(label) },
            leadingIcon = { Icon(icon, null, Modifier.size(18.dp)) },
        )
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            if (includeOff) DropdownMenuItem(
                text = { Text("Off") }, onClick = { open = false; onPick(-1) },
                trailingIcon = { if (selected == null || selected < 0) Icon(Icons.Filled.Check, null) },
            )
            options.forEach { o ->
                DropdownMenuItem(
                    text = { Text(o.title) }, onClick = { open = false; onPick(o.index) },
                    trailingIcon = { if (selected == o.index) Icon(Icons.Filled.Check, null) },
                )
            }
        }
    }
}

@Composable
private fun DPad(s: JfSession, send: (suspend JellyfinClient.() -> Unit) -> Unit, startExpanded: Boolean) {
    var open by rememberSaveable(s.id) { mutableStateOf(startExpanded) }
    TextButton(onClick = { open = !open }, contentPadding = TextButtonPadding) {
        Icon(Icons.Filled.Gamepad, null, Modifier.size(20.dp)); Spacer(Modifier.width(8.dp))
        ButtonLabel(if (open) "Hide navigation" else "Navigation")
    }
    if (!open) return
    fun c(name: String) = send { command(s.id, name) }
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        IconButton(onClick = { c("MoveUp") }) { Icon(Icons.Filled.KeyboardArrowUp, "Up", Modifier.size(36.dp)) }
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { c("MoveLeft") }) { Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, "Left", Modifier.size(36.dp)) }
            FilledTonalButton(onClick = { c("Select") }, shape = CircleShape, modifier = Modifier.size(72.dp), contentPadding = PaddingValues(0.dp)) { ButtonLabel("OK") }
            IconButton(onClick = { c("MoveRight") }) { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, "Right", Modifier.size(36.dp)) }
        }
        IconButton(onClick = { c("MoveDown") }) { Icon(Icons.Filled.KeyboardArrowDown, "Down", Modifier.size(36.dp)) }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { c("Back") }, contentPadding = ButtonPadding) { ButtonLabel("Back") }
            OutlinedButton(onClick = { c("GoHome") }) { Icon(Icons.Filled.Home, "Home") }
            if (s.supports("ToggleOsdMenu")) OutlinedButton(onClick = { c("ToggleOsdMenu") }) { Icon(Icons.Filled.Menu, "Menu") }
        }
    }
}

private fun formatTicks(ticks: Long): String {
    val total = (ticks.coerceAtLeast(0) / TICKS_PER_MS / 1000)
    val h = total / 3600; val m = (total % 3600) / 60; val sec = total % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, sec) else "%d:%02d".format(m, sec)
}
