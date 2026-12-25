package dev.arrhub.jellyfin

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
 * - on top: back and the title with when it ends, then cast, picture in picture and download;
 * - in the middle, where thumbs reach: back, play/pause, forward;
 * - at the bottom: position, seek bar and time left on one line, then a button for each thing you can change,
 *   with what it is set to under its name.
 */
@Composable
internal fun PhonePlayerControls(
    c: PlayerController, position: Long, duration: Long, dragging: Float?,
    onDrag: (Float) -> Unit, onDragEnd: () -> Unit, onBack: () -> Unit,
    onMenu: (Menu) -> Unit, onInteract: () -> Unit,
    playFocus: FocusRequester, onFocusState: (Boolean) -> Unit,
    extras: PhoneExtras?, onPip: (() -> Unit)?,
) {
    Column(
        // Darker at the top and bottom, so the words read on any picture without boxes behind them.
        Modifier.background(androidx.compose.ui.graphics.Brush.verticalGradient(0f to Color(0xB3000000), 0.28f to Color(0x33000000), 0.5f to Color(0x33000000), 1f to Color(0xE6000000)))
            .then(Modifier.fillMaxSize().onFocusChanged { onFocusState(it.hasFocus) }
            .windowInsetsPadding(WindowInsets.safeDrawing.union(WindowInsets(28.dp, 16.dp, 28.dp, 12.dp)))),
        verticalArrangement = Arrangement.SpaceBetween,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            RoundGlyph(Glyph.Back, "Back", onClick = onBack)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                SlimText(c.title(), 17.sp, FontWeight.Bold, OnPicture)
                val left = (duration - position).coerceAtLeast(0)
                SlimText(listOfNotNull(playingLine(c), endsLine(left, c.speed)).joinToString(" \u00b7 "), 12.5.sp, FontWeight.SemiBold, OnPicture)
            }
            if (c.castAvailable) RoundGlyph(Glyph.Cast, if (c.casting) "Casting" else "Cast to", tint = if (c.casting) playerAccent else OnPicture) { onMenu(Menu.CAST) }
            if (onPip != null) RoundGlyph(Glyph.Pip, "Picture in picture", onClick = onPip)
            // Save it to the phone while watching. Once it is there, playback carries on from the copy on the phone.
            if (c.item != null && c.jellyfin != null && !c.casting) RoundGlyph(if (c.local) Glyph.Check else Glyph.Download, if (c.local) "Playing the copy saved on this phone" else "Download") {
                if (c.local) c.toast = "Playing the copy saved on this phone" else onMenu(Menu.DOWNLOAD)
            }
        }

        Row(Modifier.align(Alignment.CenterHorizontally), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(40.dp)) {
            SkipButton("\u2212${c.skipBackMs / 1000}", "Back ${c.skipBackMs / 1000} seconds") { c.skipBack(); onInteract() }
            Box(
                Modifier.size(68.dp).focusRequester(playFocus).focusRing().clip(CircleShape).background(OnPicture).clickable { c.togglePlay(); onInteract() },
                contentAlignment = Alignment.Center,
            ) {
                if (c.loading) androidx.compose.material3.CircularProgressIndicator(Modifier.size(60.dp), color = Color(0xFF0B0B10), strokeWidth = 3.dp)
                Icon(if (c.isPlaying) Glyph.Pause else Glyph.Play, if (c.isPlaying) "Pause" else "Play", Modifier.size(30.dp), tint = Color(0xFF0B0B10))
            }
            SkipButton("+${c.skipForwardMs / 1000}", "Forward ${c.skipForwardMs / 1000} seconds") { c.skipForward(); onInteract() }
        }

        val fraction = dragging ?: if (duration > 0) (position.toFloat() / duration).coerceIn(0f, 1f) else 0f
        val shown = (fraction * duration).toLong()
        val remaining = (duration - shown).coerceAtLeast(0)
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                Modifier.fillMaxWidth(),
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
            // What you can change, with what it is set to. All on one line in landscape; upright they scroll sideways.
            val episode = c.item?.isEpisode == true
            val items = buildList<@Composable (Modifier) -> Unit> {
                add { Setting("Subtitles", subtitlesNow(c), Glyph.Subs, it) { onMenu(Menu.SUBTITLES) } }
                add { Setting("Audio", audioNow(c), Glyph.Volume, it) { onMenu(Menu.AUDIO) } }
                add { Setting("Speed", speedLabel(c.speed), Glyph.Speed, it) { onMenu(Menu.SPEED) } }
                if (episode) add { Setting("Auto skip", if (c.autoSkip) "On" else "Off", Glyph.SkipAhead, it) { c.toggleAutoSkip(); onInteract() } }
                if (extras != null) add { Setting("Brightness", if (extras.fullBrightness) "Full" else "Auto", Glyph.Sun, it) { extras.onToggleBrightness(); onInteract() } }
                if (!c.local) add { Setting("Watch together", "On".takeIf { c.sync.inGroup }, Glyph.People, it) { onMenu(Menu.TOGETHER) } }
                if (c.hasNext && c.prompt !is SkipPrompt.UpNext) add { Setting("Next episode", null, Glyph.NextTrack, it) { c.nextEpisode(); onInteract() } }
            }
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val fits = maxWidth / items.size >= 88.dp
                Row(if (fits) Modifier.fillMaxWidth() else Modifier.horizontalScroll(androidx.compose.foundation.rememberScrollState())) {
                    items.forEach { it(if (fits) Modifier.weight(1f) else Modifier.widthIn(min = 84.dp)) }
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

/** "Ends at 10:36 PM", at the speed it is playing. */
@Composable
private fun endsLine(remainingMs: Long, speed: Float): String {
    val time = remember { DateFormat.getTimeInstance(DateFormat.SHORT) }
    return "Ends at " + time.format(Date(System.currentTimeMillis() + (remainingMs / speed.coerceAtLeast(0.1f)).toLong()))
}

/** The dark backing every control sits on, so it reads on bright and dark pictures alike. */
internal val Backing = Color(0x990B0B10)
internal val OnPicture = Color(0xFFF4F4F6)

/** One thing you can change: an icon, its name and what it is set to. */
@Composable
private fun Setting(label: String, value: String?, icon: ImageVector, modifier: Modifier, onClick: () -> Unit) {
    val shape = RoundedCornerShape(12.dp)
    Column(
        modifier.heightIn(min = 64.dp).focusRing(shape).clip(shape).clickable(onClick = onClick).padding(horizontal = 6.dp, vertical = 5.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Icon(icon, null, Modifier.size(20.dp), tint = OnPicture)
        SlimText(label, 13.sp, FontWeight.SemiBold, OnPicture, fit = true)
        if (value != null) SlimText(value, 12.sp, FontWeight.SemiBold, Color(0xFFD6D6D6), fit = true)
    }
}

/** The skip buttons: a dark circle with the seconds, e.g. "\u221210" and "+30". */
@Composable
private fun SkipButton(text: String, label: String, onClick: () -> Unit) {
    Box(
        Modifier.size(50.dp).focusRing().clip(CircleShape).background(Backing).clickable(onClickLabel = label, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { SlimText(text, 15.sp, FontWeight.Bold, OnPicture) }
}

@Composable
private fun RoundGlyph(icon: ImageVector, label: String, tint: Color = OnPicture, onClick: () -> Unit) {
    Box(
        Modifier.size(44.dp).focusRing().clip(CircleShape).background(Backing).clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { Icon(icon, label, Modifier.size(22.dp), tint = tint) }
}
