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
import androidx.compose.ui.unit.sp
import androidx.compose.ui.draw.drawBehind
import dev.arrhub.ui.Glyph
import dev.arrhub.ui.SlimText
import kotlinx.coroutines.delay

/**
 * TV-first player controls (remote / D-pad): one dark panel at the bottom with the title and the clock, the seek
 * bar, then back, play/pause and forward on the left and Audio & subtitles, Options and Next episode on the right.
 * Focus starts on play/pause; Up reaches the seek bar, where Left/Right scrub (faster the longer the key is
 * held) and the jump happens on Centre or after a short pause. A white ring marks where the remote is.
 */
@Composable
internal fun TvPlayerControls(
    c: PlayerController, position: Long, duration: Long,
    onMenu: (Menu) -> Unit, onInteract: () -> Unit, playFocus: FocusRequester,
    menuFocus: Map<Menu, FocusRequester>, onFocusState: (Boolean) -> Unit,
) {
    val seekFocus = remember { FocusRequester() }
    Box(Modifier.fillMaxSize().onFocusChanged { onFocusState(it.hasFocus) }) {
        Column(
            Modifier.align(Alignment.BottomCenter).padding(start = 48.dp, end = 48.dp, bottom = 33.dp).fillMaxWidth().height(156.dp)
                .background(Color(0xD90B0B10), RoundedCornerShape(18.dp)).padding(start = 24.dp, end = 24.dp, top = 19.5.dp),
        ) {
            Row(Modifier.height(30.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.5.dp)) {
                Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.5.dp)) {
                    SlimText(c.title(), 21.sp, FontWeight.Bold, OnPicture, Modifier.weight(1f, fill = false))
                    playingLine(c)?.let { SlimText(it, 12.75.sp, FontWeight.Medium, Color(0xFFC9CBD6)) }
                }
                SlimText(clockLine((duration - position).coerceAtLeast(0), c.speed), 12.75.sp, FontWeight.SemiBold, OnPicture)
            }
            TvSeekBar(c, position, duration, onInteract, Modifier.focusRequester(seekFocus).focusProperties { down = playFocus })
            val up = Modifier.focusProperties { this.up = seekFocus }
            Row(Modifier.fillMaxWidth().padding(top = 7.5.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                TvRound("Back ${c.skipBackMs / 1000} seconds", up, text = "\u2212${c.skipBackMs / 1000}") { c.skipBack(); onInteract() }
                TvRound(if (c.isPlaying) "Pause" else "Play", up.focusRequester(playFocus), icon = if (c.isPlaying) Glyph.Pause else Glyph.Play) { c.togglePlay(); onInteract() }
                TvRound("Forward ${c.skipForwardMs / 1000} seconds", up, text = "+${c.skipForwardMs / 1000}") { c.skipForward(); onInteract() }
                Spacer(Modifier.weight(1f))
                TvPill("Audio & subtitles", Glyph.Subs, up.focusRequester(menuFocus.getValue(Menu.TRACKS))) { onMenu(Menu.TRACKS) }
                TvPill("Options", Glyph.Settings, up.focusRequester(menuFocus.getValue(Menu.OPTIONS))) { onMenu(Menu.OPTIONS) }
                if (c.hasNext) TvPill("Next episode", Glyph.NextTrack, up) { c.nextEpisode(); onInteract() }
            }
        }
    }
}

/** A white ring just outside the round or pill-shaped control that has focus. */
@Composable
private fun Modifier.outerRing(): Modifier {
    var focused by remember { mutableStateOf(false) }
    return onFocusChanged { focused = it.isFocused }.drawBehind {
        if (focused) {
            val w = 2.25.dp.toPx(); val o = 3.dp.toPx() + w / 2
            drawRoundRect(
                Color.White, androidx.compose.ui.geometry.Offset(-o, -o), androidx.compose.ui.geometry.Size(size.width + 2 * o, size.height + 2 * o),
                androidx.compose.ui.geometry.CornerRadius(size.height / 2 + o), style = androidx.compose.ui.graphics.drawscope.Stroke(w),
            )
        }
    }
}

/** Play/pause (white, with a glyph) and the skip buttons (dark, with the seconds). */
@Composable
private fun TvRound(label: String, modifier: Modifier, icon: ImageVector? = null, text: String? = null, onClick: () -> Unit) {
    Box(
        modifier.outerRing().size(45.dp).clip(CircleShape).background(if (icon != null) OnPicture else Color(0xFF0B0B10))
            .clickable(remember { MutableInteractionSource() }, indication = null, onClickLabel = label, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        if (icon != null) Icon(icon, label, Modifier.size(21.dp), tint = Color(0xFF0B0B10))
        else SlimText(text.orEmpty(), 13.5.sp, FontWeight.Bold, OnPicture)
    }
}

@Composable
private fun TvPill(label: String, icon: ImageVector, modifier: Modifier, onClick: () -> Unit) {
    Row(
        modifier.outerRing().height(42.dp).clip(CircleShape).background(Color(0xFF0B0B10))
            .clickable(remember { MutableInteractionSource() }, indication = null, onClick = onClick).padding(horizontal = 16.5.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.5.dp),
    ) {
        Icon(icon, null, Modifier.size(16.5.dp), tint = OnPicture)
        SlimText(label, 13.5.sp, FontWeight.SemiBold, OnPicture)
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
    val barH by animateDpAsState(if (focused) 9.dp else 4.5.dp, label = "bar")
    var widthPx by remember { mutableIntStateOf(0) }
    val density = LocalDensity.current

    Row(Modifier.height(30.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(13.5.dp)) {
        SlimText(clock(shown * TICKS_PER_MS), 12.sp, FontWeight.SemiBold, if (target != null) playerAccent else OnPicture)
        Box(
            Modifier.weight(1f).height(30.dp)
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
            Box(Modifier.fillMaxWidth().height(barH).clip(CircleShape).background(Color.White.copy(alpha = 0.3f))) {
                Box(Modifier.fillMaxWidth(played).fillMaxHeight().background(if (focused) Color.White else playerAccent))
                if (target != null) Box(Modifier.fillMaxWidth(fraction).fillMaxHeight().background(playerAccent.copy(alpha = 0.85f)))
            }
            if (focused && widthPx > 0) {
                val knob = 18.dp
                val x = with(density) { (fraction * widthPx).toDp() } - knob / 2
                Box(
                    Modifier.offset(x = x.coerceAtLeast(0.dp)).size(knob).clip(CircleShape).background(Color.White)
                        .border(3.dp, playerAccent, CircleShape),
                )
            }
        }
        SlimText("\u2212" + clock((duration - shown).coerceAtLeast(0) * TICKS_PER_MS), 12.sp, FontWeight.SemiBold, OnPicture)
    }
}
