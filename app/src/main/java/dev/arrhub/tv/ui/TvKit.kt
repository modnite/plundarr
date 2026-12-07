package dev.arrhub.tv.ui

import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import dev.arrhub.api.MediaItem
import dev.arrhub.ui.ButtonLabel

/** TV sizes, in dp (a 1080p TV is 960 x 540 dp). */
object TvDims {
    val posterW = 112.dp
    val posterH = 168.dp
    val rowGap = 16.dp
    val edge = 48.dp
}

/**
 * Something the remote can land on: grows a little and gets an accent outline while focused.
 * Built on plain clickable so it works with the D-pad centre button and Enter.
 */
@Composable
fun FocusBox(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(12.dp),
    focusedScale: Float = 1.08f,
    onFocused: (() -> Unit)? = null,
    content: @Composable (focused: Boolean) -> Unit,
) {
    val source = remember { MutableInteractionSource() }
    // Focus state from the focus system itself, not the interaction flow: a focus gained before the
    // flow collector starts (e.g. requested right as the screen opens) would otherwise never show.
    var focused by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(if (focused) focusedScale else 1f, label = "tvscale")
    LaunchedEffect(focused) { if (focused) onFocused?.invoke() }
    Box(
        modifier
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .then(if (focused) Modifier.border(3.dp, MaterialTheme.colorScheme.primary, shape) else Modifier)
            .clip(shape)
            .onFocusChanged { focused = it.isFocused }
            .clickable(source, indication = null, onClick = onClick),
    ) { content(focused) }
}

/** Pill button for TV: tonal at rest, filled with the accent (or [color]) when focused. */
@Composable
fun TvButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    color: Color? = null,
) {
    val cs = MaterialTheme.colorScheme
    FocusBox(onClick, modifier, shape = CircleShape, focusedScale = 1.06f) { focused ->
        val bg = if (focused) (color ?: cs.primary) else cs.surfaceContainerHigh.copy(alpha = 0.92f)
        val fg = if (focused) (if (bg.luminance() > 0.45f) Color(0xFF15120A) else Color.White) else cs.onSurface
        CompositionLocalProvider(LocalContentColor provides fg) {
            Row(
                Modifier.background(bg).padding(horizontal = 24.dp, vertical = 11.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (icon != null) { Icon(icon, null, Modifier.size(20.dp)); Spacer(Modifier.width(8.dp)) }
                ButtonLabel(label, color = fg, style = MaterialTheme.typography.titleSmall)
            }
        }
    }
}

/** Poster card with title under it. [badge] draws over the poster (e.g. a status dot). */
@Composable
fun PosterCard(
    item: MediaItem,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onFocused: (() -> Unit)? = null,
    badge: (@Composable () -> Unit)? = null,
) {
    Column(modifier.width(TvDims.posterW)) {
        FocusBox(onClick, Modifier.width(TvDims.posterW).height(TvDims.posterH), onFocused = onFocused) {
            Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceVariant), contentAlignment = Alignment.Center) {
                if (item.posterUrl != null) {
                    AsyncImage(item.posterUrl, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                } else {
                    Text(item.title, Modifier.padding(8.dp), style = MaterialTheme.typography.labelMedium, maxLines = 4)
                }
                badge?.let { Box(Modifier.fillMaxSize()) { it() } }
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(item.title, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** Full-screen backdrop that fades into the background on the left and bottom, like the TV home screens. */
@Composable
fun Backdrop(url: String?, modifier: Modifier = Modifier) {
    val bg = MaterialTheme.colorScheme.background
    Box(modifier.fillMaxSize()) {
        if (url != null) {
            AsyncImage(url, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize(), alpha = 0.75f)
        }
        // Text sits on the left and bottom, so those parts are (almost) solid background: text stays readable
        // whatever the picture is.
        Box(Modifier.fillMaxSize().background(Brush.horizontalGradient(0.40f to bg.copy(alpha = 0.97f), 0.62f to bg.copy(alpha = 0.75f), 0.90f to bg.copy(alpha = 0f))))
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0.30f to bg.copy(alpha = 0f), 0.60f to bg)))
    }
}

/**
 * Colour for the accent line (year, runtime, rating...). The server colour (gold/blue) reads well on a dark
 * background; on a light theme it's too pale, so use the theme's own strong colour instead.
 */
@Composable
fun metaColor(accent: Color): Color =
    if (MaterialTheme.colorScheme.background.luminance() < 0.3f) accent else MaterialTheme.colorScheme.primary

/** Secondary text: a bit softer than titles but still well above 4.5:1 on the background. */
@Composable
fun softText(): Color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.82f)

/** Section heading above a row. */
@Composable
fun RowTitle(text: String, modifier: Modifier = Modifier) =
    Text(text, modifier.padding(start = TvDims.edge, bottom = 10.dp), style = MaterialTheme.typography.titleMedium)

/** Small coloured dot: green on disk, red missing, grey unmonitored. */
@Composable
fun StatusDot(item: MediaItem) {
    val dot = when {
        !item.monitored && item.missing -> Color(0xFF9E9E9E)
        item.missing -> Color(0xFFE53935)
        else -> return
    }
    Box(Modifier.fillMaxWidth().padding(6.dp), contentAlignment = Alignment.TopEnd) {
        Box(Modifier.size(10.dp).clip(CircleShape).background(dot))
    }
}

val TvRowArrangement = Arrangement.spacedBy(TvDims.rowGap)
fun Dp.half() = this / 2
