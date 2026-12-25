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

/** TV sizes, in dp (a 1080p TV is 960 x 540 dp). */
object TvDims {
    val posterW = 129.dp
    val posterH = 193.5.dp
    val rowGap = 18.dp
    val edge = 48.dp
    /** How far the white card of a highlighted poster reaches past it. */
    val card = 8.dp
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
                if (!focused) { drawContent(); return@drawWithContent }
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
 * Button for TV: a flat dark rectangle with a white label; white with a dark label when the remote is on it.
 * Every button looks the same at rest, the page's main one ([primary]) too, so white always means "the remote is here".
 */
@Composable
fun TvButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    /** A colour for the label, e.g. red for something that deletes. */
    color: Color? = null,
    /** The page's main action (Play/Resume): bold label. */
    primary: Boolean = false,
    height: Dp = 40.dp,
    enabled: Boolean = true,
) {
    val cs = MaterialTheme.colorScheme
    val fg = color ?: cs.onSurface
    FocusBox(onClick, modifier, enabled = enabled) { _ ->
        CompositionLocalProvider(LocalContentColor provides fg) {
            Row(
                Modifier.background(cs.surfaceVariant).height(height).padding(horizontal = if (height > 44.dp) 22.dp else 16.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (icon != null) Icon(icon, null, Modifier.size(17.dp))
                ButtonLabel(
                    label, color = fg,
                    style = MaterialTheme.typography.titleSmall.copy(
                        fontSize = if (height > 44.dp) 16.5.sp else 15.sp,
                        fontWeight = if (primary) androidx.compose.ui.text.font.FontWeight.Bold else androidx.compose.ui.text.font.FontWeight.SemiBold,
                    ),
                )
            }
        }
    }
}

/** One of several pages or seasons: plain text, the current one bright with a line under it. */
@Composable
fun TvTab(label: String, selected: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier, icon: ImageVector? = null, size: androidx.compose.ui.unit.TextUnit = 16.sp, pad: Dp = 12.dp, after: (@Composable () -> Unit)? = null) {
    val cs = MaterialTheme.colorScheme
    val fg = if (selected) cs.onSurface else cs.onSurfaceVariant
    val line = dev.arrhub.ui.LocalAccent.current
    FocusBox(onClick, modifier, clipContent = false) { focused ->
        Row(
            Modifier.drawBehind { if (selected && !focused) drawRect(line, androidx.compose.ui.geometry.Offset(0f, this.size.height - 3.dp.toPx()), androidx.compose.ui.geometry.Size(this.size.width, 3.dp.toPx())) }
                .height(if (size.value > 17f) 42.dp else 40.dp).padding(horizontal = pad)
                .semantics { this.selected = selected },
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (icon != null) Icon(icon, null, Modifier.size(18.dp), tint = fg)
            // Highlighted, every tab is full strength.
            ButtonLabel(
                label, color = if (focused) cs.onSurface else fg,
                style = MaterialTheme.typography.titleSmall.copy(fontSize = size, fontWeight = if (selected) androidx.compose.ui.text.font.FontWeight.Bold else androidx.compose.ui.text.font.FontWeight.SemiBold),
            )
            after?.invoke()
        }
    }
}

/** Small grey heading over a part of a TV page ("Downloading", "Coming up", "Add"). */
@Composable
fun TvLabel(text: String, modifier: Modifier = Modifier) = Text(
    text, modifier, maxLines = 1, overflow = TextOverflow.Ellipsis,
    style = MaterialTheme.typography.titleSmall.copy(fontSize = 15.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold),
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
    // Picture and words are one thing to the remote: highlighted, they sit on a white card.
    FocusBox(onClick, modifier.width(width), shape = RoundedCornerShape(14.dp), onFocused = onFocused, clipContent = false, outset = TvDims.card) { Column {
        Box(Modifier.width(width).height(height)) {
            BakedImage(item.posterUrl, width, height, 9.dp, item.title)
            badge?.let { Box(Modifier.fillMaxSize()) { it() } }
        }
        Spacer(Modifier.height(8.dp))
        dev.arrhub.ui.SlimText(item.title, 14.5.sp, androidx.compose.ui.text.font.FontWeight.SemiBold, modifier = Modifier.fitWidth(0.75f))
        if (!status.isNullOrEmpty()) dev.arrhub.ui.SlimText(
            status, 12.5.sp, androidx.compose.ui.text.font.FontWeight.Medium, if (highlight) cs.primary else cs.onSurfaceVariant, Modifier.padding(top = 2.dp), fit = true,
        )
    } }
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
        Box(Modifier.size(width, height).tvPicture(corner).background(fill, RoundedCornerShape(corner)), contentAlignment = Alignment.Center) {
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
    AsyncImage(request, null, contentScale = ContentScale.FillBounds, placeholder = placeholder, error = placeholder, modifier = Modifier.size(width, height).tvPicture(corner))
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
