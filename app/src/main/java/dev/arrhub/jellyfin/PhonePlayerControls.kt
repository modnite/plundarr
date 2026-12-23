package dev.arrhub.jellyfin

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.SliderDefaults
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.arrhub.ui.Glyph
import dev.arrhub.ui.SlimText
import kotlinx.coroutines.delay
import java.text.DateFormat
import java.util.Date

/**
 * Touch-first player controls for phones:
 * - on top: back and the title, then cast and the ⋯ button that opens Options;
 * - in the middle, where thumbs reach: back, play/pause, forward;
 * - at the bottom: position, seek bar and time left on one line, then "Audio & subtitles", "Next" and the clock.
 * Everything set once and left alone (speed, auto skip, brightness, download, picture in picture, watch
 * together) is in Options, and what is on shows in the line under the title.
 */
@Composable
internal fun PhonePlayerControls(
    c: PlayerController, position: Long, duration: Long, dragging: Float?,
    onDrag: (Float) -> Unit, onDragEnd: () -> Unit, onBack: () -> Unit,
    onMenu: (Menu) -> Unit, onInteract: () -> Unit,
    playFocus: FocusRequester, onFocusState: (Boolean) -> Unit,
) {
    Column(
        Modifier.fillMaxSize().onFocusChanged { onFocusState(it.hasFocus) }
            .windowInsetsPadding(WindowInsets.safeDrawing.union(WindowInsets(28.dp, 16.dp, 28.dp, 16.dp))),
        verticalArrangement = Arrangement.SpaceBetween,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            RoundGlyph(Glyph.Back, "Back", onClick = onBack)
            Box(Modifier.weight(1f)) {
                Column(
                    Modifier.clip(RoundedCornerShape(10.dp)).background(Backing).padding(horizontal = 12.dp, vertical = 5.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    SlimText(c.title(), 15.sp, FontWeight.SemiBold, OnPicture)
                    playingLine(c)?.let { SlimText(it, 12.sp, FontWeight.Medium, Color(0xFFC9CBD6)) }
                }
            }
            if (c.castAvailable) RoundGlyph(Glyph.Cast, if (c.casting) "Casting" else "Cast to", tint = if (c.casting) playerAccent else OnPicture) { onMenu(Menu.CAST) }
            RoundGlyph(Glyph.MoreHorizontal, "Options") { onMenu(Menu.OPTIONS) }
        }

        Row(Modifier.align(Alignment.CenterHorizontally), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(40.dp)) {
            SkipButton("\u2212${c.skipBackMs / 1000}", "Back ${c.skipBackMs / 1000} seconds") { c.skipBack(); onInteract() }
            Box(
                Modifier.size(72.dp).focusRequester(playFocus).focusRing().clip(CircleShape).background(OnPicture).clickable { c.togglePlay(); onInteract() },
                contentAlignment = Alignment.Center,
            ) {
                if (c.loading) androidx.compose.material3.CircularProgressIndicator(Modifier.size(64.dp), color = Color(0xFF0B0B10), strokeWidth = 3.dp)
                Icon(if (c.isPlaying) Glyph.Pause else Glyph.Play, if (c.isPlaying) "Pause" else "Play", Modifier.size(30.dp), tint = Color(0xFF0B0B10))
            }
            SkipButton("+${c.skipForwardMs / 1000}", "Forward ${c.skipForwardMs / 1000} seconds") { c.skipForward(); onInteract() }
        }

        val fraction = dragging ?: if (duration > 0) (position.toFloat() / duration).coerceIn(0f, 1f) else 0f
        val shown = (fraction * duration).toLong()
        val remaining = (duration - shown).coerceAtLeast(0)
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Backing).padding(horizontal = 14.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                SlimText(clockMs(shown), 13.sp, FontWeight.SemiBold, if (dragging != null) playerAccent else OnPicture)
                PlainSlider(
                    value = fraction, onValueChange = onDrag, onValueChangeFinished = onDragEnd, enabled = duration > 0,
                    // Keyboard / D-pad on a phone: Left/Right skip back / forward.
                    modifier = Modifier.weight(1f).height(32.dp).focusRing(RoundedCornerShape(12.dp))
                        .onPreviewKeyEvent { e ->
                            if (e.type != KeyEventType.KeyDown) false
                            else when (e.key) {
                                Key.DirectionLeft -> { c.skipBack(); onInteract(); true }
                                Key.DirectionRight -> { c.skipForward(); onInteract(); true }
                                else -> false
                            }
                        },
                    colors = SliderDefaults.colors(thumbColor = OnPicture, activeTrackColor = playerAccent, inactiveTrackColor = Color.White.copy(alpha = 0.3f)),
                    thumbSize = 14.dp, trackHeight = 4.dp,
                )
                SlimText("\u2212${clockMs(remaining)}", 13.sp, FontWeight.SemiBold, OnPicture)
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                GlyphPill("Audio & subtitles", Glyph.Subs) { onMenu(Menu.TRACKS) }
                if (c.hasNext && c.prompt !is SkipPrompt.UpNext) GlyphPill("Next", Glyph.NextTrack) { c.nextEpisode(); onInteract() }
                Spacer(Modifier.weight(1f))
                Box(Modifier.clip(RoundedCornerShape(10.dp)).background(Backing).padding(horizontal = 12.dp, vertical = 8.dp)) {
                    SlimText(clockLine(remaining, c.speed), 13.sp, FontWeight.SemiBold, OnPicture)
                }
            }
        }
    }
}

/** "S02E03 Night Mooring · 1.25× · Auto skip": what is playing, and what is switched on for it. */
@Composable
internal fun playingLine(c: PlayerController): String? = listOfNotNull(
    c.subtitleLine(), speedLabel(c.speed).takeIf { c.speed != 1f }, "Auto skip".takeIf { c.autoSkipping }, "Together".takeIf { c.sync.inGroup },
).joinToString(" · ").ifBlank { null }

/** "10:16 PM · Ends at 10:36 PM", at the speed it is playing. */
@Composable
internal fun clockLine(remainingMs: Long, speed: Float): String {
    val now by produceState(System.currentTimeMillis()) { while (true) { value = System.currentTimeMillis(); delay(15_000) } }
    val time = remember { DateFormat.getTimeInstance(DateFormat.SHORT) }
    return time.format(Date(now)) + " · Ends at " + time.format(Date(System.currentTimeMillis() + (remainingMs / speed.coerceAtLeast(0.1f)).toLong()))
}

/** The dark backing every control sits on, so it reads on bright and dark pictures alike. */
internal val Backing = Color(0x990B0B10)
internal val OnPicture = Color(0xFFF4F4F6)

/** A pill with a glyph, for the bottom row. */
@Composable
private fun GlyphPill(label: String, icon: ImageVector, onClick: () -> Unit) {
    Row(
        Modifier.height(44.dp).focusRing(CircleShape).clip(CircleShape).background(Backing).clickable(onClick = onClick).padding(start = 14.dp, end = 16.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(icon, null, Modifier.size(20.dp), tint = OnPicture)
        SlimText(label, 14.sp, FontWeight.SemiBold, OnPicture)
    }
}

/** The skip buttons: a dark circle with the seconds, e.g. "\u221210" and "+30". */
@Composable
private fun SkipButton(text: String, label: String, onClick: () -> Unit) {
    Box(
        Modifier.size(56.dp).focusRing().clip(CircleShape).background(Backing).clickable(onClickLabel = label, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { SlimText(text, 16.sp, FontWeight.Bold, OnPicture) }
}

@Composable
private fun RoundGlyph(icon: ImageVector, label: String, tint: Color = OnPicture, onClick: () -> Unit) {
    Box(
        Modifier.size(44.dp).focusRing().clip(CircleShape).background(Backing).clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { Icon(icon, label, Modifier.size(22.dp), tint = tint) }
}
