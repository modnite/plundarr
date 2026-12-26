package dev.arrhub.jellyfin

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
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
import androidx.compose.ui.layout.layout
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.arrhub.ui.Glyph
import dev.arrhub.ui.SlimText
import dev.arrhub.ui.CapText
import dev.arrhub.ui.SideButton

/**
 * The player's controls for phones: Back with the title and the few words on top, the bar over the whole width, and one row
 * of buttons with Pause in the middle. With a panel open only the bar and the middle three stay, beside it. Upright, where
 * one row can't hold them, the other buttons get rows of their own.
 */
@Composable
internal fun PhonePlayerControls(
    c: PlayerController, position: Long, duration: Long, dragging: Float?,
    onDrag: (Float) -> Unit, onDragEnd: () -> Unit, onBack: () -> Unit,
    onMenu: (Menu) -> Unit, onInteract: () -> Unit,
    playFocus: FocusRequester, onFocusState: (Boolean) -> Unit,
    extras: PhoneExtras?, onPip: (() -> Unit)?, panel: Boolean, onStopCasting: () -> Unit,
) = CapText(1.15f) {
    BoxWithConstraints(
        Modifier.fillMaxSize().onFocusChanged { onFocusState(it.hasFocus) }
            .windowInsetsPadding(WindowInsets.safeDrawing.union(WindowInsets(24.dp, 18.dp, 24.dp, 0.dp))),
    ) {
        val upright = maxHeight > maxWidth
        val episode = c.item?.isEpisode == true
        val beside = panel && !upright
        val fraction = dragging ?: if (duration > 0) (position.toFloat() / duration).coerceIn(0f, 1f) else 0f
        val shown = (fraction * duration).toLong()
        val left = (duration - shown).coerceAtLeast(0)

        val top: @Composable () -> Unit = {
            if (c.hasNext && c.prompt !is SkipPrompt.UpNext) WordButton("Next episode", Glyph.NextTrack) { c.nextEpisode(); onInteract() }
            if (onPip != null && !c.casting) WordButton("Picture in picture", Glyph.Pip, onPip)
            // Save it to the phone while watching. Once it is there, playback carries on from the copy on the phone.
            if (c.item != null && c.jellyfin != null && !c.casting) WordButton(if (c.local) "Downloaded" else "Download", if (c.local) Glyph.Check else Glyph.Download) {
                if (c.local) c.toast = "Playing the copy saved on this phone" else onMenu(Menu.DOWNLOAD)
            }
        }
        Column(Modifier.align(Alignment.TopStart).then(if (beside) Modifier.fillMaxWidth().padding(end = panelWidth(false) - 6.dp) else Modifier.fillMaxWidth())) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                WordButton("Back", Glyph.Back, onBack)
                PlayingHead(c, left, 21.sp, 14.5.sp, episodeName = false, Modifier.weight(1f))
                if (!panel && !upright) top()
            }
            if (!panel && upright) Row(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.SpaceBetween) { top() }
        }

        Column(
            Modifier.align(Alignment.BottomStart).then(if (beside) Modifier.fillMaxWidth().padding(end = panelWidth(false) - 6.dp) else Modifier.fillMaxWidth()).padding(bottom = if (upright) 28.dp else if (beside) 14.dp else 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(Modifier.height(46.dp)) {
                PlainSlider(
                    value = fraction, onValueChange = onDrag, onValueChangeFinished = onDragEnd, enabled = duration > 0,
                    // Keyboard on a phone: Left and Right skip back and forward.
                    modifier = Modifier.fillMaxWidth().height(30.dp).wider(9.dp).focusRing(RoundedCornerShape(12.dp))
                        .onPreviewKeyEvent { e ->
                            if (e.type != KeyEventType.KeyDown) false
                            else when (e.key) {
                                Key.DirectionLeft -> { c.skipBack(); onInteract(); true }
                                Key.DirectionRight -> { c.skipForward(); onInteract(); true }
                                else -> false
                            }
                        },
                    colors = SliderDefaults.colors(thumbColor = playerAccent, activeTrackColor = playerAccent, inactiveTrackColor = Color(0x4AFFFFFF), disabledThumbColor = playerAccent, disabledActiveTrackColor = playerAccent, disabledInactiveTrackColor = Color(0x4AFFFFFF)),
                    thumbSize = 18.dp, trackHeight = 6.dp,
                )
                LineTimes(shown, left, Modifier.align(Alignment.BottomStart))
            }
            Spacer(Modifier.height(24.dp))

            @Composable fun one(label: String, icon: ImageVector, m: Modifier = Modifier, onClick: () -> Unit) =
                PictureButton(label, icon, onClick, m.height(70.dp).widthIn(min = 44.dp), pad = if (episode && !upright) 3.dp else 6.dp, says = label)
            val before = buildList<@Composable (Modifier) -> Unit> {
                add { one("Subtitles", Glyph.Subs, it) { onMenu(Menu.SUBTITLES) } }
                add { one("Audio", Glyph.Volume, it) { onMenu(Menu.AUDIO) } }
                if (c.casting) { add { one("TV volume", Glyph.VolumeLow, it) { onMenu(Menu.VOLUME) } }; return@buildList }
                add { one("Speed", Glyph.Speed, it) { onMenu(Menu.SPEED) } }
                if (episode) add { one(if (c.autoSkip) "Auto skip on" else "Auto skip off", Glyph.Forward, it) { c.toggleAutoSkip(); onInteract() } }
            }
            val after = if (c.casting) emptyList() else buildList<@Composable (Modifier) -> Unit> {
                if (extras != null) add {
                    one("Brightness", Glyph.Sun, it) {
                        c.toast = if (extras.fullBrightness) "Brightness follows the phone again" else "Full brightness"
                        extras.onToggleBrightness(); onInteract()
                    }
                }
                if (!c.local) add { one("Together", Glyph.People, it) { onMenu(Menu.TOGETHER) } }
                if (c.castAvailable) add { one("Cast", Glyph.Cast, it) { onMenu(Menu.CAST) } }
            }
            val stop: @Composable (Modifier) -> Unit = { SideButton("Stop casting", onStopCasting, it, icon = Glyph.Cast, height = 52.dp) }
            val play = Modifier.focusRequester(playFocus)
            when {
                beside -> Transport(c, 84.dp, 96.dp, 62.dp, 13.sp, 6.dp, play, onInteract = onInteract)
                upright -> {
                    Transport(c, 96.dp, 108.dp, 84.dp, 14.5.sp, 10.dp, play, onInteract = onInteract)
                    val all = before + after
                    all.chunked(if (all.size > 4) (all.size + 1) / 2 else 4).forEach { line ->
                        Row(Modifier.fillMaxWidth().padding(top = 10.dp)) { line.forEach { it(Modifier.weight(1f)) } }
                    }
                    if (c.casting) stop(Modifier.padding(top = 14.dp).width(200.dp))
                }
                else -> Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    // Four buttons on one side get a little more room than three on the other.
                    Row(Modifier.weight(if (episode && !c.casting) 1.26f else 1f), horizontalArrangement = Arrangement.SpaceBetween) { before.forEach { it(Modifier) } }
                    Spacer(Modifier.width(if (episode) 10.dp else 18.dp))
                    Transport(c, if (c.casting) 74.dp else 80.dp, 80.dp, 70.dp, 12.4.sp, 6.dp, play, onInteract = onInteract)
                    Spacer(Modifier.width(if (episode) 10.dp else 18.dp))
                    Row(Modifier.weight(1f), horizontalArrangement = if (c.casting) Arrangement.End else Arrangement.SpaceBetween) {
                        if (c.casting) stop(Modifier.width(200.dp)) else after.forEach { it(Modifier) }
                    }
                }
            }
        }
    }
}

/** An icon and its word beside each other on the picture: Back, Picture in picture, Download. */
@Composable
internal fun WordButton(label: String, icon: ImageVector, onClick: () -> Unit) {
    val shape = RoundedCornerShape(13.dp)
    Row(
        Modifier.height(42.dp).focusRing(shape).clip(shape).clickable(role = androidx.compose.ui.semantics.Role.Button, onClick = onClick).padding(horizontal = 6.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp),
    ) {
        Icon(icon, null, Modifier.size(17.dp), tint = OnPicture)
        SlimText(label, 15.sp, FontWeight.Medium, OnPicture)
    }
}

/** Draws [by] wider on each side, so that the slider's bar (which starts half a thumb in) lines up with the words under it. */
internal fun Modifier.wider(by: androidx.compose.ui.unit.Dp) = layout { m, k ->
    val px = by.roundToPx()
    val p = m.measure(k.copy(minWidth = k.maxWidth + 2 * px, maxWidth = k.maxWidth + 2 * px))
    layout(k.maxWidth, p.height) { p.place(-px, 0) }
}
