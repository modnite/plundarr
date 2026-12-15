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
 * Something the remote can land on: grows a little and gets the app's focus ring while focused (the
 * text colour, like every other focusable item on TV, so it shows on any poster or accent fill).
 * Built on plain clickable so it works with the D-pad centre button and Enter.
 */
@Composable
fun FocusBox(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(12.dp),
    focusedScale: Float = 1.08f,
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
            .graphicsLayer { scaleX = scale; scaleY = scale }
            // Ring drawn just outside, with a small gap, so it shows on white pills and bright posters alike.
            .then(if (focused) {
                val ring = MaterialTheme.colorScheme.onSurface
                Modifier.drawBehind {
                    val gap = 4.dp.toPx(); val w = 3.dp.toPx()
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
 * ring and a slight grow, never a fill, so the colours keep meaning the same thing wherever the remote is.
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
) {
    val cs = MaterialTheme.colorScheme
    FocusBox(onClick, modifier, shape = CircleShape, focusedScale = 1.06f) { focused ->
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
                    .padding(horizontal = 24.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (icon != null) { Icon(icon, null, Modifier.size(20.dp)); Spacer(Modifier.width(8.dp)) }
                ButtonLabel(label, color = fg, style = MaterialTheme.typography.titleSmall.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold))
            }
        }
    }
}

/** Filter chip for TV: the chosen one inverted (text colour fill), the others a hairline outline. */
@Composable
fun TvChip(label: String, selected: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val cs = MaterialTheme.colorScheme
    FocusBox(onClick, modifier, shape = CircleShape, focusedScale = 1.05f) {
        Box(
            (if (selected) Modifier.background(cs.onSurface) else Modifier.border(1.dp, cs.outlineVariant, CircleShape))
                .height(36.dp).padding(horizontal = 16.dp),
            contentAlignment = Alignment.Center,
        ) {
            ButtonLabel(
                label, color = if (selected) cs.surface else cs.onSurface,
                style = MaterialTheme.typography.titleSmall.copy(
                    fontSize = 14.sp,
                    fontWeight = if (selected) androidx.compose.ui.text.font.FontWeight.Bold else androidx.compose.ui.text.font.FontWeight.Medium,
                ),
            )
        }
    }
}

/** Small grey heading over a part of a TV page ("Queue", "Calendar", "Add"). */
@Composable
fun TvLabel(text: String, modifier: Modifier = Modifier) = Text(
    text, modifier, maxLines = 1, overflow = TextOverflow.Ellipsis,
    style = MaterialTheme.typography.titleSmall.copy(fontSize = 14.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold),
    color = MaterialTheme.colorScheme.onSurfaceVariant,
)

/** "2024 · Downloaded": the line under a poster. */
fun posterStatus(item: MediaItem): String =
    listOfNotNull(item.year?.takeIf { it > 0 }?.toString(), item.status.takeIf { it.isNotBlank() }).joinToString(" · ")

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
) {
    // Performance on slow TVs (Chromecast): no clipping and no fill under the picture. The rounded corners
    // are painted into the poster once when it loads (BakedPoster), so each frame draws one opaque image per
    // poster; clipping every poster to rounded corners cost the Chromecast's GPU about 2 ms a frame.
    val shape = RoundedCornerShape(10.dp)
    val bg = MaterialTheme.colorScheme.background
    val fill = MaterialTheme.colorScheme.surfaceVariant
    val density = androidx.compose.ui.platform.LocalDensity.current
    val ctx = androidx.compose.ui.platform.LocalContext.current
    Column(modifier.width(width)) {
        FocusBox(onClick, Modifier.width(width).height(height), shape = shape, focusedScale = 1.05f, onFocused = onFocused, clipContent = false) {
            val url = item.posterUrl
            if (url != null) {
                val request = remember(url, bg, density, width, height) {
                    val w = with(density) { width.roundToPx() }; val h = with(density) { height.roundToPx() }
                    coil3.request.ImageRequest.Builder(ctx).data(url).size(w, h)
                        .transformations(BakedPoster(bg.toArgb(), with(density) { 10.dp.toPx() }))
                        .build()
                }
                val placeholder = remember(fill, density) { RoundRectPainter(fill, with(density) { 10.dp.toPx() }) }
                AsyncImage(request, null, contentScale = ContentScale.FillBounds, placeholder = placeholder, error = placeholder, modifier = Modifier.fillMaxSize())
            } else {
                Box(Modifier.fillMaxSize().background(fill, shape), contentAlignment = Alignment.Center) {
                    Text(item.title, Modifier.padding(8.dp), style = MaterialTheme.typography.labelMedium, maxLines = 4)
                }
            }
            badge?.let { Box(Modifier.fillMaxSize()) { it() } }
        }
        Spacer(Modifier.height(14.dp))
        Text(
            item.title, maxLines = 1, overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.titleSmall.copy(fontSize = 14.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold),
        )
        if (!status.isNullOrEmpty()) Text(
            status, maxLines = 1, overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp), color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** Full-screen backdrop that fades into the background on the left and bottom, like the TV home screens. */
@Composable
fun Backdrop(url: String?, modifier: Modifier = Modifier) {
    val bg = MaterialTheme.colorScheme.background
    if (url == null) { Box(modifier.fillMaxSize()); return }
    // Text sits on the left and bottom, so those parts are solid background and only the top-right 60% x 60%
    // shows the picture. Performance on slow TVs (Chromecast): the dimming and both fades are painted into the
    // picture once, when it loads (BakedBackdrop), so each frame draws one opaque image with no blending and
    // no extra layer. Drawing the fades live cost the Chromecast's GPU about 3.5 ms of every 16 ms frame.
    androidx.compose.foundation.layout.BoxWithConstraints(modifier.fillMaxSize()) {
        val density = androidx.compose.ui.platform.LocalDensity.current
        val ctx = androidx.compose.ui.platform.LocalContext.current
        val w = with(density) { maxWidth.roundToPx() }
        val h = with(density) { maxHeight.roundToPx() }
        val request = remember(url, w, h, bg) {
            coil3.request.ImageRequest.Builder(ctx).data(url).size(w, h)
                .transformations(BakedBackdrop(bg.toArgb()))
                .build()
        }
        AsyncImage(
            request, null, contentScale = ContentScale.FillBounds,
            modifier = Modifier.align(Alignment.TopEnd).fillMaxWidth(BakedBackdrop.SHOWN).fillMaxHeight(BakedBackdrop.SHOWN),
        )
    }
}

/**
 * Crops the picture as it would fill the whole screen, keeps only the top-right part that shows, and paints
 * the background colour, the 75% dimming and the left/bottom fades into it. The result is opaque.
 */
private class BakedBackdrop(private val bg: Int) : coil3.transform.Transformation() {
    companion object { const val SHOWN = 0.60f }
    override val cacheKey = "tv-backdrop-v1-$bg"
    override suspend fun transform(input: android.graphics.Bitmap, size: coil3.size.Size): android.graphics.Bitmap {
        val fw = (size.width as? coil3.size.Dimension.Pixels)?.px ?: input.width
        val fh = (size.height as? coil3.size.Dimension.Pixels)?.px ?: input.height
        val ow = (fw * SHOWN).toInt().coerceAtLeast(1); val oh = (fh * SHOWN).toInt().coerceAtLeast(1)
        val out = android.graphics.Bitmap.createBitmap(ow, oh, android.graphics.Bitmap.Config.ARGB_8888)
        val c = android.graphics.Canvas(out)
        c.drawColor(bg or 0xFF000000.toInt())
        c.translate(-(fw - ow).toFloat(), 0f) // work in full-screen coordinates
        val scale = maxOf(fw.toFloat() / input.width, fh.toFloat() / input.height)
        val dw = input.width * scale; val dh = input.height * scale
        val dst = android.graphics.RectF((fw - dw) / 2f, (fh - dh) / 2f, (fw + dw) / 2f, (fh + dh) / 2f)
        c.drawBitmap(input, null, dst, android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG).apply { alpha = 191 })
        fun a(alpha: Float) = (bg and 0xFFFFFF) or ((alpha * 255).toInt() shl 24)
        val clamp = android.graphics.Shader.TileMode.CLAMP
        val p = android.graphics.Paint()
        p.shader = android.graphics.LinearGradient(0f, 0f, fw.toFloat(), 0f,
            intArrayOf(a(.97f), a(.97f), a(.75f), a(0f), a(0f)), floatArrayOf(0f, .40f, .62f, .90f, 1f), clamp)
        c.drawRect(0f, 0f, fw.toFloat(), fh.toFloat(), p)
        p.shader = android.graphics.LinearGradient(0f, 0f, 0f, fh.toFloat(),
            intArrayOf(a(0f), a(0f), a(1f), a(1f)), floatArrayOf(0f, .30f, .60f, 1f), clamp)
        c.drawRect(0f, 0f, fw.toFloat(), fh.toFloat(), p)
        out.setHasAlpha(false) // drawn without blending
        // Upload to the GPU now, off the UI's render thread, instead of on the first frame that shows it.
        return if (android.os.Build.VERSION.SDK_INT >= 26) out.copy(android.graphics.Bitmap.Config.HARDWARE, false)?.also { out.recycle() } ?: out else out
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
    Text(text, modifier.padding(start = TvDims.edge, bottom = 10.dp), style = MaterialTheme.typography.titleLarge.copy(fontSize = 18.sp))

/** Small coloured dot: green on disk, red missing, grey unmonitored. */
@Composable
fun StatusDot(item: MediaItem) {
    val dot = when {
        !item.monitored && item.missing -> Color(0xFF9E9E9E)
        item.missing -> Color(0xFFE53935)
        else -> return
    }
    Box(Modifier.fillMaxWidth().padding(6.dp), contentAlignment = Alignment.TopEnd) {
        Box(Modifier.size(10.dp).background(dot, CircleShape))
    }
}

val TvRowArrangement = Arrangement.spacedBy(TvDims.rowGap)
fun Dp.half() = this / 2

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
