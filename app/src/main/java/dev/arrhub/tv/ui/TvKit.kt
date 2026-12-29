package dev.arrhub.tv.ui

import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import dev.arrhub.ui.glassSource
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
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import dev.arrhub.tv.tvPicture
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
import dev.arrhub.ui.fitWidth
import dev.arrhub.ui.posterStatus
import dev.arrhub.api.MediaItem
import dev.arrhub.ui.ButtonLabel

/** TV sizes, in dp (a 1080p TV is 960 x 540 dp), as drawn. */
object TvDims {
    val posterW = 134.dp
    val posterH = 200.dp
    val gap = 12.dp
    val edge = 48.dp
}

/**
 * Something the remote can land on: turns flat white with dark text while focused, pictures inside keeping
 * their colours (see drawHighlighted). [outset] lets the white reach past the content, for a poster with its title.
 * Built on plain clickable so it works with the D-pad centre button and Enter.
 */
@Composable
fun FocusBox(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(dev.arrhub.tv.TvCorner),
    onFocused: (() -> Unit)? = null,
    clipContent: Boolean = true,
    outset: Dp = 0.dp,
    enabled: Boolean = true,
    /** The content shows by itself where the remote is. */
    plain: Boolean = false,
    content: @Composable (focused: Boolean) -> Unit,
) {
    val source = remember { MutableInteractionSource() }
    // Focus state from the focus system itself, not the interaction flow: a focus gained before the
    // flow collector starts (e.g. requested right as the screen opens) would otherwise never show.
    var focused by remember { mutableStateOf(false) }
    LaunchedEffect(focused) { if (focused) onFocused?.invoke() }
    // This highlights itself, so tvFocusRing() on a surrounding page must not do it again.
    val rings = dev.arrhub.tv.LocalTvRingCount.current
    androidx.compose.runtime.DisposableEffect(focused) {
        val counted = focused // a copy: `focused` itself is state and has already changed by onDispose
        if (counted) rings.count.intValue++
        onDispose { if (counted) rings.count.intValue-- }
    }
    val fill = dev.arrhub.tv.tvHighlight(MaterialTheme.colorScheme)
    val self = remember { arrayOfNulls<androidx.compose.ui.layout.LayoutCoordinates>(1) }
    Box(
        modifier
            .onPlaced { self[0] = it }
            .drawWithContent {
                if (!focused || plain) { drawContent(); return@drawWithContent }
                val o = outset.toPx()
                val outline = shape.createOutline(androidx.compose.ui.geometry.Size(size.width + o * 2, size.height + o * 2), layoutDirection, this)
                val item = androidx.compose.ui.graphics.Path().apply { addPath(when (outline) { is androidx.compose.ui.graphics.Outline.Rectangle -> androidx.compose.ui.graphics.Path().apply { addRect(outline.rect) }; is androidx.compose.ui.graphics.Outline.Rounded -> androidx.compose.ui.graphics.Path().apply { addRoundRect(outline.roundRect) }; is androidx.compose.ui.graphics.Outline.Generic -> outline.path }); translate(androidx.compose.ui.geometry.Offset(-o, -o)) }
                with(dev.arrhub.tv.Highlight) { draw(item, fill, rings, self[0]) }
            }
            // Rounded corners through the layer's outline instead of a canvas clip: the GPU handles that
            // far more cheaply on slow TVs, where every poster on screen was clipped on every frame.
            .then(if (!clipContent) Modifier else Modifier.graphicsLayer { this.shape = shape; clip = true })
            .then(if (enabled) Modifier else Modifier.graphicsLayer { alpha = 0.4f })
            .onFocusChanged { focused = it.isFocused }
            .clickable(source, indication = null, enabled = enabled, onClick = onClick),
    ) { content(focused) }
}

/**
 * Button for TV: glass with a white label; white with a dark label when the remote is on it. Every button looks the same
 * at rest, the page's main one ([primary]) too, so white always means "the remote is here". From 50 high it is the big one.
 */
@Composable
fun TvButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    /** The page's main action (Play/Resume): a little larger. */
    primary: Boolean = false,
    height: Dp = 42.dp,
    enabled: Boolean = true,
    after: ImageVector? = null,
    pad: Dp? = null,
) {
    val big = height >= 50.dp
    dev.arrhub.ui.GlassButton(
        label, onClick, modifier, icon, false, enabled, height, if (big) 16.dp else 13.dp,
        if (!big) 15.5.sp else if (primary) 18.sp else 17.sp, if (big) 20.dp else 17.dp, if (big && pad == null) 10.dp else 7.dp, pad ?: if (big) 18.dp else 14.dp, after,
    )
}

/** One of several pages or seasons: plain words, the current one white and bolder. */
@Composable
fun TvTab(label: String, selected: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier, size: androidx.compose.ui.unit.TextUnit = 17.sp, pad: Dp = 14.dp, quiet: Color = MaterialTheme.colorScheme.onSurfaceVariant, after: (@Composable () -> Unit)? = null) {
    val cs = MaterialTheme.colorScheme
    FocusBox(onClick, modifier, shape = RoundedCornerShape(13.dp), clipContent = false) { focused ->
        Row(
            Modifier.height(42.dp).padding(horizontal = pad).semantics { this.selected = selected },
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            // Highlighted, every word is full strength.
            SteadyLabel(label, size, selected || focused, if (focused || selected) cs.onSurface else quiet)
            after?.invoke()
        }
    }
}

/** A word that keeps its width when it gets bolder. */
@Composable
fun SteadyLabel(text: String, size: androidx.compose.ui.unit.TextUnit, bold: Boolean, color: Color = LocalContentColor.current, modifier: Modifier = Modifier) {
    val style = MaterialTheme.typography.labelLarge.copy(fontSize = size)
    Box(modifier, contentAlignment = Alignment.Center) {
        ButtonLabel(text, Modifier.graphicsLayer { alpha = 0f }.clearAndSetSemantics {}, style = style.copy(fontWeight = FontWeight.SemiBold))
        ButtonLabel(text, color = color, style = style.copy(fontWeight = if (bold) FontWeight.SemiBold else FontWeight.Medium))
    }
}

/** Heading over a part of a TV page ("Downloading", "Recently added"). */
@Composable
fun TvLabel(text: String, modifier: Modifier = Modifier) =
    dev.arrhub.ui.SlimText(text, 17.sp, FontWeight.Medium, modifier = modifier, fit = true)

/** "2024 · Downloaded": the line under a poster. */
fun posterStatus(item: MediaItem): String =
    listOfNotNull(item.year?.takeIf { it > 0 }?.toString(), posterStatus(item)).joinToString(" · ")

/** Poster card with title under it. [badge] draws over the poster (e.g. a tick). */
@Composable
fun PosterCard(
    item: MediaItem,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onFocused: (() -> Unit)? = null,
    badge: (@Composable () -> Unit)? = null,
    width: Dp = TvDims.posterW,
    height: Dp = TvDims.posterH,
    /** Line under the title; none when null. */
    status: String? = null,
) = PictureCard(item.posterUrl, item.title, status.orEmpty(), width, height, onClick, modifier, onFocused, badge = badge)

/**
 * A picture with its name and a line under it. With the remote on it the three sit on a white card, and the picture
 * grows to the card's edges. [progress] draws how far it was watched over the picture's foot.
 */
@Composable
fun PictureCard(
    url: String?, title: String, sub: String, width: Dp, height: Dp, onClick: () -> Unit, modifier: Modifier = Modifier,
    onFocused: (() -> Unit)? = null, progress: Float? = null, label: String = title, badge: (@Composable () -> Unit)? = null,
) {
    val cs = MaterialTheme.colorScheme
    val wide = width > height
    val out = if (width > 220.dp) 10.dp else 8.dp
    val up = 8.dp
    val fill = dev.arrhub.tv.tvHighlight(cs)
    val ink = if (fill.luminance() > 0.5f) Color(0xFF0A0A0A) else Color.White
    val quiet = if (fill.luminance() > 0.5f) Color(0xFF444444) else Color(0xFFD2D2D6)
    val loud = sub.startsWith("Downloading") || dev.arrhub.api.isStep(sub) || sub == "Missing" || sub.endsWith("left")
    FocusBox(onClick, modifier.width(width), onFocused = onFocused, clipContent = false, plain = true) { focused ->
        Column(if (!focused) Modifier else Modifier.drawBehind {
            drawRoundRect(fill, androidx.compose.ui.geometry.Offset(-out.toPx(), -up.toPx()), androidx.compose.ui.geometry.Size(size.width + 2 * out.toPx(), size.height + up.toPx() + 9.dp.toPx()), androidx.compose.ui.geometry.CornerRadius(16.dp.toPx()))
        }) {
            Box(Modifier.size(width, height)) {
                CardPicture(url, width, height, if (wide) 14.dp else 12.dp, label, focused, out, up)
                if (progress != null) dev.arrhub.ui.SlimBar(progress, Modifier.align(Alignment.BottomCenter).padding(horizontal = 12.dp, vertical = 9.dp), 5.dp)
                badge?.let { Box(Modifier.fillMaxSize()) { it() } }
            }
            Spacer(Modifier.height(8.dp))
            dev.arrhub.ui.SlidingName(title, if (width > 220.dp) 18.sp else if (wide) 17.sp else 15.5.sp, color = if (focused) ink else cs.onSurface, weight = if (focused) FontWeight.SemiBold else FontWeight.Medium, run = focused)
            if (sub.isNotEmpty()) dev.arrhub.ui.SlimText(sub, if (wide) 15.sp else 14.sp, FontWeight.Normal, if (focused) quiet else if (loud) cs.onSurface else cs.onSurfaceVariant, Modifier.padding(top = 1.dp), fit = true)
        }
    }
}

/**
 * The picture of a [PictureCard]. Performance on slow TVs (Chromecast): nothing is clipped at rest. The corners are painted
 * over in the page's colour, so each frame draws one opaque picture and four small corners.
 */
@Composable
private fun CardPicture(url: String?, width: Dp, height: Dp, corner: Dp, label: String, focused: Boolean, out: Dp, up: Dp) {
    val cs = MaterialTheme.colorScheme
    val bg = cs.background
    val density = androidx.compose.ui.platform.LocalDensity.current
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val empty = cs.surfaceVariant
    Box(
        Modifier.size(width, height).drawWithCache {
            val r = androidx.compose.ui.geometry.CornerRadius(corner.toPx())
            val corners = androidx.compose.ui.graphics.Path().apply {
                fillType = androidx.compose.ui.graphics.PathFillType.EvenOdd
                addRect(androidx.compose.ui.geometry.Rect(-1f, -1f, size.width + 1f, size.height + 1f))
                addRoundRect(androidx.compose.ui.geometry.RoundRect(0f, 0f, size.width, size.height, r))
            }
            val o = out.toPx(); val u = up.toPx()
            val top = androidx.compose.ui.geometry.CornerRadius(16.dp.toPx())
            val card = androidx.compose.ui.graphics.Path().apply {
                addRoundRect(androidx.compose.ui.geometry.RoundRect(androidx.compose.ui.geometry.Rect(-o, -u, size.width + o, size.height + 2.dp.toPx()), topLeft = top, topRight = top))
            }
            val grow = maxOf((size.width + 2 * o) / size.width, (size.height + u + 2.dp.toPx()) / size.height)
            onDrawWithContent {
                if (!focused) { drawContent(); drawPath(corners, bg) }
                else clipPath(card) { scale(grow, pivot = androidx.compose.ui.geometry.Offset(size.width / 2, u / (grow - 1f))) { this@onDrawWithContent.drawContent() } }
            }
        },
        contentAlignment = Alignment.Center,
    ) {
        if (url == null) Box(Modifier.fillMaxSize().background(empty), contentAlignment = Alignment.Center) {
            dev.arrhub.ui.SlimText(label, 14.sp, FontWeight.Medium, cs.onSurfaceVariant, Modifier.padding(10.dp), maxLines = 4)
        } else {
            val request = remember(url, bg, density, width, height) {
                val w = with(density) { width.roundToPx() }; val h = with(density) { height.roundToPx() }
                coil3.request.ImageRequest.Builder(ctx).data(url).size(w, h).transformations(BakedPoster(bg.toArgb(), 0f)).build()
            }
            val holder = remember(empty) { androidx.compose.ui.graphics.painter.ColorPainter(empty) }
            AsyncImage(request, null, contentScale = ContentScale.FillBounds, placeholder = holder, error = holder, modifier = Modifier.fillMaxSize())
        }
    }
}

/** A picture at exactly this size with rounded corners, opaque (see [CardPicture]). It keeps its colours under the highlight. */
@Composable
fun BakedImage(url: String?, width: Dp, height: Dp, corner: Dp, label: String = "") =
    Box(Modifier.tvPicture(corner).clip(RoundedCornerShape(corner))) { CardPicture(url, width, height, corner, label, false, 0.dp, 0.dp) }

/** How the artwork beside a page fades into it: at the top, and towards the foot. */
enum class ArtFade(internal val top: Float, internal val stops: List<Pair<Float, Float>>) {
    LIBRARY(0.6f, listOf(0.34f to 0f, 0.60f to 0.8f, 1f to 1f)),
    TITLE(0.53f, listOf(0.55f to 0f, 1f to 0.6f)),
    SHOW(0f, listOf(0.25f to 0f, 0.62f to 0.87f, 1f to 1f)),
    COLLECTION(0f, listOf(0.30f to 0f, 0.55f to 0.8f, 1f to 1f)),
    WHOLE(0f, listOf(0f to 0f, 1f to 0f)),
}

/**
 * The artwork along the right of a page, melting into its ground. The fades are painted into the picture once when it loads,
 * so a slow TV draws one opaque picture a frame. Glass in [content] picks up the colours behind it.
 */
@Composable
fun TvArt(url: String?, fade: ArtFade, modifier: Modifier = Modifier, shift: () -> Float = { 0f }, content: @Composable () -> Unit) {
    val bg = MaterialTheme.colorScheme.background.toArgb()
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val density = androidx.compose.ui.platform.LocalDensity.current
    val art = remember(url) { dev.arrhub.ui.GlassArt() }
    Box(modifier.fillMaxSize()) {
        if (url != null) {
            val whole = fade == ArtFade.WHOLE
            val w = if (whole) 960.dp else 730.dp
            val bake = remember(url, fade, bg) { SideArt(url, bg, fade) }
            val request = remember(bake, density) {
                coil3.request.ImageRequest.Builder(ctx).data(url).size(with(density) { w.roundToPx() }, with(density) { 540.dp.roundToPx() }).transformations(bake).build()
            }
            AsyncImage(
                request, null, contentScale = ContentScale.FillBounds, onSuccess = { art.image = SideArt.soft[bake.cacheKey] },
                modifier = Modifier.align(Alignment.TopEnd).size(w, 540.dp).graphicsLayer { translationY = -shift().coerceAtMost(size.height); alpha = if (shift() >= size.height) 0f else 1f }.glassSource(art),
            )
        }
        CompositionLocalProvider(dev.arrhub.ui.LocalGlassArt provides art) { content() }
    }
}

/** Section heading above a row. */
@Composable
fun RowTitle(text: String, modifier: Modifier = Modifier) = TvLabel(text, modifier.padding(start = TvDims.edge))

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

/** Crops artwork for [TvArt] and paints its fades in, keeping a softened copy for the glass over it. */
internal class SideArt(url: String, private val bg: Int, private val fade: ArtFade) : coil3.transform.Transformation() {
    override val cacheKey = "side-v1-$bg-$fade-$url"
    override suspend fun transform(input: android.graphics.Bitmap, size: coil3.size.Size): android.graphics.Bitmap {
        val w = (size.width as? coil3.size.Dimension.Pixels)?.px ?: input.width
        val h = (size.height as? coil3.size.Dimension.Pixels)?.px ?: input.height
        val out = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888)
        val c = android.graphics.Canvas(out)
        c.drawColor(bg or 0xFF000000.toInt())
        val k = maxOf(w.toFloat() / input.width, h.toFloat() / input.height)
        val dw = input.width * k
        val x = (w - dw) * if (fade == ArtFade.SHOW) 0.2f else 0.38f
        c.drawBitmap(input, null, android.graphics.RectF(x, 0f, x + dw, input.height * k), android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG))
        fun veil(x1: Float, y1: Float, stops: List<Pair<Float, Float>>) {
            val p = android.graphics.Paint(android.graphics.Paint.DITHER_FLAG)
            val ink = bg and 0xFFFFFF
            p.shader = android.graphics.LinearGradient(0f, 0f, x1, y1, stops.map { (it.second * 255).toInt() shl 24 or ink }.toIntArray(), stops.map { it.first }.toFloatArray(), android.graphics.Shader.TileMode.CLAMP)
            c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p)
        }
        if (fade == ArtFade.WHOLE) veil(w.toFloat(), 0f, listOf(0f to 0.87f, 0.55f to 0.4f, 1f to 0f))
        else {
            veil(w.toFloat(), 0f, listOf(0f to 1f, 0.18f to 0.67f, 0.48f to 0f, 1f to 0f))
            if (fade == ArtFade.SHOW) veil(w.toFloat(), 0f, listOf(0f to 0.73f, 0.08f to 0.73f, 0.67f to 0f, 1f to 0f))
            if (fade.top > 0f) veil(0f, h.toFloat(), listOf(0f to fade.top, 0.24f to 0f, 1f to 0f))
            veil(0f, h.toFloat(), listOf(0f to 0f) + fade.stops)
        }
        soft[cacheKey] = dev.arrhub.ui.soften(out, 2)
        out.setHasAlpha(false)
        return if (android.os.Build.VERSION.SDK_INT >= 26) out.copy(android.graphics.Bitmap.Config.HARDWARE, false)?.also { out.recycle() } ?: out else out
    }
    companion object {
        val soft: MutableMap<String, androidx.compose.ui.graphics.ImageBitmap> = java.util.Collections.synchronizedMap(
            object : LinkedHashMap<String, androidx.compose.ui.graphics.ImageBitmap>(32, 0.75f, true) {
                override fun removeEldestEntry(e: MutableMap.MutableEntry<String, androidx.compose.ui.graphics.ImageBitmap>?) = size > 40
            },
        )
    }
}
