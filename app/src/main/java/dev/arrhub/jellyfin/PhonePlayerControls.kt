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
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import java.text.DateFormat
import java.util.Date

/**
 * Touch-first player controls for phones, laid out like a phone player rather than the TV one:
 * - a slim top bar: back, the title, then cast, picture-in-picture and the clock;
 * - play/pause and the skip buttons in the middle of the picture, where thumbs reach them;
 * - a compact bottom strip: position, seek bar and time left on one line, then small pill buttons
 *   for subtitles, audio, speed and watch together, with "Ends at" on the right.
 * Together the top and bottom take about a third of a landscape phone screen, leaving the picture clear.
 */
@Composable
internal fun PhonePlayerControls(
    c: PlayerController, position: Long, duration: Long, dragging: Float?,
    onDrag: (Float) -> Unit, onDragEnd: () -> Unit, onBack: () -> Unit, onPip: () -> Unit,
    onMenu: (Menu) -> Unit, onInteract: () -> Unit,
    pipSupported: Boolean, playFocus: FocusRequester, onFocusState: (Boolean) -> Unit,
    /** Full brightness on/off (the quick toggle); null hides the button. */
    fullBrightness: Boolean? = null, onToggleBrightness: () -> Unit = {},
    /** True while a small menu of the controls is open, so they don't hide under it. */
    onHold: (Boolean) -> Unit = {},
) {
    val white = Color.White
    Box(
        Modifier.fillMaxSize().onFocusChanged { onFocusState(it.hasFocus) }.background(
            Brush.verticalGradient(
                0f to Color.Black.copy(alpha = 0.6f), 0.22f to Color.Black.copy(alpha = 0.18f),
                0.7f to Color.Black.copy(alpha = 0.18f), 1f to Color.Black.copy(alpha = 0.8f),
            )
        ),
    ) {
        // Top: back and title on the left; cast, picture-in-picture and the clock on the right.
        Row(
            Modifier.align(Alignment.TopCenter).fillMaxWidth().safeDrawingPadding().padding(horizontal = 4.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // Mockup XPlayer: every control sits on its own dark backing, so it reads on any picture.
            BareIcon(dev.arrhub.ui.Glyph.Back, "Back", onClick = onBack)
            Column(
                Modifier.padding(start = 10.dp, end = 8.dp).weight(1f, fill = false).clip(RoundedCornerShape(10.dp))
                    .background(Backing).padding(horizontal = 12.dp, vertical = 5.dp),
            ) {
                Text(
                    c.title(), color = white, style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                c.subtitleLine()?.let {
                    Text(it, color = white.copy(alpha = 0.7f), style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            Spacer(Modifier.weight(1f))
            if (fullBrightness != null) BareIcon(
                if (fullBrightness) Icons.Filled.BrightnessHigh else Icons.Filled.BrightnessMedium,
                if (fullBrightness) "Full brightness on" else "Full brightness off",
                tint = if (fullBrightness) playerAccent else Color.White, onClick = onToggleBrightness,
            )
            // Save it to the phone while watching (same button as in the library). Once the download finishes,
            // playback carries on from the copy on the phone; a download that is playing shows as saved.
            val jf = c.item
            val client = c.jellyfin
            if (jf != null && client != null && !c.casting) {
                Spacer(Modifier.width(8.dp))
                if (c.local) BareIcon(dev.arrhub.ui.Glyph.Downloaded, "Playing the download", tint = playerAccent) {
                    c.toast = "Playing the copy saved on this phone"
                } else Box(Modifier.size(44.dp).clip(CircleShape).background(Backing), contentAlignment = Alignment.Center) {
                    CompositionLocalProvider(androidx.compose.material3.LocalContentColor provides Color.White) {
                        DownloadButton(client, jf, size = 44.dp, plain = true, onOpenChange = onHold)
                    }
                }
            }
            if (c.castAvailable) Pill("Cast", Modifier.padding(start = 8.dp), tint = if (c.casting) playerAccent else null) { onMenu(Menu.CAST) }
            if (pipSupported) Pill("PiP", Modifier.padding(start = 8.dp)) { onPip() }
            val now by produceState(System.currentTimeMillis()) { while (true) { value = System.currentTimeMillis(); delay(15_000) } }
            Text(
                DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(now)),
                Modifier.padding(start = 8.dp, end = 8.dp).clip(RoundedCornerShape(10.dp)).background(Backing).padding(horizontal = 10.dp, vertical = 6.dp),
                color = white.copy(alpha = 0.85f), style = MaterialTheme.typography.labelLarge, maxLines = 1, softWrap = false,
            )
        }

        // Middle: back, play/pause, forward (and next episode when there is one).
        Row(
            Modifier.align(Alignment.Center),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(28.dp),
        ) {
            SkipButton("\u2212${c.skipBackMs / 1000}", "Back ${c.skipBackMs / 1000} s") { c.skipBack(); onInteract() }
            CenterButton(
                if (c.isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow, if (c.isPlaying) "Pause" else "Play",
                72.dp, 40.dp, Modifier.focusRequester(playFocus), filled = true,
            ) { c.togglePlay(); onInteract() }
            SkipButton("+${c.skipForwardMs / 1000}", "Forward ${c.skipForwardMs / 1000} s") { c.skipForward(); onInteract() }
        }
        if (c.hasNext && c.prompt !is SkipPrompt.UpNext) {
            // Kept apart from the transport so it is not hit by accident.
            Pill("Next", Modifier.align(Alignment.CenterEnd).safeDrawingPadding().padding(end = 16.dp)) { c.nextEpisode(); onInteract() }
        }

        // Bottom: seek line, then the menu pills and "Ends at".
        Column(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().safeDrawingPadding().padding(start = 16.dp, end = 16.dp, bottom = 6.dp),
        ) {
            val fraction = dragging ?: if (duration > 0) (position.toFloat() / duration).coerceIn(0f, 1f) else 0f
            val shown = (fraction * duration).toLong()
            val remaining = (duration - shown).coerceAtLeast(0)
            Row(
                Modifier.padding(bottom = 8.dp).clip(RoundedCornerShape(12.dp)).background(Backing).padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    clockMs(shown), color = if (dragging != null) playerAccent else white.copy(alpha = 0.9f),
                    style = MaterialTheme.typography.labelMedium, maxLines = 1, softWrap = false,
                )
                PlainSlider(
                    value = fraction, onValueChange = onDrag, onValueChangeFinished = onDragEnd, enabled = duration > 0,
                    // Keyboard / D-pad on a phone: Left/Right skip back / forward.
                    modifier = Modifier.weight(1f).padding(horizontal = 10.dp).height(32.dp).focusRing(RoundedCornerShape(12.dp))
                        .onPreviewKeyEvent { e ->
                            if (e.type != KeyEventType.KeyDown) false
                            else when (e.key) {
                                Key.DirectionLeft -> { c.skipBack(); onInteract(); true }
                                Key.DirectionRight -> { c.skipForward(); onInteract(); true }
                                else -> false
                            }
                        },
                    colors = SliderDefaults.colors(thumbColor = white, activeTrackColor = playerAccent, inactiveTrackColor = white.copy(alpha = 0.28f)),
                    thumbSize = 14.dp, trackHeight = 4.dp,
                )
                Text(
                    "-${clockMs(remaining)}", color = white.copy(alpha = 0.9f),
                    style = MaterialTheme.typography.labelMedium, maxLines = 1, softWrap = false,
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Row(
                    Modifier.weight(1f).horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically,
                ) {
                    Pill("Subtitles") { onMenu(Menu.SUBTITLES) }
                    Pill("Audio") { onMenu(Menu.AUDIO) }
                    Pill(if (c.speed == 1f) "Speed" else speedLabel(c.speed)) { onMenu(Menu.SPEED) }
                    if (c.item?.isEpisode == true) Pill("Auto skip", tint = if (c.autoSkip) playerAccent else null) { c.toggleAutoSkip(); onInteract() }
                    if (!c.local) Pill("Together", tint = if (c.sync.inGroup) playerAccent else null) { onMenu(Menu.TOGETHER) }
                }
                val ends = DateFormat.getTimeInstance(DateFormat.SHORT)
                    .format(Date(System.currentTimeMillis() + (remaining / c.speed.coerceAtLeast(0.1f)).toLong()))
                Text(
                    "Ends at $ends", Modifier.padding(start = 8.dp).clip(RoundedCornerShape(10.dp)).background(Backing).padding(horizontal = 10.dp, vertical = 6.dp),
                    color = white.copy(alpha = 0.85f),
                    style = MaterialTheme.typography.labelMedium, maxLines = 1, softWrap = false,
                )
            }
        }
    }
}

/** Round transport button for the middle of the picture. The icon carries the meaning; no label. */
@Composable
private fun CenterButton(
    icon: ImageVector, label: String, size: Dp, iconSize: Dp, modifier: Modifier = Modifier, filled: Boolean = false, onClick: () -> Unit,
) {
    Box(
        modifier.size(size).focusRing().clip(CircleShape)
            .background(if (filled) Color.White.copy(alpha = 0.92f) else Color.Black.copy(alpha = 0.35f))
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, label, Modifier.size(iconSize), tint = if (filled) Color(0xFF101014) else Color.White)
    }
}

/** The dark backing every control sits on (mockup XPlayer), so it reads on bright and dark pictures alike. */
private val Backing = Color(0xD90B0B10)

/** Small text pill, for the menus along the bottom and Cast, PiP and Next. [tint] colours the label (on). */
@Composable
private fun Pill(label: String, modifier: Modifier = Modifier, tint: Color? = null, onClick: () -> Unit) {
    Box(
        modifier.height(36.dp).focusRing(CircleShape).clip(CircleShape).background(Backing)
            .clickable(onClick = onClick).padding(horizontal = 14.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = tint ?: Color.White, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold, maxLines = 1, softWrap = false)
    }
}

/** The skip buttons: a dark circle with the seconds, e.g. "\u221210" and "+30". */
@Composable
private fun SkipButton(text: String, label: String, onClick: () -> Unit) {
    Box(
        Modifier.size(56.dp).focusRing().clip(CircleShape).background(Backing)
            .clickable(onClickLabel = label, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { Text(text, color = Color.White, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, maxLines = 1, softWrap = false) }
}

/** Round icon button on a dark backing, for back and full brightness in the top bar. */
@Composable
private fun BareIcon(icon: ImageVector, label: String, tint: Color = Color.White, onClick: () -> Unit) {
    Box(
        Modifier.size(44.dp).focusRing().clip(CircleShape).background(Backing).clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { Icon(icon, label, Modifier.size(22.dp), tint = tint) }
}
