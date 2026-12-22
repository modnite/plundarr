package dev.arrhub.jellyfin

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import java.text.DateFormat
import java.util.Date

/**
 * TV-first player controls (remote / D-pad). Everything sits in one bottom panel:
 * title, a seek bar, and a row of round buttons. Focus starts on play/pause; Up reaches the seek bar,
 * where Left/Right scrub (faster the longer the key is held) and the jump happens on Centre or after
 * a short pause. Focused elements fill white, so the highlight is obvious from the sofa.
 */
@Composable
internal fun TvPlayerControls(
    c: PlayerController, position: Long, duration: Long,
    onMenu: (Menu) -> Unit, onInteract: () -> Unit, playFocus: FocusRequester, onFocusState: (Boolean) -> Unit,
) {
    val white = Color.White
    val seekFocus = remember { FocusRequester() }
    Box(
        Modifier.fillMaxSize().onFocusChanged { onFocusState(it.hasFocus) }.background(
            Brush.verticalGradient(0f to Color.Black.copy(alpha = 0.45f), 0.22f to Color.Transparent, 0.5f to Color.Transparent, 1f to Color.Black.copy(alpha = 0.88f))
        ),
    ) {
        // Top right: wall clock, handy on a TV.
        val now by produceState(System.currentTimeMillis()) { while (true) { value = System.currentTimeMillis(); delay(15_000) } }
        Text(
            DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(now)),
            Modifier.align(Alignment.TopEnd).padding(top = 28.dp, end = 48.dp),
            color = white.copy(alpha = 0.9f), style = MaterialTheme.typography.titleMedium,
        )

        Column(Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(horizontal = 48.dp).padding(bottom = 28.dp)) {
            c.subtitleLine()?.let {
                Text(it, color = white.copy(alpha = 0.75f), style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Text(c.title(), color = white, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(14.dp))

            TvSeekBar(c, position, duration, onInteract, Modifier.focusRequester(seekFocus).focusProperties { down = playFocus })
            Spacer(Modifier.height(18.dp))

            val upMod = Modifier.focusProperties { up = seekFocus }
            Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                RoundButton(if (c.isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow, if (c.isPlaying) "Pause" else "Play", upMod.focusRequester(playFocus), big = true) {
                    c.togglePlay(); onInteract()
                }
                RoundButton(skipIcon(back = true, c.skipBackMs), "Back ${c.skipBackMs / 1000} s", upMod) { c.skipBack(); onInteract() }
                RoundButton(skipIcon(back = false, c.skipForwardMs), "Forward ${c.skipForwardMs / 1000} s", upMod) { c.skipForward(); onInteract() }
                if (c.hasNext) RoundButton(Icons.Filled.SkipNext, "Next episode", upMod) { c.nextEpisode(); onInteract() }
                Spacer(Modifier.width(18.dp))
                RoundButton(Icons.Filled.Subtitles, "Subtitles", upMod) { onMenu(Menu.SUBTITLES) }
                RoundButton(Icons.Filled.Audiotrack, "Audio", upMod) { onMenu(Menu.AUDIO) }
                RoundButton(Icons.Filled.Speed, if (c.speed == 1f) "Speed" else "Speed ${c.speed}×", upMod) { onMenu(Menu.SPEED) }
                if (c.item?.isEpisode == true) RoundButton(Icons.Filled.DoubleArrow, if (c.autoSkip) "Auto skip on" else "Auto skip", upMod, tint = if (c.autoSkip) playerAccent else null) { c.toggleAutoSkip(); onInteract() }
                RoundButton(Icons.Filled.Groups, "Together", upMod, tint = if (c.sync.inGroup) playerAccent else null) { onMenu(Menu.TOGETHER) }
            }
        }
    }
}

/** Round icon button: translucent at rest, white with a dark icon when focused, label shown under it while focused. */
@Composable
private fun RoundButton(
    icon: ImageVector, label: String, modifier: Modifier = Modifier, big: Boolean = false, tint: Color? = null, onClick: () -> Unit,
) {
    val src = remember { MutableInteractionSource() }
    var focused by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(if (focused) 1.1f else 1f, label = "btn")
    val size = if (big) 64.dp else 52.dp
    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.width(if (big) 88.dp else 76.dp)) {
        Box(
            modifier.size(size).scale(scale).clip(CircleShape)
                .background(if (focused) Color.White else Color(0x990B0B10))
                .onFocusChanged { focused = it.isFocused }
                .clickable(src, indication = null, onClick = onClick),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, label, Modifier.size(if (big) 38.dp else 30.dp), tint = if (focused) Color(0xFF101014) else (tint ?: Color.White))
        }
        Spacer(Modifier.height(8.dp))
        // Label space is always reserved so the row doesn't jump as focus moves.
        Text(
            label, color = if (focused) Color.White else Color.Transparent,
            style = MaterialTheme.typography.labelMedium, maxLines = 1, softWrap = false,
        )
    }
}

/**
 * Seek bar for the remote. Thin at rest; focused, it thickens, shows a white knob and the target time.
 * Left/Right move a target (10 s steps, growing while held); Centre or a 700 ms pause jumps there.
 */
@Composable
private fun TvSeekBar(c: PlayerController, position: Long, duration: Long, onInteract: () -> Unit, focusMod: Modifier = Modifier) {
    val src = remember { MutableInteractionSource() }
    val focused by src.collectIsFocusedAsState()
    var target by remember { mutableStateOf<Long?>(null) }
    var keyTick by remember { mutableIntStateOf(0) }
    LaunchedEffect(keyTick) {
        if (target != null) { delay(700); target?.let { c.seekTo(it) }; target = null }
    }
    LaunchedEffect(focused) { if (!focused) target?.let { c.seekTo(it); target = null } }

    val shown = target ?: position
    val fraction = if (duration > 0) (shown.toFloat() / duration).coerceIn(0f, 1f) else 0f
    val played = if (duration > 0) (position.toFloat() / duration).coerceIn(0f, 1f) else 0f
    val barH by animateDpAsState(if (focused) 10.dp else 5.dp, label = "bar")
    var widthPx by remember { mutableIntStateOf(0) }
    val density = LocalDensity.current

    Column {
        Box(
            Modifier.fillMaxWidth().height(30.dp)
                .onSizeChanged { widthPx = it.width }
                .onPreviewKeyEvent { e ->
                    if (duration <= 0) return@onPreviewKeyEvent false
                    val dir = when (e.key) { Key.DirectionLeft -> -1; Key.DirectionRight -> 1; else -> 0 }
                    val center = e.key == Key.DirectionCenter || e.key == Key.Enter || e.key == Key.NumPadEnter
                    when {
                        dir != 0 && e.type == KeyEventType.KeyDown -> {
                            val held = e.nativeKeyEvent.repeatCount
                            val step = when { held > 30 -> 120_000L; held > 12 -> 60_000L; held > 4 -> 30_000L; else -> 10_000L }
                            target = ((target ?: position) + dir * step).coerceIn(0, duration)
                            keyTick++; onInteract(); true
                        }
                        center && e.type == KeyEventType.KeyUp -> {
                            val t = target
                            if (t != null) { c.seekTo(t); target = null } else c.togglePlay()
                            onInteract(); true
                        }
                        center -> true
                        else -> false
                    }
                }
                .then(focusMod)
                .focusable(interactionSource = src),
            contentAlignment = Alignment.CenterStart,
        ) {
            // Track, played part, and (while scrubbing) the target.
            Box(Modifier.fillMaxWidth().height(barH).clip(CircleShape).background(Color.White.copy(alpha = 0.28f))) {
                Box(Modifier.fillMaxWidth(played).fillMaxHeight().background(if (focused) Color.White else playerAccent))
                if (target != null) Box(Modifier.fillMaxWidth(fraction).fillMaxHeight().background(playerAccent.copy(alpha = 0.85f)))
            }
            if (focused && widthPx > 0) {
                val knob = 22.dp
                val x = with(density) { (fraction * widthPx).toDp() } - knob / 2
                Box(
                    Modifier.offset(x = x.coerceAtLeast(0.dp)).size(knob).clip(CircleShape).background(Color.White)
                        .border(3.dp, playerAccent, CircleShape),
                )
            }
        }
        Row(Modifier.fillMaxWidth()) {
            Text(
                clock(shown * TICKS_PER_MS) + if (target != null) "  ·  Centre to jump" else "",
                color = if (target != null) playerAccent else Color.White.copy(alpha = 0.85f),
                style = MaterialTheme.typography.labelLarge,
            )
            Spacer(Modifier.weight(1f))
            val remaining = (duration - shown).coerceAtLeast(0)
            val ends = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(System.currentTimeMillis() + remaining))
            Text(
                "-${clock(remaining * TICKS_PER_MS)}  ·  Ends at $ends",
                color = Color.White.copy(alpha = 0.85f), style = MaterialTheme.typography.labelLarge,
            )
        }
    }
}
