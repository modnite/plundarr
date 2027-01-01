package dev.arrhub.jellyfin

import android.graphics.Typeface
import android.view.View
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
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
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.PlayerView
import androidx.media3.ui.SubtitleView
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import dev.arrhub.ui.Glyph
import dev.arrhub.ui.MainButton
import dev.arrhub.ui.SideButton
import dev.arrhub.ui.SlimText
import dev.arrhub.ui.tvFlat
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.coroutineScope

/** What the side panel shows: one per button on the controls, or a page behind one of its rows ([parent] is where Back goes). */
internal enum class Menu(val parent: Menu? = null) {
    NONE, SUBTITLES, ONLINE(SUBTITLES), TIMING(SUBTITLES), AUDIO, SPEED, TOGETHER, DOWNLOAD, CAST, VOLUME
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
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val letters = remember { runCatching { androidx.core.content.res.ResourcesCompat.getFont(ctx, dev.arrhub.R.font.albert_600) }.getOrNull() ?: Typeface.DEFAULT_BOLD }
    var screen by remember { mutableStateOf(androidx.compose.ui.unit.IntSize.Zero) }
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

    // Moving with a remote: where it would play from. It goes there on OK, or by itself after a moment.
    var scrub by remember { mutableStateOf<Long?>(null) }
    var scrubTick by remember { mutableIntStateOf(0) }
    fun playHere() { scrub?.let { c.seekNear(it); position = it; scrub = null; if (!controlsVisible) seekFlash++ } }
    fun scrubBy(by: Long) { if (duration > 0) { scrub = ((scrub ?: position) + by).coerceIn(0, duration); scrubTick++; interaction++ } }
    LaunchedEffect(scrubTick) { if (scrub != null) { delay(1_000); playHere() } }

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
    val skipFocus = remember { FocusRequester() }
    var lastKey by remember { mutableLongStateOf(0L) }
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
    val menuFocus = remember { listOf(Menu.SUBTITLES, Menu.AUDIO, Menu.SPEED, Menu.TOGETHER).associateWith { FocusRequester() } }
    var opener by remember { mutableStateOf(Menu.NONE) }
    LaunchedEffect(controlsVisible, keyMode, menu) {
        if (menu != Menu.NONE) { if (menu in menuFocus) opener = menu; return@LaunchedEffect }
        if (controlsVisible && keyMode) {
            delay(80)
            val back = menuFocus[opener].takeIf { isTv }
            opener = Menu.NONE
            val start = if (isTv && c.prompt is SkipPrompt.Skip) skipFocus else playFocus
            if (back == null || runCatching { back.requestFocus() }.isFailure) if (runCatching { start.requestFocus() }.isFailure) runCatching { playFocus.requestFocus() }
        }
        else if (!controlsVisible) runCatching { rootFocus.requestFocus() }
    }
    // Skip intro comes up under controls nobody is using: the remote is on it. When it goes away, Pause is next.
    LaunchedEffect(prompt is SkipPrompt.Skip) {
        if (prompt is SkipPrompt.Skip && isTv && controlsVisible && menu == Menu.NONE && System.currentTimeMillis() - lastKey > 2_000) { delay(80); runCatching { skipFocus.requestFocus() } }
    }
    LaunchedEffect(prompt == null) { if (prompt == null && isTv && controlsVisible && menu == Menu.NONE && !controlsFocused) runCatching { playFocus.requestFocus() } }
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
            if (scrub != null) { if (e.type == KeyEventType.KeyUp) scrub = null; return true }
            if (e.type == KeyEventType.KeyUp) {
                if (offered is SkipPrompt.UpNext) c.dismissPrompt() else if (controlsVisible && c.error == null) controlsVisible = false else onBack()
            }
            return true
        }
        if (e.type != KeyEventType.KeyDown) return false
        keyMode = true; interaction++; lastKey = System.currentTimeMillis()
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
            val held = e.nativeKeyEvent.repeatCount
            when {
                center && scrub != null -> playHere()
                center -> { c.togglePlay(); controlsVisible = true }
                e.key == Key.DirectionLeft -> scrubBy(-heldStep(held, c.skipBackMs))
                e.key == Key.DirectionRight -> scrubBy(heldStep(held, c.skipForwardMs))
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
        Modifier.fillMaxSize().background(Color.Black).onSizeChanged { screen = it }
            .focusRequester(rootFocus).focusable()
            .onPreviewKeyEvent(::onKey)
            .pointerInput(c) {
            detectTapGestures(
                onTap = { keyMode = false; if (menu != Menu.NONE) menu = Menu.NONE else controlsVisible = !controlsVisible; interaction++ },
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

        val nextCard = promptShown && prompt is SkipPrompt.UpNext
        val moving = scrub != null || (seekFlash > 0 && !controlsVisible)
        // The next episode's card has the picture to itself.
        val controlsUp = controlsVisible && c.error == null && !nextCard
        val beside = if (menu != Menu.NONE && !inPip) panelWidth(isTv) else 0.dp

        if (c.casting) Column(
            Modifier.align(BiasAlignment(0f, -0.35f)).padding(end = beside).padding(horizontal = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Icon(Glyph.Cast, null, Modifier.size(44.dp), tint = OnPicture)
            SlimText("Playing on ${castDeviceName(c.casting) ?: "your TV"}", 25.sp, FontWeight.Medium, OnPicture, Modifier.padding(top = 8.dp), fit = true)
            SlimText("Use these buttons, or the TV’s own remote", 16.sp, FontWeight.Normal, SoftOnPicture, fit = true)
        }

        // Under the subtitles, so that they stay bright.
        if (!inPip) AnimatedVisibility(visible = controlsUp, enter = fadeIn(), exit = fadeOut()) { Box(Modifier.fillMaxSize().background(if (c.item?.isEpisode == true) EpisodeShade else PictureShade)) }

        // Blu-ray picture subtitles, over the video itself.
        val shape = c.exo?.videoSize
        PictureSubtitles(
            c.picture.takeUnless { moving || c.casting }, ((shape?.width ?: 0) * (shape?.pixelWidthHeightRatio ?: 1f)).toInt(), shape?.height ?: 0,
            lift = if (!inPip && controlsUp) (if (isTv) 190.dp else 152.dp) else 0.dp, Modifier.fillMaxSize(),
        )

        // Styled subtitles, over the video itself too.
        val wide = ((shape?.width ?: 0) * (shape?.pixelWidthHeightRatio ?: 1f)).toInt(); val tall = shape?.height ?: 0
        StyledSubtitles(
            c.styled.takeUnless { moving || c.casting }, wide, tall, lift = if (!inPip && controlsUp) (if (isTv) 190.dp else 152.dp) else 0.dp,
            Modifier.fillMaxSize(),
        )
        LaunchedEffect(screen, wide, tall) {
            val fit = if (wide > 0 && tall > 0) minOf(screen.width.toFloat() / wide, screen.height.toFloat() / tall, StyledTrack.TALLEST.toFloat() / tall) else 0f
            c.videoOnScreen = (wide * fit).toInt() to (tall * fit).toInt()
        }

        // Plundarr's own subtitle layer (delay, size and style live here).
        AndroidView(
            modifier = Modifier.fillMaxSize()
                .padding(start = if (isTv) beside else 0.dp, end = if (isTv) 0.dp else beside)
                .padding(bottom = if (inPip) 8.dp else if (moving) (if (isTv) 130.dp else 90.dp) else if (controlsUp) (if (isTv) 190.dp else 152.dp) else 8.dp),
            factory = { ctx -> SubtitleView(ctx) },
            update = { v ->
                v.setCues(if (moving) emptyList() else c.cues)
                // One size, measured by the picture: it doesn't change when the buttons come up and there is less room.
                val picture = minOf(screen.height.toFloat(), screen.width * 9f / 16f)
                v.setFixedTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, picture * (if (isTv) 0.0444f else 0.0556f) * c.subtitleScale * (if (inPip) 1.4f else 1f))
                v.setApplyEmbeddedStyles(false)
                v.setStyle(captionStyle(c.subtitleStyle, letters))
            },
        )

        if (c.loading && c.error == null && !c.casting) CircularProgressIndicator(Modifier.align(Alignment.Center).padding(start = if (isTv) beside else 0.dp, end = if (isTv) 0.dp else beside), color = playerAccent)

        c.error?.let { msg -> if (!inPip) ErrorView(msg, isTv, onAgain = { c.tryAgain() }, onBack = onBack) }

        if (!inPip) {
            AnimatedVisibility(visible = controlsUp, enter = fadeIn(), exit = fadeOut()) {
                // While the remote moves through the video the buttons step aside, but keep their place.
                if (isTv) Box(Modifier.graphicsLayer { alpha = if (scrub != null) 0f else 1f }) { TvPlayerControls(
                    c = c, position = position, duration = duration,
                    onMenu = { menu = it; interaction++ }, onInteract = { interaction++ },
                    onScrub = { dir, held -> scrubBy(dir * heldStep(held, 10_000L)) }, onPlayHere = { if (scrub != null) playHere() else { c.togglePlay(); interaction++ } },
                    playFocus = playFocus, skipFocus = skipFocus, menuFocus = menuFocus, onFocusState = { controlsFocused = it },
                ) } else PhonePlayerControls(
                    c = c, position = position, duration = duration, dragging = dragging,
                    onDrag = { dragging = it; interaction++ },
                    onDragEnd = { dragging?.let { f -> c.seekNear((f * duration).toLong()) }; dragging = null },
                    onBack = { if (menu != Menu.NONE) menu = menu.parent ?: Menu.NONE else onBack() }, panel = menu != Menu.NONE, onStopCasting = { stopCasting(ctx) }, onMenu = { menu = it; interaction++ },
                    extras = phone, onPip = onPip.takeIf { pipSupported },
                    onInteract = { interaction++ },
                    playFocus = playFocus, onFocusState = { controlsFocused = it },
                )
            }
            if (nextCard) Box(Modifier.fillMaxSize().background(NextShade))
            if (promptShown && prompt != null) SkipPromptView(
                prompt, imageUrl = { id -> c.jellyfin?.imageUrl(id, 270) }, tv = isTv, selected = if (keyMode) promptChoice else -1,
                onAccept = { c.acceptPrompt() }, onDismiss = { c.dismissPrompt() },
                modifier = Modifier.align(Alignment.BottomEnd).safeDrawingPadding()
                    .padding(end = if (isTv) 48.dp else 24.dp, bottom = if (nextCard) (if (isTv) 88.dp else 42.dp) else if (isTv) 48.dp else if (controlsUp) 158.dp else 24.dp),
            )
            // Moving with a remote: only the bar and the time, whatever else was up.
            if (moving && duration > 0) MovingView(scrub ?: position, duration, isTv, hint = scrub != null)
            skipBubble?.let { (back, secs) ->
                Said(if (back) "Back $secs s" else "Forward $secs s", Modifier.align(if (back) Alignment.CenterStart else Alignment.CenterEnd).padding(horizontal = 48.dp), if (back) Glyph.Restart else Glyph.Forward)
            }
            swipe?.let { SwipeFeedbackBubble(it, Modifier.align(Alignment.TopCenter).safeDrawingPadding().padding(top = 40.dp)) }
            if (speedBeforeHold != null) Said("Double speed", Modifier.align(Alignment.TopCenter).safeDrawingPadding().padding(top = 24.dp), Glyph.Speed)
            if (menu != Menu.NONE) PlayerPanel(c, menu, isTv) { menu = it; interaction++ }
            c.toast?.let { Said(it, Modifier.align(Alignment.TopCenter).safeDrawingPadding().padding(top = if (isTv) 40.dp else 76.dp)) }
        }
    }

}

/** How far one press of Left or Right goes: [first], and further the longer the key is held. */
private fun heldStep(held: Int, first: Long): Long = when { held > 30 -> 120_000L; held > 12 -> 60_000L; held > 4 -> 30_000L; else -> first }

/** A short message on the picture. */
@Composable
private fun Said(text: String, modifier: Modifier = Modifier, icon: androidx.compose.ui.graphics.vector.ImageVector? = null) = Row(
    modifier.padding(horizontal = 24.dp).clip(RoundedCornerShape(16.dp)).background(PlayerGlass).padding(horizontal = 18.dp, vertical = 13.dp),
    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
) {
    if (icon != null) Icon(icon, null, Modifier.size(20.dp), tint = OnPicture)
    SlimText(text, 16.5.sp, FontWeight.Medium, OnPicture, maxLines = 2)
}

/** Nothing to play: why, and the two ways on. */
@Composable
private fun ErrorView(message: String, tv: Boolean, onAgain: () -> Unit, onBack: () -> Unit) = Box(Modifier.fillMaxSize().background(Color(0x99000000)).safeDrawingPadding()) {
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { delay(60); runCatching { first.requestFocus() } }
    if (!tv) Box(Modifier.padding(start = 24.dp, top = 18.dp)) { WordButton("Back", Glyph.Back, onBack) }
    Column(Modifier.align(Alignment.Center).padding(horizontal = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        dev.arrhub.ui.Parrot(if (" already watching as " in message) dev.arrhub.R.drawable.parrot_full else dev.arrhub.R.drawable.parrot_wontplay, Modifier.padding(bottom = if (tv) 16.dp else 20.dp))
        SlimText("This won’t play right now", if (tv) 32.sp else 27.sp, if (tv) FontWeight.Normal else FontWeight.Medium, OnPicture, fit = true)
        dev.arrhub.ui.Prose(message, Modifier.widthIn(max = if (tv) 640.dp else 500.dp).padding(top = 8.dp, bottom = if (tv) 26.dp else 22.dp), if (tv) 18.sp else 17.sp, SoftOnPicture, androidx.compose.ui.text.style.TextAlign.Center)
        Row(horizontalArrangement = Arrangement.spacedBy(if (tv) 12.dp else 10.dp)) {
            MainButton("Try again", onAgain, Modifier.width(if (tv) 180.dp else 176.dp).focusRequester(first), icon = Glyph.Restart)
            SideButton("Back", onBack, Modifier.width(140.dp), icon = Glyph.Back)
        }
    }
}

@androidx.annotation.OptIn(UnstableApi::class)
private fun captionStyle(style: SubStyle, letters: Typeface): CaptionStyleCompat = when (style) {
    SubStyle.WHITE -> CaptionStyleCompat(
        Color.White.toArgb(), Color.Transparent.toArgb(), Color.Transparent.toArgb(),
        CaptionStyleCompat.EDGE_TYPE_OUTLINE, Color.Black.toArgb(), letters,
    )
    SubStyle.YELLOW -> CaptionStyleCompat(
        Color(0xFFFFE14D).toArgb(), Color.Transparent.toArgb(), Color.Transparent.toArgb(),
        CaptionStyleCompat.EDGE_TYPE_OUTLINE, Color.Black.toArgb(), letters,
    )
    SubStyle.BOXED -> CaptionStyleCompat(
        Color.White.toArgb(), Color.Black.copy(alpha = 0.7f).toArgb(), Color.Transparent.toArgb(),
        CaptionStyleCompat.EDGE_TYPE_NONE, Color.Transparent.toArgb(), letters,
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


/** The flat white highlight of the remote; invisible until the element is focused. */
@Composable
internal fun Modifier.focusRing(shape: androidx.compose.ui.graphics.Shape = CircleShape): Modifier {
    var focused by remember { mutableStateOf(false) }
    return onFocusChanged { focused = it.isFocused }.tvFlat({ focused }, if (shape == CircleShape) 100.dp else 12.dp)
}
