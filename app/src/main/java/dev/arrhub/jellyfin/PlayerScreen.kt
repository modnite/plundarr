package dev.arrhub.jellyfin

import android.graphics.Typeface
import android.view.View
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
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
import kotlinx.coroutines.launch
import kotlinx.coroutines.coroutineScope

internal enum class Menu { NONE, SUBTITLES, AUDIO, SPEED, TOGETHER }

private val SIZES = listOf(0.75f to "Small", 1f to "Normal", 1.3f to "Large", 1.6f to "Huge")
private val SPEEDS = listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f)

/** The full-screen player: video, our subtitles, and the controls overlay with its menus. */
@androidx.annotation.OptIn(UnstableApi::class)
@Composable
fun PlayerScreen(
    c: PlayerController, inPip: Boolean, onBack: () -> Unit, onPip: () -> Unit,
    isTv: Boolean = false, pipSupported: Boolean = true,
) {
    var controlsVisible by remember { mutableStateOf(true) }
    // Remote / D-pad support (Google TV, keyboards).
    val rootFocus = remember { FocusRequester() }
    val playFocus = remember { FocusRequester() }
    var keyMode by remember { mutableStateOf(isTv) }
    var controlsFocused by remember { mutableStateOf(false) }
    var seekFlash by remember { mutableIntStateOf(0) }
    var menu by remember { mutableStateOf(Menu.NONE) }
    var interaction by remember { mutableIntStateOf(0) }
    var position by remember { mutableLongStateOf(0L) }
    var duration by remember { mutableLongStateOf(0L) }
    var dragging by remember { mutableStateOf<Float?>(null) }
    // Double-tap feedback: which side and how many seconds, shown briefly.
    var skipBubble by remember { mutableStateOf<Pair<Boolean, Int>?>(null) }
    var skipBubbleKey by remember { mutableIntStateOf(0) }
    LaunchedEffect(skipBubbleKey) { if (skipBubble != null) { delay(900); skipBubble = null } }
    // Press-and-hold 2x: the speed to go back to on release.
    var speedBeforeHold by remember { mutableStateOf<Float?>(null) }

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
    LaunchedEffect(Unit) { runCatching { rootFocus.requestFocus() } }
    // With a remote, showing the controls puts focus on play/pause; hiding them hands keys back to the player.
    LaunchedEffect(controlsVisible, keyMode) {
        if (controlsVisible && keyMode) { delay(80); runCatching { playFocus.requestFocus() } }
        else if (!controlsVisible) runCatching { rootFocus.requestFocus() }
    }
    LaunchedEffect(seekFlash) { if (seekFlash > 0) { delay(1_500); seekFlash = 0 } }
    // Back hides the controls first; a second Back leaves the player.
    BackHandler(enabled = controlsVisible && menu == Menu.NONE && c.error == null && !inPip) { controlsVisible = false }

    fun onKey(e: KeyEvent): Boolean {
        if (inPip) return false
        // Back: Compose turns it into "leave focus" when a control has focus, so the BackHandler never fires
        // on a TV remote. Handle it here: first Back hides the controls, the next leaves the player.
        if (e.key == Key.Back && menu == Menu.NONE) {
            if (e.type == KeyEventType.KeyUp) {
                if (controlsVisible && c.error == null) controlsVisible = false else onBack()
            }
            return true
        }
        if (e.type != KeyEventType.KeyDown) return false
        keyMode = true; interaction++
        val center = e.key == Key.DirectionCenter || e.key == Key.Enter || e.key == Key.NumPadEnter
        val direction = e.key == Key.DirectionLeft || e.key == Key.DirectionRight || e.key == Key.DirectionUp || e.key == Key.DirectionDown
        when (e.key) {
            Key.MediaPlayPause -> { c.togglePlay(); controlsVisible = true; return true }
            Key.MediaPlay -> { if (!c.isPlaying) c.togglePlay(); return true }
            Key.MediaPause -> { if (c.isPlaying) c.togglePlay(); controlsVisible = true; return true }
            Key.MediaFastForward -> { c.skipForward(); seekFlash++; return true }
            Key.MediaRewind -> { c.skipBack(); seekFlash++; return true }
        }
        if (menu != Menu.NONE || c.error != null) return false
        if (!controlsVisible) {
            when {
                center -> { c.togglePlay(); controlsVisible = true }
                e.key == Key.DirectionLeft -> { c.skipBack(); seekFlash++ }
                e.key == Key.DirectionRight -> { c.skipForward(); seekFlash++ }
                e.key == Key.DirectionUp || e.key == Key.DirectionDown -> controlsVisible = true
                else -> return false
            }
            return true
        }
        // Controls showing but nothing focused yet (e.g. after touch): the first key lands on play/pause.
        if (!controlsFocused && (center || direction)) { runCatching { playFocus.requestFocus() }; return true }
        return false
    }

    // Short messages (group joins, errors loading subtitles...).
    LaunchedEffect(c.toast) { if (c.toast != null) { delay(3_500); c.toast = null } }

    Box(
        Modifier.fillMaxSize().background(Color.Black)
            .focusRequester(rootFocus).focusable()
            .onPreviewKeyEvent(::onKey)
            .pointerInput(c) {
            detectTapGestures(
                onTap = { keyMode = false; controlsVisible = !controlsVisible; interaction++ },
                onDoubleTap = { o ->
                    val back = o.x < size.width / 2
                    if (back) c.skipBack() else c.skipForward()
                    // Repeated double-taps on the same side add up in the bubble ("+60 s").
                    val step = ((if (back) c.skipBackMs else c.skipForwardMs) / 1000).toInt()
                    skipBubble = if (skipBubble?.first == back) back to skipBubble!!.second + step else back to step
                    skipBubbleKey++
                    interaction++
                },
                // Press and hold: 2x speed until you let go.
                onLongPress = { },
                onPress = { coroutineScope {
                    val hold = launch {
                        delay(viewConfiguration.longPressTimeoutMillis)
                        if (!c.casting && c.isPlaying) { speedBeforeHold = c.speed; c.setSpeed(2f) }
                    }
                    tryAwaitRelease()
                    hold.cancel()
                    speedBeforeHold?.let { c.setSpeed(it); speedBeforeHold = null }
                } },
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
            modifier = Modifier.fillMaxSize().padding(bottom = if (controlsVisible && !inPip) (if (isTv) 230.dp else 96.dp) else 8.dp),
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
                if (isTv) TvPlayerControls(
                    c = c, position = position, duration = duration,
                    onMenu = { menu = it; interaction++ }, onInteract = { interaction++ },
                    playFocus = playFocus, onFocusState = { controlsFocused = it },
                ) else PhonePlayerControls(
                    c = c, position = position, duration = duration, dragging = dragging,
                    onDrag = { dragging = it; interaction++ },
                    onDragEnd = { dragging?.let { f -> c.seekTo((f * duration).toLong()) }; dragging = null },
                    onBack = onBack, onPip = onPip, onMenu = { menu = it; interaction++ },
                    onInteract = { interaction++ },
                    pipSupported = pipSupported, playFocus = playFocus,
                    onFocusState = { controlsFocused = it },
                )
            }
            // Seeking with the remote while the controls are hidden: a small position bar instead of the full overlay.
            if (seekFlash > 0 && !controlsVisible && duration > 0) {
                Column(
                    Modifier.align(Alignment.BottomCenter).fillMaxWidth().safeDrawingPadding().padding(horizontal = 32.dp, vertical = 16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text("${clockMs(position)} / ${clockMs(duration)}", color = Color.White, style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(8.dp))
                    ProgressBar(progress = { position.toFloat() / duration }, modifier = Modifier.fillMaxWidth(), color = JellyfinAccent, trackColor = Color.White.copy(alpha = 0.3f))
                }
            }
            skipBubble?.let { (back, secs) ->
                Text(
                    if (back) "−$secs s" else "+$secs s", color = Color.White, style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.align(if (back) Alignment.CenterStart else Alignment.CenterEnd).padding(horizontal = 48.dp)
                        .clip(CircleShape).background(Color.Black.copy(alpha = 0.55f)).padding(horizontal = 20.dp, vertical = 12.dp),
                )
            }
            if (speedBeforeHold != null) {
                Row(
                    Modifier.align(Alignment.TopCenter).safeDrawingPadding().padding(top = 24.dp)
                        .clip(CircleShape).background(Color.Black.copy(alpha = 0.6f)).padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Filled.FastForward, null, tint = Color.White, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("2×", color = Color.White, style = MaterialTheme.typography.titleMedium)
                }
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
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable(onClick = onClick).padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        RadioButton(selected = selected, onClick = onClick)
        Spacer(Modifier.width(8.dp))
        Column {
            Text(label, style = MaterialTheme.typography.bodyLarge)
            note?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
    }
}

internal fun speedLabel(s: Float) = (if (s % 1f == 0f) "%.0f".format(s) else "%s".format(s)) + "×"

private fun delayLabel(ms: Long): String = if (ms == 0L) "0.0 s" else "%+.1f s".format(ms / 1000.0).replace("-", "−")

internal fun clockMs(ms: Long): String = clock(ms.coerceAtLeast(0) * TICKS_PER_MS)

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
    // Optional slimmer look (phone player): a small round thumb and a thin track. Null keeps Material's defaults.
    thumbSize: androidx.compose.ui.unit.Dp? = null,
    trackHeight: androidx.compose.ui.unit.Dp? = null,
) {
    val track: @Composable (SliderState) -> Unit = { state ->
        SliderDefaults.Track(
            sliderState = state, colors = colors, enabled = enabled, drawStopIndicator = null, thumbTrackGapSize = 0.dp,
            modifier = if (trackHeight != null) Modifier.height(trackHeight) else Modifier,
        )
    }
    if (thumbSize == null) Slider(
        value = value, onValueChange = onValueChange, modifier = modifier, enabled = enabled,
        onValueChangeFinished = onValueChangeFinished, valueRange = valueRange, colors = colors, track = track,
    ) else Slider(
        value = value, onValueChange = onValueChange, modifier = modifier, enabled = enabled,
        onValueChangeFinished = onValueChangeFinished, valueRange = valueRange, colors = colors, track = track,
        thumb = { Box(Modifier.size(thumbSize).clip(CircleShape).background(colors.thumbColor)) },
    )
}

/** Clear focus outline for remote/D-pad use; invisible until the element is focused. */
@Composable
internal fun Modifier.focusRing(shape: androidx.compose.ui.graphics.Shape = CircleShape): Modifier {
    var focused by remember { mutableStateOf(false) }
    return this
        .onFocusChanged { focused = it.isFocused || it.hasFocus }
        .border(width = 2.dp, color = if (focused) Color.White else Color.Transparent, shape = shape)
}
