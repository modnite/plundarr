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
import dev.arrhub.ui.Button
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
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

/** What the side panel shows: its two panels, or a page behind one of their rows ([parent] is where Back goes). */
internal enum class Menu(val parent: Menu? = null) {
    NONE, TRACKS, ONLINE(TRACKS), TIMING(TRACKS), OPTIONS, DOWNLOAD(OPTIONS), TOGETHER(OPTIONS), CAST
}


/** The full-screen player: video, our subtitles, and the controls overlay with its menus. */
@androidx.annotation.OptIn(UnstableApi::class)
@Composable
fun PlayerScreen(
    c: PlayerController, inPip: Boolean, onBack: () -> Unit, onPip: () -> Unit,
    isTv: Boolean = false, pipSupported: Boolean = true,
    /** Phone extras (brightness, swipe gestures); null on TV. */
    phone: PhoneExtras? = null,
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
    // Swipe feedback (brightness, volume, seek); lingers a moment after the finger lifts.
    var swipe by remember { mutableStateOf<SwipeFeedback?>(null) }
    var swipeDown by remember { mutableStateOf(false) }
    LaunchedEffect(swipeDown) { if (!swipeDown) { delay(600); swipe = null } }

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
    // Skip intro / next episode. With a remote, the centre key presses the highlighted button while the controls
    // are hidden, so the offer steps aside (and its countdown waits) while the controls are up.
    val prompt = c.prompt
    val remoteBusy = keyMode && controlsVisible
    val promptShown = prompt != null && !inPip && menu == Menu.NONE && c.error == null && !remoteBusy
    var promptChoice by remember { mutableIntStateOf(0) }
    LaunchedEffect(prompt is SkipPrompt.UpNext) {
        promptChoice = 0
        // Controls left over from skipping with the remote make way for the countdown once; called up again, they stay.
        if (prompt is SkipPrompt.UpNext && keyMode) {
            delay(750)
            if (controlsVisible && c.isPlaying && menu == Menu.NONE) controlsVisible = false
        }
    }
    SideEffect { c.holdCountdown = !inPip && (menu != Menu.NONE || dragging != null || (remoteBusy && !c.autoSkipping)) }
    LaunchedEffect(Unit) { runCatching { rootFocus.requestFocus() } }
    // With a remote, showing the controls puts focus on play/pause; hiding them hands keys back to the player.
    // Closing a panel goes back to the button that opened it.
    val menuFocus = remember { mapOf(Menu.TRACKS to FocusRequester(), Menu.OPTIONS to FocusRequester()) }
    var opener by remember { mutableStateOf(Menu.NONE) }
    LaunchedEffect(controlsVisible, keyMode, menu) {
        if (menu != Menu.NONE) { if (menu in menuFocus) opener = menu; return@LaunchedEffect }
        if (controlsVisible && keyMode) {
            delay(80)
            val back = menuFocus[opener].takeIf { isTv }
            opener = Menu.NONE
            if (back == null || runCatching { back.requestFocus() }.isFailure) runCatching { playFocus.requestFocus() }
        }
        else if (!controlsVisible) runCatching { rootFocus.requestFocus() }
    }
    LaunchedEffect(seekFlash) { if (seekFlash > 0) { delay(1_500); seekFlash = 0 } }
    // Back hides the controls first; a second Back leaves the player.
    BackHandler(enabled = controlsVisible && menu == Menu.NONE && c.error == null && !inPip) { controlsVisible = false }
    BackHandler(enabled = menu != Menu.NONE && !inPip) { menu = menu.parent ?: Menu.NONE; interaction++ }

    // Reads only state: the key handler keeps the first onKey it was given, so plain values would go stale in it.
    fun onKey(e: KeyEvent): Boolean {
        if (inPip) return false
        val offered = c.prompt.takeIf { !controlsVisible && menu == Menu.NONE && c.error == null }
        // Back: Compose turns it into "leave focus" when a control has focus, so the BackHandler never fires
        // on a TV remote. Handle it here: first Back hides the controls, the next leaves the player.
        if (e.key == Key.Back && menu != Menu.NONE) {
            if (e.type == KeyEventType.KeyUp) { menu = menu.parent ?: Menu.NONE; interaction++ }
            return true
        }
        if (e.key == Key.Back) {
            if (e.type == KeyEventType.KeyUp) {
                if (offered is SkipPrompt.UpNext) c.dismissPrompt() else if (controlsVisible && c.error == null) controlsVisible = false else onBack()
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
            if (center && e.nativeKeyEvent.repeatCount > 0) return true
            if (offered != null) {
                if (center) { if (promptChoice == 1) c.dismissPrompt() else c.acceptPrompt(); return true }
                if (offered is SkipPrompt.UpNext && (e.key == Key.DirectionLeft || e.key == Key.DirectionRight)) {
                    promptChoice = if (e.key == Key.DirectionRight) 1 else 0
                    return true
                }
            }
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
        }
            .playerSwipes(
                enabled = !isTv && !inPip && menu == Menu.NONE && c.error == null,
                c = c, extras = phone, position = { position }, duration = { duration },
                onFeedback = { f -> if (f != null) { swipe = f; swipeDown = true } else swipeDown = false },
                onInteract = { interaction++ },
            ),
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
            // Above the centre so it never sits behind the play button.
            Column(
                Modifier.align(BiasAlignment(0f, -0.45f))
                    .padding(end = if (menu != Menu.NONE && !inPip) panelWidth(isTv) else 0.dp).padding(horizontal = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Icon(Icons.Filled.CastConnected, null, Modifier.size(26.dp), tint = playerAccent)
                    Text("Playing on ${castDeviceName(c.casting) ?: "your TV"}", color = Color.White, style = MaterialTheme.typography.titleMedium, maxLines = 1)
                }
                Text("Use these controls, or the TV's remote.", color = Color.White.copy(alpha = 0.6f), style = MaterialTheme.typography.bodySmall)
            }
        }

        // The controls stay up behind an open panel, except on a TV while the subtitles are being adjusted.
        val controlsUp = controlsVisible && c.error == null && !(isTv && menu == Menu.TIMING)

        // Plundarr's own subtitle layer (delay, size and style live here).
        AndroidView(
            modifier = Modifier.fillMaxSize()
                .padding(end = if (menu != Menu.NONE && !inPip) panelWidth(isTv) else 0.dp)
                .padding(bottom = if (controlsUp && !inPip) (if (isTv) 196.dp else 112.dp) else if (seekFlash > 0 && !inPip) 48.dp else 8.dp),
            factory = { ctx -> SubtitleView(ctx) },
            update = { v ->
                v.setCues(c.cues)
                v.setFractionalTextSize(SubtitleView.DEFAULT_TEXT_SIZE_FRACTION * c.subtitleScale * (if (inPip) 1.4f else 1f))
                v.setApplyEmbeddedStyles(false)
                v.setStyle(captionStyle(c.subtitleStyle))
            },
        )

        // While the phone's controls are up the ring turns around their play button instead.
        if (c.loading && c.error == null && (isTv || inPip || !controlsUp)) CircularProgressIndicator(Modifier.align(Alignment.Center), color = playerAccent)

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
            AnimatedVisibility(visible = controlsUp, enter = fadeIn(), exit = fadeOut()) {
                if (isTv) TvPlayerControls(
                    c = c, position = position, duration = duration,
                    onMenu = { menu = it; interaction++ }, onInteract = { interaction++ },
                    playFocus = playFocus, menuFocus = menuFocus, onFocusState = { controlsFocused = it },
                ) else PhonePlayerControls(
                    c = c, position = position, duration = duration, dragging = dragging,
                    onDrag = { dragging = it; interaction++ },
                    onDragEnd = { dragging?.let { f -> c.seekTo((f * duration).toLong()) }; dragging = null },
                    onBack = onBack, onMenu = { menu = it; interaction++ },
                    onInteract = { interaction++ },
                    playFocus = playFocus, onFocusState = { controlsFocused = it },
                )
            }
            if (promptShown && prompt != null) SkipPromptView(
                prompt, imageUrl = { id -> c.jellyfin?.imageUrl(id, 270) }, tv = isTv, selected = if (keyMode) promptChoice else -1,
                onAccept = { c.acceptPrompt() }, onDismiss = { c.dismissPrompt() },
                modifier = Modifier.align(Alignment.BottomEnd).safeDrawingPadding()
                    .padding(end = if (isTv) 48.dp else 16.dp, bottom = if (isTv) 48.dp else if (controlsVisible) 118.dp else 24.dp),
            )
            // Seeking with the remote while the controls are hidden: a small position bar instead of the full overlay.
            if (seekFlash > 0 && !controlsVisible && duration > 0) {
                Column(
                    Modifier.align(Alignment.BottomCenter).fillMaxWidth().safeDrawingPadding().padding(horizontal = 32.dp, vertical = 16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text("${clockMs(position)} / ${clockMs(duration)}", color = Color.White, style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(8.dp))
                    ProgressBar(progress = { position.toFloat() / duration }, modifier = Modifier.fillMaxWidth(), color = playerAccent, trackColor = Color.White.copy(alpha = 0.3f))
                }
            }
            skipBubble?.let { (back, secs) ->
                Text(
                    if (back) "−$secs s" else "+$secs s", color = Color.White, style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.align(if (back) Alignment.CenterStart else Alignment.CenterEnd).padding(horizontal = 48.dp)
                        .clip(CircleShape).background(Color.Black.copy(alpha = 0.55f)).border(2.dp, playerAccent, CircleShape)
                        .padding(horizontal = 20.dp, vertical = 12.dp),
                )
            }
            swipe?.let { SwipeFeedbackBubble(it, Modifier.align(BiasAlignment(0f, -0.4f))) }
            if (speedBeforeHold != null) {
                Row(
                    Modifier.align(Alignment.TopCenter).safeDrawingPadding().padding(top = 24.dp)
                        .clip(CircleShape).background(Color.Black.copy(alpha = 0.6f)).padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Filled.FastForward, null, tint = playerAccent, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("2×", color = Color.White, style = MaterialTheme.typography.titleMedium)
                }
            }
            if (menu != Menu.NONE) PlayerPanel(c, menu, isTv, phone, onPip.takeIf { pipSupported && !isTv }) { menu = it; interaction++ }
            c.toast?.let {
                Text(
                    it, color = Color.White,
                    modifier = Modifier.align(Alignment.TopCenter).safeDrawingPadding().padding(top = 64.dp)
                        .clip(CircleShape).background(Color.Black.copy(alpha = 0.75f)).padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
        }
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

internal fun speedLabel(s: Float) = (if (s % 1f == 0f) "%.0f".format(s) else "%s".format(s)) + "×"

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
        // TV: 3dp like the rest of the app's focus ring, so it reads from the sofa.
        .border(width = if (dev.arrhub.tv.LocalIsTv.current) 3.dp else 2.dp, color = if (focused) Color.White else Color.Transparent, shape = shape)
}
