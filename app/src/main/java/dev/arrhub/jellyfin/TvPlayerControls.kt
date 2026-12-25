package dev.arrhub.jellyfin

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.onFocusChanged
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

/**
 * The player's controls for the remote: the title and the clock on top, then the bar over the whole width, and one row of
 * buttons with Pause in the middle. Focus starts on Pause (on Skip intro while that is offered); Up reaches the bar, where
 * Left and Right move through the video. The button the remote is on is white, and nothing else is.
 */
@Composable
internal fun TvPlayerControls(
    c: PlayerController, position: Long, duration: Long,
    onMenu: (Menu) -> Unit, onInteract: () -> Unit, onScrub: (dir: Int, held: Int) -> Unit, onPlayHere: () -> Unit,
    playFocus: FocusRequester, skipFocus: FocusRequester,
    menuFocus: Map<Menu, FocusRequester>, onFocusState: (Boolean) -> Unit,
) {
    val seekFocus = remember { FocusRequester() }
    val offer = c.prompt as? SkipPrompt.Skip
    val episode = c.item?.isEpisode == true
    val left = (duration - position).coerceAtLeast(0)
    Box(Modifier.fillMaxSize().onFocusChanged { onFocusState(it.hasFocus) }) {
        Row(Modifier.fillMaxWidth().padding(start = 48.dp, end = 48.dp, top = 30.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            PlayingHead(c, left, 27.sp, 16.sp, episodeName = true, Modifier.weight(1f))
            SlimText(nowLine(), 16.sp, FontWeight.Normal, SoftOnPicture)
        }
        if (offer != null) dev.arrhub.tv.ui.TvButton(
            offer.label, { c.acceptPrompt() }, Modifier.align(Alignment.BottomEnd).padding(end = 48.dp, bottom = 192.dp).focusRequester(skipFocus).focusProperties { down = seekFocus },
            icon = Glyph.Forward, height = 54.dp,
        )
        Column(Modifier.align(Alignment.BottomCenter).padding(bottom = 38.dp)) {
            Box(Modifier.padding(horizontal = 48.dp).height(46.dp)) {
                TvSeekBar(position, duration, onScrub, onPlayHere, Modifier.focusRequester(seekFocus).focusProperties { down = playFocus; if (offer != null) up = skipFocus })
                LineTimes(position, left, Modifier.align(Alignment.BottomStart))
            }
            Spacer(Modifier.height(24.dp))
            Row(Modifier.fillMaxWidth().padding(horizontal = 40.dp).height(78.dp), verticalAlignment = Alignment.CenterVertically) {
                val up = Modifier.focusProperties { this.up = seekFocus }
                @Composable fun one(label: String, icon: ImageVector, m: Modifier, onClick: () -> Unit) =
                    PictureButton(label, icon, onClick, m.height(74.dp).widthIn(min = 60.dp), iconSize = 26.dp, text = 15.5.sp, pad = 8.dp)
                fun at(m: Menu) = up.focusRequester(menuFocus.getValue(m))
                Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(if (episode) 8.dp else 14.dp)) {
                    one("Subtitles", Glyph.Subs, at(Menu.SUBTITLES)) { onMenu(Menu.SUBTITLES) }
                    one("Audio", Glyph.Volume, at(Menu.AUDIO)) { onMenu(Menu.AUDIO) }
                    if (episode) one(if (c.autoSkip) "Auto skip on" else "Auto skip off", Glyph.Forward, up) { c.toggleAutoSkip(); onInteract() }
                }
                Transport(c, 98.dp, 110.dp, 78.dp, 15.5.sp, 10.dp, up.focusRequester(playFocus), up, onInteract)
                Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(if (episode) 8.dp else 14.dp, Alignment.End)) {
                    one("Speed", Glyph.Speed, at(Menu.SPEED)) { onMenu(Menu.SPEED) }
                    if (!c.local) one("Together", Glyph.People, at(Menu.TOGETHER)) { onMenu(Menu.TOGETHER) }
                    if (c.hasNext) one("Next", Glyph.NextTrack, up) { c.nextEpisode(); onInteract() }
                }
            }
        }
    }
}

/** The bar for the remote: a little thicker while it is the one being moved. Left and Right move, OK plays from there. */
@Composable
private fun TvSeekBar(position: Long, duration: Long, onScrub: (Int, Int) -> Unit, onPlayHere: () -> Unit, focusMod: Modifier = Modifier) {
    val src = remember { MutableInteractionSource() }
    val focused by src.collectIsFocusedAsState()
    val bar by animateDpAsState(if (focused) 10.dp else 6.dp, label = "bar")
    val thumb by animateDpAsState(if (focused) 26.dp else 18.dp, label = "thumb")
    PictureLine(
        if (duration > 0) position.toFloat() / duration else 0f,
        Modifier.onPreviewKeyEvent { e ->
            val dir = when (e.key) { Key.DirectionLeft -> -1; Key.DirectionRight -> 1; else -> 0 }
            val ok = e.key == Key.DirectionCenter || e.key == Key.Enter || e.key == Key.NumPadEnter
            when {
                duration <= 0 -> false
                dir != 0 -> { if (e.type == KeyEventType.KeyDown) onScrub(dir, e.nativeKeyEvent.repeatCount); true }
                ok -> { if (e.type == KeyEventType.KeyUp) onPlayHere(); true }
                else -> false
            }
        }.then(focusMod).focusable(interactionSource = src),
        bar, thumb,
    )
}
