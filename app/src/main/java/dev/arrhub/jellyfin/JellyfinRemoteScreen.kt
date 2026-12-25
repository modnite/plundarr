package dev.arrhub.jellyfin

import dev.arrhub.ui.fitWidth
import dev.arrhub.ui.DropdownMenuItem
import dev.arrhub.ui.softTap
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.font.FontWeight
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
                "Jellyfin remote",
                onBack = { if (selectedId != null) selectedId = null else onBack() },
                actions = { dev.arrhub.ui.HeaderIconButton(dev.arrhub.ui.Glyph.Settings, "Jellyfin settings", onEditSetup) },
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
                selected != null -> PlayerControls(selected, client, loadError, ::send, onOtherPlayers = { selectedId = null })
                else -> SessionList(list, loadError) { selectedId = it.id }
            }
        }
    }
}

@Composable
private fun SessionList(sessions: List<JfSession>, staleError: String?, onPick: (JfSession) -> Unit) {
    if (sessions.isEmpty()) {
        EmptyBox("No Jellyfin players are active right now. Open Jellyfin on your TV or computer and it will show up here.", dev.arrhub.ui.Glyph.Cast)
        return
    }
    val cs = MaterialTheme.colorScheme
    LazyColumn(Modifier.fillMaxSize().readableWidth(), contentPadding = PaddingValues(horizontal = 20.dp, vertical = 8.dp)) {
        if (staleError != null) item { Text(staleError, color = cs.error, style = MaterialTheme.typography.bodySmall) }
        itemsIndexed(sessions, key = { _, it -> it.id }) { i, s ->
            Column {
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 64.dp).then(if (s.controllable) Modifier.softTap(Modifier.clickable { onPick(s) }) else Modifier).padding(vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Box(Modifier.size(40.dp).clip(RoundedCornerShape(12.dp)).background(cs.surfaceContainer), contentAlignment = Alignment.Center) {
                        Icon(deviceIcon(s), null, Modifier.size(22.dp))
                    }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text(s.deviceName, Modifier.fitWidth(), style = MaterialTheme.typography.bodyLarge.copy(fontSize = 16.sp, fontWeight = FontWeight.SemiBold), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            when {
                                !s.controllable -> "This app doesn't accept remote control"
                                s.nowPlaying != null -> (if (s.isPaused) "Paused: " else "Playing: ") + listOfNotNull(s.nowPlaying!!.title, s.nowPlaying!!.subtitle).joinToString(" · ")
                                else -> listOfNotNull(s.client.ifBlank { null }, s.userName).joinToString(" · ")
                            },
                            style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp, fontWeight = FontWeight.Medium), color = cs.onSurfaceVariant,
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (s.controllable) Icon(dev.arrhub.ui.Glyph.ChevronRight, null, Modifier.size(18.dp), tint = cs.onSurfaceVariant)
                }
                if (i < sessions.lastIndex) HorizontalDivider(thickness = 1.dp, color = cs.outlineVariant)
            }
        }
    }
}

private fun deviceIcon(s: JfSession): ImageVector {
    val text = (s.client + " " + s.deviceName).lowercase()
    return when {
        listOf("tv", "android tv", "roku", "fire", "webos", "tizen", "kodi").any { it in text } -> dev.arrhub.ui.Glyph.Tv
        listOf("android", "ios", "iphone", "phone").any { it in text } -> dev.arrhub.ui.Glyph.Devices
        else -> dev.arrhub.ui.Glyph.Tv
    }
}

@Composable
private fun PlayerControls(
    s: JfSession,
    client: JellyfinClient,
    staleError: String?,
    send: (suspend JellyfinClient.() -> Unit) -> Unit,
    onOtherPlayers: () -> Unit,
) {
    // Ticks twice a second so the progress bar moves between polls.
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { now = System.currentTimeMillis(); delay(500) } }
    val cs = MaterialTheme.colorScheme
    var dragging by remember { mutableStateOf<Float?>(null) }
    var navOpen by rememberSaveable(s.id) { mutableStateOf(false) }
    val np = s.nowPlaying
    val run = np?.runTimeTicks?.takeIf { it > 0 }
    val pos = s.positionAt(now)

    Column(
        Modifier.fillMaxSize().readableWidth(560.dp).verticalScroll(rememberScrollState()).padding(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        // Which player this controls; "Other players" goes back to the list.
        Row(
            Modifier.fillMaxWidth().height(48.dp).clip(RoundedCornerShape(12.dp)).background(cs.surfaceVariant)
                .clickable(onClick = onOtherPlayers).padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(s.deviceName, style = MaterialTheme.typography.bodyLarge.copy(fontSize = 16.sp, fontWeight = FontWeight.SemiBold), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).padding(end = 10.dp).fitWidth())
            Text("Other players", style = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.sp), color = cs.onSurfaceVariant)
        }
        if (staleError != null) Text(staleError, color = cs.error, style = MaterialTheme.typography.bodySmall)

        if (np != null) {
            var wideFailed by remember(np.id) { mutableStateOf(false) }
            AsyncImage(
                model = if (wideFailed) client.imageUrl(np.id) else client.backdropUrl(np.id),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                onError = { wideFailed = true },
                modifier = Modifier.fillMaxWidth().aspectRatio(16f / 8.2f).clip(RoundedCornerShape(18.dp)).background(cs.surfaceContainer),
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(8.dp).background(if (s.isPaused) cs.onSurfaceVariant else dev.arrhub.ui.LocalAccent.current, CircleShape))
                Spacer(Modifier.width(10.dp))
                Text(
                    (if (s.isPaused) "Paused: " else "Playing: ") + listOfNotNull(np.title, np.subtitle).joinToString(" · "),
                    Modifier.fitWidth(0.7f, orWrap = true),
                    style = MaterialTheme.typography.bodyLarge.copy(fontSize = 15.sp, fontWeight = FontWeight.Medium), maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
            }
            if (run != null) Column {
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
                    Text(formatTicks((shown * run).toLong()), style = MaterialTheme.typography.labelMedium.copy(fontSize = 13.sp), color = cs.onSurfaceVariant)
                    Spacer(Modifier.weight(1f))
                    Text(formatTicks(run), style = MaterialTheme.typography.labelMedium.copy(fontSize = 13.sp), color = cs.onSurfaceVariant)
                }
            }
            // As far as the Skip buttons setting says, like the player.
            val back = client.config.skipBackSec
            val forward = client.config.skipForwardSec
            val canSkip = s.canSeek && s.supportsMediaControl
            // The mockup's transport row: small skip ends, ±seconds, and the big white play/pause. Smaller where they would touch.
            val narrow = androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp < 350
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                dev.arrhub.ui.RoundButton("Previous", { send { playstate(s.id, "PreviousTrack") } }, size = if (narrow) 42.dp else 48.dp) { Icon(dev.arrhub.ui.Glyph.Previous, null, Modifier.size(20.dp)) }
                dev.arrhub.ui.RoundButton("Back $back seconds", { send { playstate(s.id, "Seek", (s.positionAt(System.currentTimeMillis()) - back * 1_000L * TICKS_PER_MS).coerceAtLeast(0)) } }, size = if (narrow) 50.dp else 56.dp, enabled = canSkip) {
                    Text("−$back", style = MaterialTheme.typography.titleMedium.copy(fontSize = 17.sp, fontWeight = FontWeight.Bold))
                }
                Box(
                    Modifier.size(if (narrow) 64.dp else 76.dp).clip(CircleShape).background(cs.onSurface)
                        .clickable(onClickLabel = if (s.isPaused) "Play" else "Pause") { send { playstate(s.id, if (s.isPaused) "Unpause" else "Pause") } },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(if (s.isPaused) dev.arrhub.ui.Glyph.Play else dev.arrhub.ui.Glyph.Pause, if (s.isPaused) "Play" else "Pause", Modifier.size(30.dp), tint = cs.surface)
                }
                dev.arrhub.ui.RoundButton("Forward $forward seconds", { send { playstate(s.id, "Seek", s.positionAt(System.currentTimeMillis()) + forward * 1_000L * TICKS_PER_MS) } }, size = if (narrow) 50.dp else 56.dp, enabled = canSkip) {
                    Text("+$forward", style = MaterialTheme.typography.titleMedium.copy(fontSize = 17.sp, fontWeight = FontWeight.Bold))
                }
                dev.arrhub.ui.RoundButton("Next", { send { playstate(s.id, "NextTrack") } }, size = if (narrow) 42.dp else 48.dp) { Icon(dev.arrhub.ui.Glyph.Next, null, Modifier.size(20.dp)) }
            }
        } else {
            Text("Nothing is playing on ${s.deviceName}.", style = MaterialTheme.typography.bodyLarge.copy(fontSize = 16.sp, fontWeight = FontWeight.Medium))
            Text(
                "Start something on the player, or use Navigation to browse.",
                style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant,
            )
        }

        // Buttons in rows of three, like the mockup.
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            val canSet = s.supports("SetVolume") && s.volume != null
            val canStep = s.supports("VolumeUp") || canSet
            if (canStep || s.supports("ToggleMute")) dev.arrhub.ui.ButtonRow(gap = 10.dp) {
                RemoteButton("Vol −", enabled = canStep) {
                    if (canSet) send { setVolume(s.id, ((s.volume ?: 0) - 10).coerceAtLeast(0)) } else send { command(s.id, "VolumeDown") }
                }
                RemoteButton(if (s.isMuted) "Unmute" else "Mute", enabled = s.supports("ToggleMute")) { send { command(s.id, "ToggleMute") } }
                RemoteButton("Vol +", enabled = canStep) {
                    if (canSet) send { setVolume(s.id, ((s.volume ?: 0) + 10).coerceAtMost(100)) } else send { command(s.id, "VolumeUp") }
                }
            }
            if (np != null) dev.arrhub.ui.ButtonRow(gap = 10.dp) {
                val showAudio = np.audio.size > 1 && s.supports("SetAudioStreamIndex")
                val showSubs = np.subtitles.isNotEmpty() && s.supports("SetSubtitleStreamIndex")
                StreamMenu("Audio", np.audio, s.audioIndex, includeOff = false, enabled = showAudio) { idx -> send { setAudio(s.id, idx) } }
                StreamMenu("Subtitles", np.subtitles, s.subtitleIndex, includeOff = true, enabled = showSubs) { idx -> send { setSubtitles(s.id, idx) } }
                RemoteButton("Stop") { send { playstate(s.id, "Stop") } }
            }
            if (s.supports("MoveUp") || s.supports("Select")) {
                // With nothing playing the arrows are the whole point, so they stay open.
                if (np != null) RemoteButton(if (navOpen) "Hide navigation" else "Navigation", Modifier.fillMaxWidth()) { navOpen = !navOpen }
                if (navOpen || np == null) DPad(s, send)
            }
        }
    }
}

@Composable
private fun RemoteButton(label: String, modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit) {
    OutlinedButton(onClick = onClick, enabled = enabled, modifier = modifier.height(48.dp), contentPadding = PaddingValues(horizontal = 8.dp)) { ButtonLabel(label) }
}

@Composable
private fun StreamMenu(
    label: String, options: List<JfStream>, selected: Int?, includeOff: Boolean, enabled: Boolean, modifier: Modifier = Modifier, onPick: (Int) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    val cs = MaterialTheme.colorScheme
    Box(modifier) {
        RemoteButton(label, Modifier.fillMaxWidth(), enabled = enabled) { open = true }
        DropdownMenu(
            expanded = open, onDismissRequest = { open = false },
            shape = RoundedCornerShape(14.dp), containerColor = cs.surfaceContainer, tonalElevation = 0.dp, shadowElevation = 0.dp,
            border = androidx.compose.foundation.BorderStroke(1.dp, cs.outlineVariant),
        ) {
            if (includeOff) DropdownMenuItem(
                text = { Text("Off") }, onClick = { open = false; onPick(-1) },
                trailingIcon = { if (selected == null || selected < 0) Icon(dev.arrhub.ui.Glyph.Check, null, tint = dev.arrhub.ui.LocalAccent.current) },
            )
            options.forEach { o ->
                DropdownMenuItem(
                    text = { Text(o.title) }, onClick = { open = false; onPick(o.index) },
                    trailingIcon = { if (selected == o.index) Icon(dev.arrhub.ui.Glyph.Check, null, tint = dev.arrhub.ui.LocalAccent.current) },
                )
            }
        }
    }
}

@Composable
private fun DPad(s: JfSession, send: (suspend JellyfinClient.() -> Unit) -> Unit) {
    fun c(name: String) = send { command(s.id, name) }
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        IconButton(onClick = { c("MoveUp") }) { Icon(dev.arrhub.ui.Glyph.ChevronUp, "Up", Modifier.size(36.dp)) }
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { c("MoveLeft") }) { Icon(dev.arrhub.ui.Glyph.Back, "Left", Modifier.size(36.dp)) }
            dev.arrhub.ui.RoundButton("OK", { c("Select") }, size = 72.dp) { ButtonLabel("OK") }
            IconButton(onClick = { c("MoveRight") }) { Icon(dev.arrhub.ui.Glyph.ChevronRight, "Right", Modifier.size(36.dp)) }
        }
        IconButton(onClick = { c("MoveDown") }) { Icon(dev.arrhub.ui.Glyph.ChevronDown, "Down", Modifier.size(36.dp)) }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { c("Back") }, contentPadding = ButtonPadding, modifier = Modifier.height(48.dp)) { ButtonLabel("Back") }
            OutlinedButton(onClick = { c("GoHome") }, modifier = Modifier.height(48.dp)) { Icon(dev.arrhub.ui.Glyph.Layout, "Home") }
            if (s.supports("ToggleOsdMenu")) OutlinedButton(onClick = { c("ToggleOsdMenu") }, modifier = Modifier.height(48.dp)) { Icon(dev.arrhub.ui.Glyph.ListView, "Menu") }
        }
    }
}

private fun formatTicks(ticks: Long): String {
    val total = (ticks.coerceAtLeast(0) / TICKS_PER_MS / 1000)
    val h = total / 3600; val m = (total % 3600) / 60; val sec = total % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, sec) else "%d:%02d".format(m, sec)
}
