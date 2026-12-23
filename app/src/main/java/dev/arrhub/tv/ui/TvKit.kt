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
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import coil3.request.transformations
import androidx.compose.ui.graphics.toArgb
import dev.arrhub.ui.posterStatus
import dev.arrhub.api.MediaItem
import dev.arrhub.ui.ButtonLabel

/** TV sizes, in dp (a 1080p TV is 960 x 540 dp). */
object TvDims {
    val posterW = 129.dp
    val posterH = 193.5.dp
    val rowGap = 18.dp
    val edge = 48.dp
}

/**
 * Something the remote can land on: gets the app's focus ring while focused (the
 * text colour, like every other focusable item on TV, so it shows on any poster or accent fill).
 * Built on plain clickable so it works with the D-pad centre button and Enter.
 */
@Composable
fun FocusBox(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(12.dp),
    focusedScale: Float = 1f,
    onFocused: (() -> Unit)? = null,
    clipContent: Boolean = true,
    content: @Composable (focused: Boolean) -> Unit,
) {
    val source = remember { MutableInteractionSource() }
    // Focus state from the focus system itself, not the interaction flow: a focus gained before the
    // flow collector starts (e.g. requested right as the screen opens) would otherwise never show.
    var focused by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(if (focused) focusedScale else 1f, label = "tvscale")
    LaunchedEffect(focused) { if (focused) onFocused?.invoke() }
    // This draws its own ring, so tvFocusRing() on a surrounding page must not add another.
    val rings = dev.arrhub.tv.LocalTvRingCount.current
    androidx.compose.runtime.DisposableEffect(focused) {
        val counted = focused // a copy: `focused` itself is state and has already changed by onDispose
        if (counted) rings.count.intValue++
        onDispose { if (counted) rings.count.intValue-- }
    }
    Box(
        modifier
            .then(if (focusedScale == 1f) Modifier else Modifier.graphicsLayer { scaleX = scale; scaleY = scale })
            // Ring drawn just outside, with a small gap, so it shows on white pills and bright posters alike.
            .then(if (focused) {
                val ring = MaterialTheme.colorScheme.onSurface
                Modifier.drawBehind {
                    val gap = 3.dp.toPx(); val w = 2.25.dp.toPx()
                    val o = gap + w / 2
                    val outline = shape.createOutline(androidx.compose.ui.geometry.Size(size.width + o * 2, size.height + o * 2), layoutDirection, this)
                    translate(-o, -o) { drawOutline(outline, ring, style = androidx.compose.ui.graphics.drawscope.Stroke(w)) }
                }
            } else Modifier)
            // Rounded corners through the layer's outline instead of a canvas clip: the GPU handles that
            // far more cheaply on slow TVs, where every poster on screen was clipped on every frame.
            .then(if (!clipContent) Modifier else Modifier.graphicsLayer { this.shape = shape; clip = true })
            .onFocusChanged { focused = it.isFocused }
            .clickable(source, indication = null, onClick = onClick),
    ) { content(focused) }
}

/**
 * Pill button for TV: a hairline outline (or filled with [color], e.g. Jellyfin's purple Play, or the
 * accent for the one [primary] action of a screen), the same at rest and in focus; focus adds the app's
 * ring, never a fill, so the colours keep meaning the same thing wherever the remote is.
 */
@Composable
fun TvButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    color: Color? = null,
    /** The screen's main action (Play/Resume): filled with the accent. */
    primary: Boolean = false,
    height: Dp = 45.dp,
) {
    val cs = MaterialTheme.colorScheme
    FocusBox(onClick, modifier, shape = CircleShape) { _ ->
        val bg = when {
            primary -> cs.primary
            color != null -> color
            else -> Color.Transparent
        }
        val fg = when {
            primary || color != null -> if (bg.luminance() > 0.45f) Color(0xFF0B0B10) else Color.White
            else -> cs.onSurface
        }
        CompositionLocalProvider(LocalContentColor provides fg) {
            Row(
                (if (bg == Color.Transparent) Modifier.border(1.dp, cs.outlineVariant, CircleShape) else Modifier.background(bg))
                    .height(height).padding(horizontal = if (height < 45.dp) 16.5.dp else 21.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (icon != null) { Icon(icon, null, Modifier.size(if (primary) 15.dp else 16.5.dp)); Spacer(Modifier.width(7.5.dp)) }
                ButtonLabel(
                    label, color = fg,
                    style = MaterialTheme.typography.titleSmall.copy(
                        fontSize = if (height < 45.dp) 13.5.sp else 14.25.sp,
                        fontWeight = if (primary) androidx.compose.ui.text.font.FontWeight.Bold else androidx.compose.ui.text.font.FontWeight.SemiBold,
                    ),
                )
            }
        }
    }
}

/** Small grey heading over a part of a TV page ("Queue", "Calendar", "Add"). */
@Composable
fun TvLabel(text: String, modifier: Modifier = Modifier) = Text(
    text, modifier, maxLines = 1, overflow = TextOverflow.Ellipsis,
    style = MaterialTheme.typography.titleSmall.copy(fontSize = 13.5.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold),
    color = MaterialTheme.colorScheme.onSurfaceVariant,
)

/** "2024 · Downloaded": the line under a poster. */
fun posterStatus(item: MediaItem): String =
    listOfNotNull(item.year?.takeIf { it > 0 }?.toString(), posterStatus(item)).joinToString(" · ")

/** Poster card with title under it. [badge] draws over the poster (e.g. a status dot). */
@Composable
fun PosterCard(
    item: MediaItem,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onFocused: (() -> Unit)? = null,
    badge: (@Composable () -> Unit)? = null,
    width: Dp = TvDims.posterW,
    height: Dp = width * 1.5f,
    /** Grey line under the title (year and status); none when null. */
    status: String? = null,
    /** The status in the accent colour, while it downloads. */
    highlight: Boolean = false,
) {
    // Performance on slow TVs (Chromecast): no clipping and no fill under the picture. The rounded corners
    // are painted into the poster once when it loads (BakedPoster), so each frame draws one opaque image per
    // poster; clipping every poster to rounded corners cost the Chromecast's GPU about 2 ms a frame.
    val cs = MaterialTheme.colorScheme
    Column(modifier.width(width)) {
        FocusBox(onClick, Modifier.width(width).height(height), shape = RoundedCornerShape(9.dp), onFocused = onFocused, clipContent = false) {
            BakedImage(item.posterUrl, width, height, 9.dp, item.title)
            badge?.let { Box(Modifier.fillMaxSize()) { it() } }
        }
        Spacer(Modifier.height(9.dp))
        dev.arrhub.ui.SlimText(item.title, 13.5.sp, androidx.compose.ui.text.font.FontWeight.SemiBold)
        if (!status.isNullOrEmpty()) dev.arrhub.ui.SlimText(
            status, 11.25.sp, androidx.compose.ui.text.font.FontWeight.Medium, if (highlight) cs.primary else cs.onSurfaceVariant, Modifier.padding(top = 3.dp),
        )
    }
}

/**
 * A picture at exactly this size with its rounded corners painted in when it loads (see [BakedPoster]), so a
 * slow TV draws one opaque image and clips nothing. Without a picture: [label] on the panel colour.
 */
@Composable
fun BakedImage(url: String?, width: Dp, height: Dp, corner: Dp, label: String = "", big: Boolean = false) {
    val bg = MaterialTheme.colorScheme.background
    val fill = MaterialTheme.colorScheme.surfaceVariant
    val density = androidx.compose.ui.platform.LocalDensity.current
    val ctx = androidx.compose.ui.platform.LocalContext.current
    if (url == null) {
        Box(Modifier.size(width, height).background(fill, RoundedCornerShape(corner)), contentAlignment = Alignment.Center) {
            dev.arrhub.ui.SlimText(label, if (big) 22.sp else 12.sp, androidx.compose.ui.text.font.FontWeight.SemiBold, MaterialTheme.colorScheme.onSurfaceVariant, Modifier.padding(8.dp), maxLines = 4)
        }
        return
    }
    val request = remember(url, bg, density, width, height) {
        val w = with(density) { width.roundToPx() }; val h = with(density) { height.roundToPx() }
        coil3.request.ImageRequest.Builder(ctx).data(url).size(w, h)
            .transformations(BakedPoster(bg.toArgb(), with(density) { corner.toPx() }))
            .build()
    }
    val placeholder = remember(fill, density, corner) { RoundRectPainter(fill, with(density) { corner.toPx() }) }
    AsyncImage(request, null, contentScale = ContentScale.FillBounds, placeholder = placeholder, error = placeholder, modifier = Modifier.size(width, height))
}

/** Section heading above a row. */
@Composable
fun RowTitle(text: String, modifier: Modifier = Modifier) =
    TvLabel(text, modifier.padding(start = TvDims.edge))

/** The scheme is accent-tinted at the source now (Theme.kt schemeFrom), for phones and TVs alike. */
fun tvTinted(cs: androidx.compose.material3.ColorScheme): androidx.compose.material3.ColorScheme = cs

/** A filled rounded rectangle, for poster placeholders (drawn directly: no clipping). */
internal class RoundRectPainter(private val color: Color, private val radius: Float) : androidx.compose.ui.graphics.painter.Painter() {
    override val intrinsicSize = androidx.compose.ui.geometry.Size.Unspecified
    override fun androidx.compose.ui.graphics.drawscope.DrawScope.onDraw() {
        drawRoundRect(color, cornerRadius = androidx.compose.ui.geometry.CornerRadius(radius, radius))
    }
}

/**
 * Crops the poster to exactly the card's size and rounds its corners by painting them in the page's
 * background colour, so the card needs no clipping and the result is opaque (drawn without blending).
 */
internal class BakedPoster(private val bg: Int, private val radius: Float) : coil3.transform.Transformation() {
    override val cacheKey = "tv-poster-v1-$bg-$radius"
    override suspend fun transform(input: android.graphics.Bitmap, size: coil3.size.Size): android.graphics.Bitmap {
        val w = (size.width as? coil3.size.Dimension.Pixels)?.px ?: input.width
        val h = (size.height as? coil3.size.Dimension.Pixels)?.px ?: input.height
        val out = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888)
        val c = android.graphics.Canvas(out)
        c.drawColor(bg or 0xFF000000.toInt())
        val scale = maxOf(w.toFloat() / input.width, h.toFloat() / input.height)
        val dw = input.width * scale; val dh = input.height * scale
        val paint = android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG or android.graphics.Paint.ANTI_ALIAS_FLAG)
        paint.shader = android.graphics.BitmapShader(input, android.graphics.Shader.TileMode.CLAMP, android.graphics.Shader.TileMode.CLAMP).apply {
            setLocalMatrix(android.graphics.Matrix().apply { setScale(scale, scale); postTranslate((w - dw) / 2f, (h - dh) / 2f) })
        }
        c.drawRoundRect(0f, 0f, w.toFloat(), h.toFloat(), radius, radius, paint)
        out.setHasAlpha(false)
        return if (android.os.Build.VERSION.SDK_INT >= 26) out.copy(android.graphics.Bitmap.Config.HARDWARE, false)?.also { out.recycle() } ?: out else out
    }
}
