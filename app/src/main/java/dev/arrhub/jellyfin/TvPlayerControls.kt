package dev.arrhub.jellyfin

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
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
import dev.arrhub.ui.Glyph
import dev.arrhub.ui.SlimText
import dev.arrhub.ui.tvFlat
import kotlinx.coroutines.delay

/**
 * TV-first player controls (remote / D-pad): one dark panel at the bottom with the title and the clock, the seek
 * bar, then back, play/pause and forward on the left and a button for each thing you can change on the right,
 * with what it is set to written under its name.
 * Focus starts on play/pause; Up reaches the seek bar, where Left/Right scrub (faster the longer the key is
 * held) and the jump happens on Centre or after a short pause. The button the remote is on is white.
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
            Modifier.align(Alignment.BottomCenter).padding(start = 36.dp, end = 36.dp, bottom = 28.dp).fillMaxWidth().height(160.dp)
                .background(Color(0xE0101010), RoundedCornerShape(18.dp)).padding(start = 22.dp, end = 22.dp, top = 17.dp),
        ) {
            Row(Modifier.height(30.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.5.dp)) {
                Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.5.dp)) {
                    SlimText(c.title(), 23.sp, FontWeight.Bold, OnPicture, Modifier.weight(1f, fill = false))
                    playingLine(c)?.let { SlimText(it, 14.sp, FontWeight.Medium, Color(0xFFB8B8B8)) }
                }
                SlimText(clockLine((duration - position).coerceAtLeast(0), c.speed), 14.sp, FontWeight.SemiBold, OnPicture)
            }
            TvSeekBar(c, position, duration, onInteract, Modifier.focusRequester(seekFocus).focusProperties { down = playFocus })
            val up = Modifier.focusProperties { this.up = seekFocus }
            Row(Modifier.fillMaxWidth().padding(top = 9.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(if (c.item?.isEpisode == true) 8.dp else 10.dp)) {
                TvRound("Back ${c.skipBackMs / 1000} seconds", up, text = "\u2212${c.skipBackMs / 1000}") { c.skipBack(); onInteract() }
                TvRound(if (c.isPlaying) "Pause" else "Play", up.focusRequester(playFocus), icon = if (c.isPlaying) Glyph.Pause else Glyph.Play) { c.togglePlay(); onInteract() }
                TvRound("Forward ${c.skipForwardMs / 1000} seconds", up, text = "+${c.skipForwardMs / 1000}") { c.skipForward(); onInteract() }
                Spacer(Modifier.weight(1f))
                // An episode has two buttons more than a movie: everything sits a little closer.
                val tight = c.item?.isEpisode == true
                fun at(m: Menu) = up.focusRequester(menuFocus.getValue(m))
                TvSetting("Subtitles", subtitlesNow(c), Glyph.Subs, at(Menu.SUBTITLES), tight) { onMenu(Menu.SUBTITLES) }
                TvSetting("Audio", audioNow(c), Glyph.Volume, at(Menu.AUDIO), tight) { onMenu(Menu.AUDIO) }
                TvSetting("Speed", speedLabel(c.speed), Glyph.Speed, at(Menu.SPEED), tight) { onMenu(Menu.SPEED) }
                if (tight) TvSetting("Auto skip", if (c.autoSkip) "On" else "Off", Glyph.SkipAhead, up, true) { c.toggleAutoSkip(); onInteract() }
                if (!c.local) {
                    if (tight) TvSetting("Together", if (c.sync.inGroup) "On" else "Off", Glyph.People, at(Menu.TOGETHER), true) { onMenu(Menu.TOGETHER) }
                    else TvSetting("Watch together", "On".takeIf { c.sync.inGroup }, Glyph.People, at(Menu.TOGETHER), false) { onMenu(Menu.TOGETHER) }
                }
                if (c.hasNext) TvSetting("Next", null, Glyph.NextTrack, up, true) { c.nextEpisode(); onInteract() }
            }
        }
    }
}

/** Play/pause and the skip buttons: round, dark, white under the remote. */
@Composable
private fun TvRound(label: String, modifier: Modifier, icon: ImageVector? = null, text: String? = null, onClick: () -> Unit) {
    Box(
        modifier.focusRing().size(50.dp).clip(CircleShape).background(PlayerButton)
            .clickable(remember { MutableInteractionSource() }, indication = null, onClickLabel = label, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        if (icon != null) Icon(icon, label, Modifier.size(22.dp), tint = OnPicture)
        else SlimText(text.orEmpty(), 15.sp, FontWeight.Bold, OnPicture)
    }
}

/** One thing you can change: its name with what it is set to underneath. */
@Composable
private fun TvSetting(label: String, value: String?, icon: ImageVector, modifier: Modifier, tight: Boolean, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    Row(
        modifier.onFocusChanged { focused = it.isFocused }.tvFlat({ focused }).height(50.dp).clip(RoundedCornerShape(10.dp)).background(PlayerButton)
            .clickable(remember { MutableInteractionSource() }, indication = null, onClick = onClick).padding(start = if (tight) 11.dp else 16.dp, end = if (tight) 12.dp else 15.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(if (tight) 8.dp else 11.dp),
    ) {
        Icon(icon, null, Modifier.size(17.dp), tint = OnPicture)
        Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
            SlimText(label, if (tight) 14.sp else 15.sp, FontWeight.SemiBold, OnPicture, fit = true)
            if (value != null) SlimText(value, 12.sp, FontWeight.SemiBold, Color(0xFFB8B8B8), Modifier.widthIn(max = if (tight) 76.dp else 110.dp), fit = true)
        }
    }
}

private val PlayerButton = Color(0xFF2A2A2A)

/** What the Subtitles button says: "English", "English SDH", "Off". */
internal fun subtitlesNow(c: PlayerController): String {
    val s = c.playback?.subtitleStreams?.firstOrNull { it.index == c.subtitleIndex }?.takeIf { c.subtitleIndex >= 0 } ?: return "Off"
    return listOfNotNull(SubtitleLanguages.nameOf(s.language) ?: s.name ?: s.title ?: "On", "SDH".takeIf { s.isHearingImpaired || listOfNotNull(s.name, s.title).any { it.contains("SDH", true) } }).joinToString(" ")
}

/** What the Audio button says: "English 5.1". Null while it isn't known. */
internal fun audioNow(c: PlayerController): String? {
    val o = c.audioOptions.let { all -> all.firstOrNull { it.selected } ?: all.firstOrNull() } ?: return null
    val lang = SubtitleLanguages.nameOf(c.playback?.audioStreams?.firstOrNull { it.index == o.jfIndex }?.language)
    val channels = Regex("\\b(\\d\\.\\d|Stereo|Mono)\\b", RegexOption.IGNORE_CASE).find(o.label)?.value
    return listOfNotNull(lang ?: o.label.substringBefore(" - ").takeIf { channels == null || it != channels }, channels).joinToString(" ").ifBlank { null }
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
    val barH by animateDpAsState(if (focused) 10.dp else 6.dp, label = "bar")
    var widthPx by remember { mutableIntStateOf(0) }
    val density = LocalDensity.current

    Row(Modifier.height(30.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(13.5.dp)) {
        SlimText(clock(shown * TICKS_PER_MS), 14.sp, FontWeight.SemiBold, if (target != null) playerAccent else OnPicture)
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
            Box(Modifier.fillMaxWidth().height(barH).clip(CircleShape).background(Color(0xFF54545E))) {
                Box(Modifier.fillMaxWidth(played).fillMaxHeight().background(if (focused) Color.White else playerAccent))
                if (target != null) Box(Modifier.fillMaxWidth(fraction).fillMaxHeight().background(playerAccent.copy(alpha = 0.85f)))
            }
            if (focused && widthPx > 0) {
                val knob = 18.dp
                val x = with(density) { (fraction * widthPx).toDp() } - knob / 2
                Box(
                    Modifier.offset(x = x.coerceAtLeast(0.dp)).size(knob).clip(CircleShape).background(Color.White),
                )
            }
        }
        SlimText("\u2212" + clock((duration - shown).coerceAtLeast(0) * TICKS_PER_MS), 14.sp, FontWeight.SemiBold, OnPicture)
    }
}
