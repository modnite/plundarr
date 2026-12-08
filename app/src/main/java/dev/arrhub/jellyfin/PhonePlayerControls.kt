package dev.arrhub.jellyfin

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import java.text.DateFormat
import java.util.Date

/**
 * Touch-first player controls for phones and tablets, styled like the TV controls: a top bar with back,
 * cast, picture-in-picture and the clock, and one bottom panel with the title, a draggable seek bar,
 * "Ends at" and a row of round labelled buttons. On narrow (portrait) screens the buttons split into two rows.
 */
@Composable
internal fun PhonePlayerControls(
    c: PlayerController, position: Long, duration: Long, dragging: Float?,
    onDrag: (Float) -> Unit, onDragEnd: () -> Unit, onBack: () -> Unit, onPip: () -> Unit,
    onMenu: (Menu) -> Unit, onInteract: () -> Unit,
    pipSupported: Boolean, playFocus: FocusRequester, onFocusState: (Boolean) -> Unit,
) {
    val white = Color.White
    Box(
        Modifier.fillMaxSize().onFocusChanged { onFocusState(it.hasFocus) }.background(
            Brush.verticalGradient(0f to Color.Black.copy(alpha = 0.55f), 0.2f to Color.Transparent, 0.45f to Color.Transparent, 1f to Color.Black.copy(alpha = 0.88f))
        ),
    ) {
        // Top: back on the left; cast, picture-in-picture and the clock on the right.
        Row(
            Modifier.align(Alignment.TopCenter).fillMaxWidth().safeDrawingPadding().padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            SmallRound(Icons.AutoMirrored.Filled.ArrowBack, "Back", onBack)
            Spacer(Modifier.weight(1f))
            if (c.castAvailable) Box(Modifier.size(44.dp).clip(CircleShape).background(white.copy(alpha = 0.14f)), contentAlignment = Alignment.Center) {
                CastButton(Modifier.size(44.dp), connected = c.casting)
            }
            if (pipSupported) SmallRound(Icons.Filled.PictureInPictureAlt, "Picture in picture", onPip)
            val now by produceState(System.currentTimeMillis()) { while (true) { value = System.currentTimeMillis(); delay(15_000) } }
            Text(
                DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(now)),
                Modifier.padding(start = 4.dp), color = white.copy(alpha = 0.9f), style = MaterialTheme.typography.titleSmall, maxLines = 1, softWrap = false,
            )
        }

        // Bottom panel: title, seek bar, times, buttons.
        BoxWithConstraints(Modifier.align(Alignment.BottomCenter).fillMaxWidth().safeDrawingPadding()) {
            val narrow = maxWidth < 600.dp
            Column(Modifier.fillMaxWidth().padding(horizontal = if (narrow) 16.dp else 28.dp).padding(bottom = 12.dp)) {
                c.subtitleLine()?.let {
                    Text(it, color = white.copy(alpha = 0.75f), style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Text(
                    c.title(), color = white, style = if (narrow) MaterialTheme.typography.titleMedium else MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(4.dp))

                val fraction = dragging ?: if (duration > 0) (position.toFloat() / duration).coerceIn(0f, 1f) else 0f
                val shown = (fraction * duration).toLong()
                PlainSlider(
                    value = fraction, onValueChange = onDrag, onValueChangeFinished = onDragEnd, enabled = duration > 0,
                    // Keyboard / D-pad on a phone: Left/Right skip back 10 s / forward 30 s.
                    modifier = Modifier.fillMaxWidth().focusRing(RoundedCornerShape(12.dp)).onPreviewKeyEvent { e ->
                        if (e.type != KeyEventType.KeyDown) false
                        else when (e.key) {
                            Key.DirectionLeft -> { c.skipBack(); onInteract(); true }
                            Key.DirectionRight -> { c.skipForward(); onInteract(); true }
                            else -> false
                        }
                    },
                    colors = SliderDefaults.colors(thumbColor = white, activeTrackColor = JellyfinAccent, inactiveTrackColor = white.copy(alpha = 0.28f)),
                )
                Row(Modifier.fillMaxWidth()) {
                    Text(
                        clockMs(shown), color = if (dragging != null) JellyfinAccent else white.copy(alpha = 0.85f),
                        style = MaterialTheme.typography.labelLarge, maxLines = 1, softWrap = false,
                    )
                    Spacer(Modifier.weight(1f))
                    val remaining = (duration - shown).coerceAtLeast(0)
                    val ends = DateFormat.getTimeInstance(DateFormat.SHORT)
                        .format(Date(System.currentTimeMillis() + (remaining / c.speed.coerceAtLeast(0.1f)).toLong()))
                    Text(
                        "-${clockMs(remaining)}  ·  Ends at $ends", color = white.copy(alpha = 0.85f),
                        style = MaterialTheme.typography.labelLarge, maxLines = 1, softWrap = false,
                    )
                }
                Spacer(Modifier.height(10.dp))

                val transport: @Composable () -> Unit = {
                    RoundButton(if (c.isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow, if (c.isPlaying) "Pause" else "Play", Modifier.focusRequester(playFocus), big = true) {
                        c.togglePlay(); onInteract()
                    }
                    RoundButton(skipIcon(back = true, c.skipBackMs), "Back ${c.skipBackMs / 1000} s") { c.skipBack(); onInteract() }
                    RoundButton(skipIcon(back = false, c.skipForwardMs), "Fwd ${c.skipForwardMs / 1000} s") { c.skipForward(); onInteract() }
                    if (c.hasNext) RoundButton(Icons.Filled.SkipNext, "Next") { c.nextEpisode(); onInteract() }
                }
                val menus: @Composable () -> Unit = {
                    RoundButton(Icons.Filled.Subtitles, "Subtitles") { onMenu(Menu.SUBTITLES) }
                    RoundButton(Icons.Filled.Audiotrack, "Audio") { onMenu(Menu.AUDIO) }
                    RoundButton(Icons.Filled.Speed, if (c.speed == 1f) "Speed" else speedLabel(c.speed)) { onMenu(Menu.SPEED) }
                    RoundButton(Icons.Filled.Groups, "Together", tint = if (c.sync.inGroup) JellyfinAccent else null) { onMenu(Menu.TOGETHER) }
                }
                if (narrow) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.Bottom) { transport() }
                    Spacer(Modifier.height(6.dp))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.Bottom) { menus() }
                } else {
                    Row(
                        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Bottom,
                    ) {
                        transport()
                        Spacer(Modifier.width(24.dp))
                        menus()
                    }
                }
            }
        }
    }
}

/** Translucent round icon button with its label always shown underneath (touch has no focus to reveal it). */
@Composable
private fun RoundButton(
    icon: ImageVector, label: String, modifier: Modifier = Modifier, big: Boolean = false, tint: Color? = null, onClick: () -> Unit,
) {
    val size = if (big) 60.dp else 48.dp
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = modifier.widthIn(min = if (big) 76.dp else 68.dp).focusRing(RoundedCornerShape(12.dp)).clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick).padding(vertical = 4.dp),
    ) {
        Box(
            Modifier.size(size).clip(CircleShape).background(if (big) Color.White else Color.White.copy(alpha = 0.14f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, label, Modifier.size(if (big) 36.dp else 26.dp), tint = if (big) Color(0xFF101014) else (tint ?: Color.White))
        }
        Spacer(Modifier.height(6.dp))
        Text(label, color = Color.White.copy(alpha = 0.9f), style = MaterialTheme.typography.labelMedium, maxLines = 1, softWrap = false)
    }
}

@Composable
private fun SmallRound(icon: ImageVector, label: String, onClick: () -> Unit) {
    Box(
        Modifier.size(44.dp).focusRing().clip(CircleShape).background(Color.White.copy(alpha = 0.14f)).clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { Icon(icon, label, Modifier.size(24.dp), tint = Color.White) }
}
