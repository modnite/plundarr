package dev.arrhub.jellyfin

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.arrhub.tv.LocalIsTv
import dev.arrhub.ui.Glyph
import dev.arrhub.ui.SlimText
import dev.arrhub.ui.onColorFor
import dev.arrhub.ui.tvFlat
import dev.arrhub.ui.tvRowTap
import kotlinx.coroutines.delay
import java.text.DateFormat
import java.util.Date

/*
 * What the player is built from, on phones and TVs (design of 2026-12-25): an icon with its word straight on the picture,
 * no boxes. White fill is for Pause (on a TV: for whatever the remote is on). Panels are one dark glass box.
 */

/** Words and icons on the picture, and the quieter line under a title. */
internal val OnPicture = Color.White
internal val SoftOnPicture = Color(0xFFDCDCE0)

/** The glass of a panel over a video. What moves behind it can't be blurred, so it lets less of it through. */
internal val PlayerGlass = Color(0xE0323137)

/** Darker at the top and bottom, so the words read on any picture. */
internal val PictureShade = Brush.verticalGradient(0f to Color(0xAA000000), 0.26f to Color.Transparent, 0.48f to Color.Transparent, 0.7f to Color(0x88000000), 1f to Color(0xDD000000))

/** The same for an episode, whose picture is more often a bright one. */
internal val EpisodeShade = Brush.verticalGradient(0f to Color(0xDD000000), 0.3f to Color(0x44000000), 0.48f to Color.Transparent, 0.7f to Color(0x77000000), 1f to Color(0xDD000000))

/** An icon over its word. [white] is the one main button. */
@Composable
internal fun PictureButton(
    label: String, icon: ImageVector, onClick: () -> Unit, modifier: Modifier = Modifier, white: Boolean = false,
    corner: Dp = 14.dp, iconSize: Dp = 24.dp, text: TextUnit = 13.sp, gap: Dp = 8.dp, pad: Dp = 6.dp, says: String = label,
) {
    val tv = LocalIsTv.current
    val shape = RoundedCornerShape(corner)
    val fill = playerAccent
    val ink = if (white && !tv) onColorFor(fill) else OnPicture
    Column(
        (if (tv) modifier.tvRowTap(corner, onClick = onClick)
        else modifier.focusRing(shape).clip(shape).then(if (white) Modifier.background(fill) else Modifier).clickable(role = Role.Button, onClick = onClick))
            .semantics { contentDescription = says }.padding(horizontal = pad),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(gap, Alignment.CenterVertically),
    ) {
        Icon(icon, null, Modifier.size(iconSize), tint = ink)
        SlimText(label, text, if (white) FontWeight.SemiBold else FontWeight.Medium, ink, fit = true)
    }
}

/** Back, Pause and Forward. */
@Composable
internal fun Transport(c: PlayerController, side: Dp, middle: Dp, height: Dp, text: TextUnit, gap: Dp, play: Modifier, others: Modifier = Modifier, onInteract: () -> Unit) =
    Row(horizontalArrangement = Arrangement.spacedBy(gap), verticalAlignment = Alignment.CenterVertically) {
        val corner = height * 0.27f
        val back = c.skipBackMs / 1000; val ahead = c.skipForwardMs / 1000
        PictureButton("Back $back", Glyph.Restart, { c.skipBack(); onInteract() }, others.size(side, height), corner = corner, iconSize = height * 0.36f, text = text, gap = height * 0.07f, pad = 2.dp, says = "Back $back seconds")
        PictureButton(if (c.isPlaying) "Pause" else "Play", if (c.isPlaying) Glyph.Pause else Glyph.Play, { c.togglePlay(); onInteract() }, play.size(middle, height), white = true, corner = corner, iconSize = height * 0.44f, text = text, gap = height * 0.07f, pad = 2.dp)
        PictureButton("Forward $ahead", Glyph.Forward, { c.skipForward(); onInteract() }, others.size(side, height), corner = corner, iconSize = height * 0.36f, text = text, gap = height * 0.07f, pad = 2.dp, says = "Forward $ahead seconds")
    }

/** The bar with where you are: 30 high to aim at, 6 of it drawn. */
@Composable
internal fun PictureLine(fraction: Float, modifier: Modifier = Modifier, bar: Dp = 6.dp, thumb: Dp = 18.dp) {
    val fill = playerAccent
    Box(modifier.fillMaxWidth().height(30.dp).drawBehind {
        val h = bar.toPx(); val y = (size.height - h) / 2; val r = CornerRadius(h / 2)
        val x = size.width * fraction.coerceIn(0f, 1f)
        drawRoundRect(Color(0x4AFFFFFF), Offset(0f, y), Size(size.width, h), r)
        drawRoundRect(fill, Offset(0f, y), Size(x, h), r)
        drawCircle(fill, thumb.toPx() / 2, Offset(x, size.height / 2))
    })
}

/** Under the bar: how far in, and how much is left. */
@Composable
internal fun LineTimes(at: Long, left: Long, modifier: Modifier = Modifier) = Row(modifier.fillMaxWidth()) {
    SlimText(clockMs(at), 14.5.sp, FontWeight.Medium, OnPicture)
    Spacer(Modifier.weight(1f))
    if (at + left > 0) SlimText(leftWords(left), 14.5.sp, FontWeight.Medium, OnPicture)
}

/** "1h 26m left", "24 min left", "40 s left". */
internal fun leftWords(ms: Long): String {
    val s = ms.coerceAtLeast(0) / 1000; val m = (s + 30) / 60
    return when {
        s < 60 -> "$s s left"
        m < 60 -> "$m min left"
        else -> "${m / 60}h ${m % 60}m left"
    }
}

/** The title and the line under it: which episode, or when a movie ends, and what is switched on for it. */
@Composable
internal fun PlayingHead(c: PlayerController, leftMs: Long, title: TextUnit, sub: TextUnit, episodeName: Boolean, modifier: Modifier = Modifier) = Column(modifier, verticalArrangement = Arrangement.spacedBy(1.dp)) {
    val i = c.item
    val line = if (i?.isEpisode == true) listOfNotNull(episodeWords(i.season, i.episode), i.name.takeIf { episodeName || i.episode == null }) else listOfNotNull(endsLine(leftMs, c.speed).takeIf { leftMs > 0 })
    val on = listOfNotNull(speedLabel(c.speed).takeIf { c.speed != 1f }, "Together".takeIf { c.sync.inGroup })
    SlimText(c.title(), title, FontWeight.Medium, OnPicture)
    SlimText((line + on).joinToString(" · "), sub, FontWeight.Normal, SoftOnPicture)
}

/** "Season 2, episode 3". */
internal fun episodeWords(season: Int?, episode: Int?): String? = when {
    episode == null -> null
    season == null -> "Episode $episode"
    season == 0 -> "Special $episode"
    else -> "Season $season, episode $episode"
}

/** "Ends at 10:36 PM", at the speed it is playing. */
@Composable
internal fun endsLine(remainingMs: Long, speed: Float): String {
    val time = remember { DateFormat.getTimeInstance(DateFormat.SHORT) }
    return "Ends at " + time.format(Date(System.currentTimeMillis() + (remainingMs / speed.coerceAtLeast(0.1f)).toLong()))
}

/** "10:16 PM". */
@Composable
internal fun nowLine(): String {
    val now by produceState(System.currentTimeMillis()) { while (true) { value = System.currentTimeMillis(); delay(15_000) } }
    val time = remember { DateFormat.getTimeInstance(DateFormat.SHORT) }
    return time.format(Date(now))
}

/** Moving through the video: only the bar, with the time it is at large above it. */
@Composable
internal fun MovingView(at: Long, duration: Long, tv: Boolean, hint: Boolean, modifier: Modifier = Modifier) = BoxWithConstraints(
    modifier.fillMaxSize().background(Brush.verticalGradient(0.6f to Color.Transparent, 1f to Color(0xCC000000))).windowInsetsPadding(WindowInsets.safeDrawing.union(WindowInsets(if (tv) 48.dp else 24.dp, 0.dp, if (tv) 48.dp else 24.dp, 0.dp))),
) {
    val f = if (duration > 0) (at.toFloat() / duration).coerceIn(0f, 1f) else 0f
    val half = 70.dp; val wide = maxWidth
    Column(Modifier.align(Alignment.BottomStart).padding(bottom = if (tv) 36.dp else 22.dp)) {
        Box(Modifier.offset(x = (wide * f - half).coerceIn(-8.dp, maxOf(wide - half * 2 + 8.dp, 0.dp))).width(half * 2), contentAlignment = Alignment.Center) {
            SlimText(clockMs(at), if (tv) 26.sp else 22.sp, FontWeight.SemiBold, OnPicture)
        }
        PictureLine(f)
        LineTimes(at, duration - at, Modifier.offset(y = (-3).dp))
        if (tv) Box(Modifier.fillMaxWidth().height(20.dp), contentAlignment = Alignment.Center) { if (hint) SlimText("Left and right to move, OK to play from here", 16.sp, FontWeight.Normal, SoftOnPicture) }
    }
}

/** A number between a minus and a plus; holding one keeps going, faster after a while. */
@Composable
internal fun HoldStepper(value: String, what: String, key: Dp, modifier: Modifier = Modifier, first: Modifier = Modifier, onStep: (Int, held: Int) -> Unit) = Row(modifier, verticalAlignment = Alignment.CenterVertically) {
    val step by rememberUpdatedState(onStep)
    @Composable fun one(icon: ImageVector, says: String, dir: Int, m: Modifier) {
        val src = remember { MutableInteractionSource() }
        val shape = RoundedCornerShape(12.dp)
        val tv = LocalIsTv.current
        var down by remember { mutableStateOf(false) }
        LaunchedEffect(src) {
            src.interactions.collect { i ->
                when (i) {
                    is androidx.compose.foundation.interaction.PressInteraction.Press -> down = true
                    is androidx.compose.foundation.interaction.PressInteraction.Release, is androidx.compose.foundation.interaction.PressInteraction.Cancel -> down = false
                }
            }
        }
        var held by remember { mutableStateOf(false) }
        LaunchedEffect(down) { if (down) { held = false; delay(450); held = true; var n = 1; while (true) { step(dir, n++); delay(110) } } }
        var focused by remember { mutableStateOf(false) }
        Box(
            m.size(key, 40.dp).then(if (tv) Modifier.onFocusChanged { focused = it.isFocused }.tvFlat({ focused }, 12.dp) else Modifier.focusRing(shape)).clip(shape).background(if (focused) Color.Transparent else Color(0x1FFFFFFF))
                .clickable(src, indication = null, role = Role.Button) { if (!held) step(dir, 0); held = false }.semantics { contentDescription = "$what $says" },
            contentAlignment = Alignment.Center,
        ) { Icon(icon, null, Modifier.size(18.dp), tint = OnPicture) }
    }
    one(Glyph.Minus, "less", -1, first)
    Box(Modifier.width(if (LocalIsTv.current) 74.dp else 62.dp), contentAlignment = Alignment.Center) { SlimText(value, 16.sp, FontWeight.Medium, OnPicture, fit = true) }
    one(Glyph.Plus, "more", 1, Modifier)
}
