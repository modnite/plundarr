package dev.arrhub.jellyfin

import android.content.Context
import android.media.AudioManager
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitTouchSlopOrCancellation
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.arrhub.ui.Glyph
import dev.arrhub.ui.SlimText
import kotlin.math.abs
import kotlin.math.roundToInt

/** Phone-only player extras, from Settings > Jellyfin. Null on TV. */
class PhoneExtras(
    /** Full brightness is in effect right now (the setting is on and nothing was swiped). */
    val fullBrightness: Boolean,
    val onToggleBrightness: () -> Unit,
    val swipeBrightnessVolume: Boolean,
    val swipeSeek: Boolean,
    /** The window's brightness now, 0..1. */
    val brightness: () -> Float,
    val onBrightness: (Float) -> Unit,
)

/** What a swipe is changing, shown in the middle of the picture while the finger is down (and briefly after). */
internal sealed interface SwipeFeedback {
    data class Brightness(val level: Float) : SwipeFeedback
    data class Volume(val level: Float) : SwipeFeedback
    data class Seek(val targetMs: Long, val deltaMs: Long, val durationMs: Long) : SwipeFeedback
}

/** A full-width swipe moves this far through the video. */
private const val SEEK_FULL_WIDTH_MS = 180_000L

/**
 * Swipe gestures for the phone player, like other phone video players:
 * up and down on the left half for brightness, on the right half for volume; left and right to seek
 * (the jump happens when the finger lifts). Swipes that start at the screen edges are left to Android's
 * own back, home and notification gestures. Taps, double-taps and press-and-hold still work as before:
 * a gesture only starts once the finger has clearly moved.
 */
@Composable
internal fun Modifier.playerSwipes(
    enabled: Boolean,
    c: PlayerController,
    extras: PhoneExtras?,
    position: () -> Long,
    duration: () -> Long,
    onFeedback: (SwipeFeedback?) -> Unit,
    onInteract: () -> Unit,
): Modifier {
    val brightVol = enabled && extras?.swipeBrightnessVolume == true
    val seek = enabled && extras?.swipeSeek == true
    if (extras == null || (!brightVol && !seek)) return this
    val context = LocalContext.current
    val audio = remember(context) { context.getSystemService(Context.AUDIO_SERVICE) as AudioManager }
    val ex by rememberUpdatedState(extras)
    val pos by rememberUpdatedState(position)
    val dur by rememberUpdatedState(duration)
    val feedback by rememberUpdatedState(onFeedback)
    val interact by rememberUpdatedState(onInteract)
    return pointerInput(brightVol, seek, c) {
        awaitEachGesture {
            val down = awaitFirstDown()
            val edgeX = 28.dp.toPx(); val edgeY = 36.dp.toPx()
            val p0 = down.position
            if (p0.x < edgeX || p0.x > size.width - edgeX || p0.y < edgeY || p0.y > size.height - edgeY) return@awaitEachGesture
            val left = p0.x < size.width / 2f
            // 1 = seek (horizontal), 2 = brightness or volume (vertical).
            var kind = 0
            var total = Offset.Zero
            val start = awaitTouchSlopOrCancellation(down.id) { change, over ->
                val horizontal = abs(over.x) > abs(over.y)
                val ok = if (horizontal) seek else brightVol && (left || !c.casting)
                if (ok) { kind = if (horizontal) 1 else 2; total = over; change.consume() }
            } ?: return@awaitEachGesture

            val maxVol = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
            val startBright = ex.brightness()
            val startVol = audio.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat() / maxVol
            val startPos = pos(); val length = dur()
            var seekTarget = startPos

            fun update() {
                interact()
                when {
                    kind == 1 -> {
                        if (length <= 0) return
                        val delta = (total.x / size.width * SEEK_FULL_WIDTH_MS).toLong()
                        seekTarget = (startPos + delta).coerceIn(0L, length)
                        feedback(SwipeFeedback.Seek(seekTarget, seekTarget - startPos, length))
                    }
                    left -> {
                        val level = (startBright - total.y / (size.height * 0.8f)).coerceIn(0.01f, 1f)
                        ex.onBrightness(level)
                        feedback(SwipeFeedback.Brightness(level))
                    }
                    else -> {
                        val level = (startVol - total.y / (size.height * 0.8f)).coerceIn(0f, 1f)
                        val steps = (level * maxVol).roundToInt()
                        if (steps != audio.getStreamVolume(AudioManager.STREAM_MUSIC)) {
                            runCatching { audio.setStreamVolume(AudioManager.STREAM_MUSIC, steps, 0) }
                        }
                        feedback(SwipeFeedback.Volume(steps.toFloat() / maxVol))
                    }
                }
            }
            update()
            drag(start.id) { change ->
                total += change.positionChange()
                change.consume()
                update()
            }
            if (kind == 1 && length > 0 && seekTarget != startPos) c.seekNear(seekTarget)
            feedback(null)
        }
    }
}

/** What a swipe is doing: the brightness or volume with its bar, or where the video would go on. */
@Composable
internal fun SwipeFeedbackBubble(f: SwipeFeedback, modifier: Modifier = Modifier) = Row(
    modifier.heightIn(min = 72.dp).widthIn(min = 200.dp).clip(RoundedCornerShape(20.dp)).background(PlayerGlass).padding(horizontal = 18.dp, vertical = 12.dp),
    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp),
) {
    val level = when (f) { is SwipeFeedback.Seek -> f.targetMs.toFloat() / f.durationMs.coerceAtLeast(1); is SwipeFeedback.Brightness -> f.level; is SwipeFeedback.Volume -> f.level }.coerceIn(0f, 1f)
    val percent = "${(level * 100).roundToInt()}%"
    Icon(
        when (f) {
            is SwipeFeedback.Seek -> if (f.deltaMs < 0) Glyph.Restart else Glyph.Forward
            is SwipeFeedback.Brightness -> Glyph.Sun
            is SwipeFeedback.Volume -> if (level <= 0f) Glyph.Mute else if (level < 0.5f) Glyph.VolumeLow else Glyph.Volume
        }, null, Modifier.size(24.dp), tint = OnPicture,
    )
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SlimText(
            when (f) {
                is SwipeFeedback.Seek -> "${clockMs(f.targetMs)}, ${if (f.deltaMs < 0) "back" else "forward"} ${clockMs(abs(f.deltaMs))}"
                is SwipeFeedback.Brightness -> "Brightness $percent"
                is SwipeFeedback.Volume -> "Volume $percent"
            }, 17.sp, FontWeight.Medium, OnPicture,
        )
        Box(Modifier.width(if (f is SwipeFeedback.Seek) 180.dp else 130.dp).height(6.dp).clip(CircleShape).background(Color(0x3AFFFFFF))) {
            Box(Modifier.fillMaxHeight().fillMaxWidth(level).clip(CircleShape).background(playerAccent))
        }
    }
}
