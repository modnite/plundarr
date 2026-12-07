package dev.arrhub.jellyfin

import android.graphics.Typeface
import android.view.View
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.PlayerView
import androidx.media3.ui.SubtitleView
import dev.arrhub.ui.ButtonLabel
import dev.arrhub.ui.ButtonPadding
import dev.arrhub.ui.ProgressBar
import dev.arrhub.ui.TextButtonPadding
import kotlinx.coroutines.delay

private enum class Menu { NONE, SUBTITLES, AUDIO, SPEED, TOGETHER }

private val SIZES = listOf(0.75f to "Small", 1f to "Normal", 1.3f to "Large", 1.6f to "Huge")
private val SPEEDS = listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f)

/** The full-screen player: video, our subtitles, and the controls overlay with its menus. */
@androidx.annotation.OptIn(UnstableApi::class)
@Composable
fun PlayerScreen(c: PlayerController, inPip: Boolean, onBack: () -> Unit, onPip: () -> Unit) {
    var controlsVisible by remember { mutableStateOf(true) }
    var menu by remember { mutableStateOf(Menu.NONE) }
    var interaction by remember { mutableIntStateOf(0) }
    var position by remember { mutableLongStateOf(0L) }
    var duration by remember { mutableLongStateOf(0L) }
    var dragging by remember { mutableStateOf<Float?>(null) }

    // Progress clock.
    LaunchedEffect(c) {
        while (true) {
            c.activePlayer?.let { p ->
                position = p.currentPosition.coerceAtLeast(0)
                duration = p.duration.takeIf { it > 0 } ?: (c.item?.runTimeTicks?.div(TICKS_PER_MS) ?: 0L)
            }
            delay(250)
        }
    }
    // Hide controls after a few seconds of playback without touches.
    LaunchedEffect(controlsVisible, c.isPlaying, interaction, menu) {
        if (controlsVisible && c.isPlaying && menu == Menu.NONE) { delay(4_000); controlsVisible = false }
    }
    // Short messages (group joins, errors loading subtitles...).
    LaunchedEffect(c.toast) { if (c.toast != null) { delay(3_500); c.toast = null } }

    Box(
        Modifier.fillMaxSize().background(Color.Black).pointerInput(c) {
            detectTapGestures(
                onTap = { controlsVisible = !controlsVisible; interaction++ },
                onDoubleTap = { o -> if (o.x < size.width / 2) c.seekBy(-10_000) else c.seekBy(30_000); interaction++ },
            )
        },
    ) {
        key(c.playerVersion) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    PlayerView(ctx).apply {
                        useController = false
                        subtitleView?.visibility = View.GONE
                        resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                        keepScreenOn = true
                        setKeepContentOnPlayerReset(true)
                    }
                },
                update = { it.player = if (c.casting) null else c.exo },
            )
        }

        if (c.casting) {
            Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(Icons.Filled.CastConnected, null, Modifier.size(56.dp), tint = Color.White)
                Text("Playing on your TV", color = Color.White, style = MaterialTheme.typography.titleMedium)
            }
        }

        // Plundarr's own subtitle layer (delay, size and style live here).
        AndroidView(
            modifier = Modifier.fillMaxSize().padding(bottom = if (controlsVisible && !inPip) 96.dp else 8.dp),
            factory = { ctx -> SubtitleView(ctx) },
            update = { v ->
                v.setCues(c.cues)
                v.setFractionalTextSize(SubtitleView.DEFAULT_TEXT_SIZE_FRACTION * c.subtitleScale * (if (inPip) 1.4f else 1f))
                v.setApplyEmbeddedStyles(false)
                v.setStyle(captionStyle(c.subtitleStyle))
            },
        )

        if (c.loading && c.error == null) CircularProgressIndicator(Modifier.align(Alignment.Center), color = JellyfinAccent)

        c.error?.let { msg ->
            Column(
                Modifier.align(Alignment.Center).padding(32.dp).background(Color.Black.copy(alpha = 0.7f)).padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(msg, color = Color.White)
                Button(onClick = onBack, contentPadding = ButtonPadding) { ButtonLabel("Close") }
            }
        }

        if (!inPip) {
            AnimatedVisibility(visible = controlsVisible && c.error == null, enter = fadeIn(), exit = fadeOut()) {
                Controls(
                    c = c, position = position, duration = duration, dragging = dragging,
                    onDrag = { dragging = it; interaction++ },
                    onDragEnd = { dragging?.let { f -> c.seekTo((f * duration).toLong()) }; dragging = null },
                    onBack = onBack, onPip = onPip, onMenu = { menu = it; interaction++ },
                    onInteract = { interaction++ },
                )
            }
            c.toast?.let {
                Text(
                    it, color = Color.White,
                    modifier = Modifier.align(Alignment.TopCenter).safeDrawingPadding().padding(top = 64.dp)
                        .clip(CircleShape).background(Color.Black.copy(alpha = 0.75f)).padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
        }
    }

    if (menu != Menu.NONE && !inPip) {
        PlayerMenu(c, menu) { menu = Menu.NONE }
    }
}

@androidx.annotation.OptIn(UnstableApi::class)
private fun captionStyle(style: SubStyle): CaptionStyleCompat = when (style) {
    SubStyle.WHITE -> CaptionStyleCompat(
        Color.White.toArgb(), Color.Transparent.toArgb(), Color.Transparent.toArgb(),
        CaptionStyleCompat.EDGE_TYPE_OUTLINE, Color.Black.toArgb(), Typeface.DEFAULT_BOLD,
    )
    SubStyle.YELLOW -> CaptionStyleCompat(
        Color(0xFFFFE14D).toArgb(), Color.Transparent.toArgb(), Color.Transparent.toArgb(),
        CaptionStyleCompat.EDGE_TYPE_OUTLINE, Color.Black.toArgb(), Typeface.DEFAULT_BOLD,
    )
    SubStyle.BOXED -> CaptionStyleCompat(
        Color.White.toArgb(), Color.Black.copy(alpha = 0.7f).toArgb(), Color.Transparent.toArgb(),
        CaptionStyleCompat.EDGE_TYPE_NONE, Color.Transparent.toArgb(), Typeface.DEFAULT,
    )
}

@Composable
private fun Controls(
    c: PlayerController, position: Long, duration: Long, dragging: Float?,
    onDrag: (Float) -> Unit, onDragEnd: () -> Unit, onBack: () -> Unit, onPip: () -> Unit,
    onMenu: (Menu) -> Unit, onInteract: () -> Unit,
) {
    val white = Color.White
    Box(
        Modifier.fillMaxSize().background(
            Brush.verticalGradient(0f to Color.Black.copy(alpha = 0.6f), 0.3f to Color.Transparent, 0.7f to Color.Transparent, 1f to Color.Black.copy(alpha = 0.75f))
        ),
    ) {
        // Top: back, title, watch together, cast, picture-in-picture.
        Row(Modifier.align(Alignment.TopCenter).fillMaxWidth().safeDrawingPadding().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = white) }
            Column(Modifier.weight(1f)) {
                Text(c.title(), color = white, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                c.subtitleLine()?.let { Text(it, color = white.copy(alpha = 0.8f), style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            }
            IconButton(onClick = { onMenu(Menu.TOGETHER) }) {
                Icon(Icons.Filled.Groups, "Watch together", tint = if (c.sync.inGroup) JellyfinAccent else white)
            }
            if (c.castAvailable) CastButton(Modifier.size(48.dp))
            IconButton(onClick = onPip) { Icon(Icons.Filled.PictureInPictureAlt, "Picture in picture", tint = white) }
        }

        // Centre: back 10s, play/pause, forward 30s.
        Row(Modifier.align(Alignment.Center), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(32.dp)) {
            IconButton(onClick = { c.seekBy(-10_000); onInteract() }, Modifier.size(56.dp)) { Icon(Icons.Filled.Replay10, "Back 10 seconds", Modifier.size(36.dp), tint = white) }
            IconButton(onClick = { c.togglePlay(); onInteract() }, Modifier.size(72.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.35f))) {
                Icon(if (c.isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow, if (c.isPlaying) "Pause" else "Play", Modifier.size(48.dp), tint = white)
            }
            IconButton(onClick = { c.seekBy(30_000); onInteract() }, Modifier.size(56.dp)) { Icon(Icons.Filled.Forward30, "Forward 30 seconds", Modifier.size(36.dp), tint = white) }
        }

        // Bottom: seek bar and menus.
        Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().safeDrawingPadding().padding(horizontal = 16.dp)) {
            val fraction = dragging ?: if (duration > 0) (position.toFloat() / duration).coerceIn(0f, 1f) else 0f
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(clockMs((fraction * duration).toLong()), color = white, style = MaterialTheme.typography.labelMedium)
                PlainSlider(
                    value = fraction, onValueChange = onDrag, onValueChangeFinished = onDragEnd,
                    enabled = duration > 0, modifier = Modifier.weight(1f).padding(horizontal = 12.dp),
                    colors = SliderDefaults.colors(thumbColor = JellyfinAccent, activeTrackColor = JellyfinAccent, inactiveTrackColor = white.copy(alpha = 0.3f)),
                )
                Text("-" + clockMs(duration - (fraction * duration).toLong()), color = white, style = MaterialTheme.typography.labelMedium)
            }
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                MenuButton(Icons.Filled.Subtitles, "Subtitles") { onMenu(Menu.SUBTITLES) }
                MenuButton(Icons.Filled.Audiotrack, "Audio") { onMenu(Menu.AUDIO) }
                MenuButton(Icons.Filled.Speed, if (c.speed == 1f) "Speed" else speedLabel(c.speed)) { onMenu(Menu.SPEED) }
                if (c.hasNext) MenuButton(Icons.Filled.SkipNext, "Next episode") { c.nextEpisode(); onInteract() }
            }
        }
    }
}

@Composable
private fun MenuButton(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, onClick: () -> Unit) {
    TextButton(onClick = onClick, contentPadding = TextButtonPadding, colors = ButtonDefaults.textButtonColors(contentColor = Color.White)) {
        Icon(icon, null, Modifier.size(20.dp)); Spacer(Modifier.width(8.dp)); ButtonLabel(label)
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun PlayerMenu(c: PlayerController, menu: Menu, onDismiss: () -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            when (menu) {
                Menu.SUBTITLES -> SubtitlesMenu(c)
                Menu.AUDIO -> {
                    Text("Audio", style = MaterialTheme.typography.titleLarge)
                    if (c.audioOptions.isEmpty()) Text("This video has one audio track.")
                    c.audioOptions.forEach { o ->
                        ChoiceRow(o.label, o.selected) { c.selectAudio(o); onDismiss() }
                    }
                }
                Menu.SPEED -> {
                    Text("Playback speed", style = MaterialTheme.typography.titleLarge)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        SPEEDS.forEach { s ->
                            FilterChip(selected = c.speed == s, onClick = { c.setSpeed(s) }, label = { ButtonLabel(speedLabel(s)) })
                        }
                    }
                    if (c.sync.inGroup) Text("Speed is yours only; the group stays in sync on play, pause and seek.", style = MaterialTheme.typography.bodySmall)
                }
                Menu.TOGETHER -> TogetherMenu(c)
                Menu.NONE -> Unit
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SubtitlesMenu(c: PlayerController) {
    val streams = c.playback?.subtitleStreams.orEmpty()
    Text("Subtitles", style = MaterialTheme.typography.titleLarge)
    ChoiceRow("Off", c.subtitleIndex < 0) { c.selectSubtitle(-1) }
    streams.forEach { s ->
        ChoiceRow(s.title, c.subtitleIndex == s.index, note = if (!s.isText) "Image subtitles: Jellyfin burns these into the video" else null) {
            c.selectSubtitle(s.index)
        }
    }
    if (streams.isEmpty()) Text("No subtitles in this video.", style = MaterialTheme.typography.bodyMedium)

    HorizontalDivider()
    Text("Delay", style = MaterialTheme.typography.titleMedium)
    Text(
        "Shows subtitles later (+) or earlier (−) to match the speech. Text subtitles only.",
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = { c.nudgeSubtitleDelay(-1_000) }, contentPadding = TextButtonPadding) { ButtonLabel("−1 s") }
        OutlinedButton(onClick = { c.nudgeSubtitleDelay(-100) }, contentPadding = TextButtonPadding) { ButtonLabel("−0.1 s") }
        Text(delayLabel(c.subtitleDelayMs), style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(horizontal = 8.dp))
        OutlinedButton(onClick = { c.nudgeSubtitleDelay(100) }, contentPadding = TextButtonPadding) { ButtonLabel("+0.1 s") }
        OutlinedButton(onClick = { c.nudgeSubtitleDelay(1_000) }, contentPadding = TextButtonPadding) { ButtonLabel("+1 s") }
        if (c.subtitleDelayMs != 0L) TextButton(onClick = { c.subtitleDelayMs = 0 }, contentPadding = TextButtonPadding) { ButtonLabel("Reset") }
    }

    Text("Size", style = MaterialTheme.typography.titleMedium)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SIZES.forEach { (scale, label) ->
            FilterChip(selected = c.subtitleScale == scale, onClick = { c.subtitleScale = scale }, label = { ButtonLabel(label) })
        }
    }
    Text("Style", style = MaterialTheme.typography.titleMedium)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SubStyle.entries.forEach { st ->
            FilterChip(selected = c.subtitleStyle == st, onClick = { c.subtitleStyle = st }, label = { ButtonLabel(st.label) })
        }
    }
}

@Composable
private fun TogetherMenu(c: PlayerController) {
    Text("Watch together", style = MaterialTheme.typography.titleLarge)
    val sync = c.sync
    if (!sync.available) {
        Text(sync.unavailableReason ?: "Watch together isn't available.", style = MaterialTheme.typography.bodyMedium)
        return
    }
    if (c.casting) {
        Text("Stop casting to watch together.", style = MaterialTheme.typography.bodyMedium)
        return
    }
    if (sync.inGroup) {
        Text("You're in ${sync.groupName ?: "a group"}. Play, pause and seeking stay in sync for everyone.", style = MaterialTheme.typography.bodyMedium)
        if (sync.people.isNotEmpty()) Text("Watching: " + sync.people.joinToString(", "), style = MaterialTheme.typography.bodySmall)
        OutlinedButton(onClick = { c.leaveGroup() }, contentPadding = ButtonPadding) { ButtonLabel("Leave group") }
        return
    }
    Text(
        "Uses Jellyfin SyncPlay, so friends can join from any Jellyfin app on the same server.",
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Button(
        onClick = { c.createGroup("Watching ${c.title()}") }, contentPadding = ButtonPadding,
        colors = ButtonDefaults.buttonColors(containerColor = JellyfinAccent, contentColor = Color.White),
    ) {
        Icon(Icons.Filled.GroupAdd, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)); ButtonLabel("Start a group")
    }
    var refresh by remember { mutableIntStateOf(0) }
    val groups by produceState<List<SyncGroup>?>(null, refresh) { value = runCatching { c.groups() }.getOrDefault(emptyList()) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("Open groups", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
        IconButton(onClick = { refresh++ }) { Icon(Icons.Filled.Refresh, "Refresh") }
    }
    when (val list = groups) {
        null -> ProgressBar(Modifier.fillMaxWidth(), color = JellyfinAccent)
        else -> if (list.isEmpty()) Text("No groups right now.", style = MaterialTheme.typography.bodyMedium)
        else list.forEach { g ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(g.name, style = MaterialTheme.typography.bodyLarge)
                    if (g.participants.isNotEmpty()) Text(g.participants.joinToString(", "), style = MaterialTheme.typography.bodySmall)
                }
                OutlinedButton(onClick = { c.joinGroup(g) }, contentPadding = TextButtonPadding) { ButtonLabel("Join") }
            }
        }
    }
}

@Composable
private fun ChoiceRow(label: String, selected: Boolean, note: String? = null, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        RadioButton(selected = selected, onClick = onClick)
        Spacer(Modifier.width(8.dp))
        Column {
            Text(label, style = MaterialTheme.typography.bodyLarge)
            note?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
    }
}

private fun speedLabel(s: Float) = (if (s % 1f == 0f) "%.0f".format(s) else "%s".format(s)) + "×"

private fun delayLabel(ms: Long): String = if (ms == 0L) "0.0 s" else "%+.1f s".format(ms / 1000.0).replace("-", "−")

private fun clockMs(ms: Long): String = clock(ms.coerceAtLeast(0) * TICKS_PER_MS)

/** Slider without Material 3's stop-indicator dot and thumb gap (app-wide rule), so the track reads as one bar. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PlainSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onValueChangeFinished: (() -> Unit)? = null,
    valueRange: ClosedFloatingPointRange<Float> = 0f..1f,
    colors: SliderColors = SliderDefaults.colors(),
) {
    Slider(
        value = value, onValueChange = onValueChange, modifier = modifier, enabled = enabled,
        onValueChangeFinished = onValueChangeFinished, valueRange = valueRange, colors = colors,
        track = { state ->
            SliderDefaults.Track(sliderState = state, colors = colors, enabled = enabled, drawStopIndicator = null, thumbTrackGapSize = 0.dp)
        },
    )
}
