package dev.arrhub.ui

import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.toBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/*
 * The one see-through material of the design (2026-12-25): buttons, panels and fields are glass, sheets are a darker
 * glass. Blurring what is behind them on every frame costs too much on a TV and on older phones, so the blur is made
 * once: artwork is loaded very small, softened and stretched, and a sheet softens one small copy of the page under it.
 */

/** Buttons, panels and fields: 12% white over a half see-through dark grey, as one colour. On a light page a thin dark veil. */
val androidx.compose.material3.ColorScheme.glass: Color
    get() = if (background.luminance() < 0.5f) Color(0x904D4D4F) else Color(0x1A14141A)

/** The glass of a sheet, over its softened page. */
val androidx.compose.material3.ColorScheme.sheetGlass: Color
    get() = if (background.luminance() < 0.5f) Color(0xD12B2B2F) else Color(0xE8F4F4F6)

/** Words that support a title: lighter than the grey of a caption. */
val androidx.compose.material3.ColorScheme.soft: Color
    get() = if (background.luminance() < 0.5f) Color(0xFFDCDCE0) else Color(0xFF3A3A42)

/** The small arrow at the end of a row. */
val androidx.compose.material3.ColorScheme.faint: Color get() = Color(0xFF8A8A90)

/** The artwork behind a page and its softened copy, so that glass on top of it can show the right part of it. */
class GlassArt {
    var image by mutableStateOf<ImageBitmap?>(null)
    internal var at: LayoutCoordinates? = null
}

val LocalGlassArt = staticCompositionLocalOf<GlassArt?> { null }

/** Marks the picture that [art] is a copy of. */
fun Modifier.glassSource(art: GlassArt): Modifier = onPlaced { art.at = it }

private val dimmed = ColorFilter.colorMatrix(ColorMatrix().apply { setToSaturation(1.4f) })

/** Fills with glass in [shape]. */
@Composable
fun Modifier.glass(shape: Shape, color: Color = androidx.compose.material3.MaterialTheme.colorScheme.glass): Modifier {
    val art = LocalGlassArt.current ?: return this.clip(shape).background(color)
    val self = remember { arrayOfNulls<LayoutCoordinates>(1) }
    return this.clip(shape).onPlaced { self[0] = it }.drawBehind {
        val image = art.image
        val from = art.at
        val me = self[0]
        if (image != null && from != null && me != null && from.isAttached && me.isAttached) {
            val p = from.localPositionOf(me, Offset.Zero)
            // Only where the picture is: further down the page the glass lies on the plain ground.
            if (p.y < from.size.height && p.y + size.height > 0) drawImage(
                image, dstOffset = IntOffset(-p.x.toInt(), -p.y.toInt()), dstSize = from.size,
                colorFilter = dimmed, filterQuality = FilterQuality.Low, alpha = 0.55f,
            )
        }
        drawRect(color)
    }
}

/** A very small, softened copy of a picture, to be drawn large. Null until it is there. */
@Composable
fun rememberSoftArt(url: Any?): ImageBitmap? {
    val ctx = LocalContext.current
    val image by produceState<ImageBitmap?>(null, url) {
        value = null
        if (url == null) return@produceState
        value = withContext(Dispatchers.Default) {
            runCatching {
                val r = SingletonImageLoader.get(ctx).execute(ImageRequest.Builder(ctx).data(url).size(64, 64).allowHardware(false).build())
                (r as? SuccessResult)?.image?.toBitmap()?.let { soften(it, 2) }
            }.getOrNull()
        }
    }
    return image
}

/** Shrinks to 48 across and runs a box blur over it three times, which is as good as a real one. */
internal fun soften(source: Bitmap, radius: Int, across: Int = 48): ImageBitmap {
    val w = minOf(across, source.width)
    val h = (source.height * w / source.width).coerceAtLeast(1)
    val small = Bitmap.createScaledBitmap(source, w, h, true).copy(Bitmap.Config.ARGB_8888, true)
    val px = IntArray(w * h)
    small.getPixels(px, 0, w, 0, 0, w, h)
    repeat(3) { blurLines(px, w, h, radius, 1, w); blurLines(px, h, w, radius, w, 1) }
    small.setPixels(px, 0, w, 0, 0, w, h)
    return small.asImageBitmap()
}

/** Blurs [lines] lines of [length] pixels that are [step] apart; the lines start [next] apart. */
private fun blurLines(px: IntArray, length: Int, lines: Int, radius: Int, step: Int, next: Int) {
    val line = IntArray(length)
    for (l in 0 until lines) {
        for (i in 0 until length) line[i] = px[l * next + i * step]
        for (i in 0 until length) {
            var r = 0; var g = 0; var b = 0
            for (k in -radius..radius) { val c = line[(i + k).coerceIn(0, length - 1)]; r += c shr 16 and 255; g += c shr 8 and 255; b += c and 255 }
            val n = 2 * radius + 1
            px[l * next + i * step] = (255 shl 24) or (r / n shl 16) or (g / n shl 8) or (b / n)
        }
    }
}

/** The page as it is right now, softened, for the sheet that opens over it. Null while it is made, or when the phone refuses. */
@Composable
fun rememberSoftPage(): ImageBitmap? {
    val ctx = LocalContext.current
    var page by remember { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(Unit) {
        val activity = generateSequence(ctx) { (it as? android.content.ContextWrapper)?.baseContext }.filterIsInstance<android.app.Activity>().firstOrNull() ?: return@LaunchedEffect
        val view = activity.window.decorView
        if (view.width == 0 || view.height == 0) return@LaunchedEffect
        val small = Bitmap.createBitmap(48, (48 * view.height / view.width).coerceIn(16, 160), Bitmap.Config.ARGB_8888)
        runCatching {
            PixelCopy.request(activity.window, small, { result -> if (result == PixelCopy.SUCCESS) page = soften(small, 2) }, Handler(Looper.getMainLooper()))
        }
    }
    return page
}

/** The ground of a sheet: the softened page, darkened, under the sheet's glass. */
@Composable
fun Modifier.sheetGround(shape: Shape, page: ImageBitmap?, floating: Boolean = false): Modifier {
    val cs = androidx.compose.material3.MaterialTheme.colorScheme
    val dark = cs.background.luminance() < 0.5f
    val self = remember { arrayOfNulls<LayoutCoordinates>(1) }
    return this.clip(shape).onPlaced { self[0] = it }.drawBehind {
        drawRect(if (dark) Color(0xFF101012) else cs.background)
        val me = self[0]
        if (page != null && me != null && me.isAttached) {
            // A sheet rests in the bottom right corner of the window, so the page is laid out from there: that holds while it slides in too.
            val top = generateSequence(me) { it.parentLayoutCoordinates }.last()
            val root = top.size
            val at = if (floating) top.localPositionOf(me, Offset.Zero) else null
            drawImage(page, dstOffset = if (at != null) IntOffset(-at.x.toInt(), -at.y.toInt()) else IntOffset(size.width.toInt() - root.width, size.height.toInt() - root.height), dstSize = root, colorFilter = dimmed, filterQuality = FilterQuality.Low, alpha = if (dark) 0.6f else 1f)
        }
        drawRect(cs.sheetGlass)
    }
}

/**
 * A page lit by its artwork: the picture on top fading out, over a dim softened copy of it that fills the whole page.
 * [picture] draws the sharp part. Glass inside [content] picks up the colours behind it.
 */
@Composable
fun ArtGround(url: Any?, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val cs = androidx.compose.material3.MaterialTheme.colorScheme
    val soft = rememberSoftArt(url)
    val dark = cs.background.luminance() < 0.5f
    Box(modifier.fillMaxSize().drawBehind {
        if (soft != null) {
            // Wider than the page, like the drawing: the middle of the picture gives the light.
            val w = maxOf(size.width * 1.33f, size.height * soft.width / soft.height)
            val h = w * soft.height / soft.width
            drawImage(soft, dstOffset = IntOffset(((size.width - w) / 2).toInt(), ((size.height - h) / 2).toInt()), dstSize = IntSize(w.toInt(), h.toInt()), filterQuality = FilterQuality.Low, alpha = if (dark) 0.5f else 0.35f)
        }
    }) { content() }
}
