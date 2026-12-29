package dev.arrhub.jellyfin

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import dev.arrhub.api.ArrHttp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** One piece of a picture subtitle, in the coordinates of the screen it was made for. */
class PicturePiece(val pixels: IntArray, val x: Int, val y: Int, val width: Int, val height: Int)

/** What is on screen at one moment. [width] and [height] are the whole screen the disc was made for (1920 by 1080). */
class SubtitlePicture(val width: Int, val height: Int, val pieces: List<PicturePiece>)

/**
 * Blu-ray picture subtitles (PGS, a .sup file) that Plundarr draws itself. Burned in by Jellyfin they'd make the
 * server convert the whole film, and every skip then waits for that. The website and the Samsung app do the same
 * in pgs.js.
 */
class PictureTrack(private val b: ByteArray) {
    private class Show(val fromUs: Long, val fresh: Boolean, val shows: Boolean) { val parts = ArrayList<IntArray>() }
    private class Piece(val w: Int, val h: Int, var data: ByteArray)
    private class Place(val id: Int, val x: Int, val y: Int, val crop: IntArray?)

    private val shows = ArrayList<Show>()
    private val palettes = HashMap<Int, IntArray>()
    private val pieces = HashMap<Int, Piece>()
    private var last = -1

    private fun u8(i: Int) = b[i].toInt() and 0xFF
    private fun u16(i: Int) = (u8(i) shl 8) or u8(i + 1)
    private fun u32(i: Int) = (u16(i).toLong() shl 16) or u16(i + 2).toLong()

    init {
        // Finds where every picture starts; the pictures themselves are only unpacked when they are shown.
        var i = 0
        while (i + 13 <= b.size && u8(i) == 0x50 && u8(i + 1) == 0x47) {
            val type = u8(i + 10); val at = i + 13; val end = at + u16(i + 11)
            if (end > b.size) break
            if (type == SHOW && end - at >= 11) shows += Show(u32(i + 2) * 100 / 9, u8(at + 7) and 0xC0 != 0, u8(at + 10) > 0)
            if (type != END) shows.lastOrNull()?.parts?.add(intArrayOf(type, at, end))
            i = end
        }
    }

    val size get() = shows.size

    /** Which picture is on at [timeUs], or -1. */
    fun at(timeUs: Long): Int {
        var lo = 0; var hi = shows.size
        while (lo < hi) { val m = (lo + hi) / 2; if (shows[m].fromUs <= timeUs) lo = m + 1 else hi = m }
        return if (lo > 0 && shows[lo - 1].shows) lo - 1 else -1
    }

    /** Unpacks picture [n]. */
    @Synchronized
    fun picture(n: Int): SubtitlePicture {
        // A picture may reuse pieces of the ones before it, back to the last fresh start.
        var i = n
        if (last in 0 until n && (last + 1..n).none { shows[it].fresh }) i = last + 1
        else { while (i > 0 && !shows[i].fresh) i--; palettes.clear(); pieces.clear() }
        var w = 0; var h = 0; var palette = 0
        val places = ArrayList<Place>()
        while (i <= n) {
            val fresh = shows[i].fresh
            for ((type, at, end) in shows[i].parts) when (type) {
                SHOW -> {
                    w = u16(at); h = u16(at + 2); palette = u8(at + 9)
                    places.clear()
                    var q = at + 11
                    repeat(u8(at + 10)) {
                        if (q + 8 > end) return@repeat
                        val crop = u8(q + 3) and 0x80 != 0 && q + 16 <= end
                        places += Place(u16(q), u16(q + 4), u16(q + 6), if (crop) intArrayOf(u16(q + 8), u16(q + 10), u16(q + 12), u16(q + 14)) else null)
                        q += if (crop) 16 else 8
                    }
                }
                // Later palettes of the same run only name the colours that change.
                PALETTE -> colours(at, end, h > 576, if (fresh) IntArray(256) else palettes[u8(at)] ?: IntArray(256)).let { palettes[u8(at)] = it }
                PIECE -> {
                    val id = u16(at)
                    if (u8(at + 3) and 0x80 != 0 && end - at >= 11) pieces[id] = Piece(u16(at + 7), u16(at + 9), b.copyOfRange(at + 11, end))
                    else pieces[id]?.let { it.data = it.data + b.copyOfRange(at + 4, end) }
                }
            }
            i++
        }
        last = n
        val colours = palettes[palette] ?: IntArray(256)
        return SubtitlePicture(w, h, places.mapNotNull { p ->
            val o = pieces[p.id]?.takeIf { it.w in 1..4096 && it.h in 1..4096 } ?: return@mapNotNull null
            val all = unpack(o, colours)
            val c = p.crop ?: return@mapNotNull PicturePiece(all, p.x, p.y, o.w, o.h)
            val cw = min(c[2], o.w - c[0]); val ch = min(c[3], o.h - c[1])
            if (cw <= 0 || ch <= 0) return@mapNotNull null
            val cut = IntArray(cw * ch)
            for (y in 0 until ch) System.arraycopy(all, (y + c[1]) * o.w + c[0], cut, y * cw, cw)
            PicturePiece(cut, p.x, p.y, cw, ch)
        })
    }

    private fun colours(at: Int, end: Int, hd: Boolean, into: IntArray): IntArray {
        val r = if (hd) 1.793 else 1.596; val g1 = if (hd) 0.213 else 0.392; val g2 = if (hd) 0.533 else 0.813; val bl = if (hd) 2.112 else 2.017
        fun c(x: Double) = x.roundToInt().coerceIn(0, 255)
        var i = at + 2
        while (i + 5 <= end) {
            val y = 1.164 * (u8(i + 1) - 16); val cr = u8(i + 2) - 128; val cb = u8(i + 3) - 128
            into[u8(i)] = (u8(i + 4) shl 24) or (c(y + r * cr) shl 16) or (c(y - g1 * cb - g2 * cr) shl 8) or c(y + bl * cb)
            i += 5
        }
        return into
    }

    private fun unpack(o: Piece, colours: IntArray): IntArray {
        val out = IntArray(o.w * o.h); val d = o.data
        var x = 0; var y = 0; var i = 0
        fun next() = if (i < d.size) d[i++].toInt() and 0xFF else 0
        while (i < d.size && y < o.h) {
            var c = next(); var n = 1
            if (c == 0) {
                val f = next()
                if (f == 0) { x = 0; y++; continue }
                n = f and 0x3F
                if (f and 0x40 != 0) n = (n shl 8) or next()
                c = if (f and 0x80 != 0) next() else 0
            }
            val to = min(x + n, o.w)
            if (x < to) out.fill(colours[c], y * o.w + x, y * o.w + to)
            x = max(x, to)
        }
        return out
    }

    companion object {
        private const val PALETTE = 0x14
        private const val PIECE = 0x15
        private const val SHOW = 0x16
        private const val END = 0x80

        /** The first time, Jellyfin may read the whole film to pull the track out. */
        private val client by lazy { ArrHttp.client.newBuilder().readTimeout(600, java.util.concurrent.TimeUnit.SECONDS).build() }

        suspend fun load(url: String, authorization: String): PictureTrack = withContext(Dispatchers.IO) {
            client.newCall(Request.Builder().url(url).header("Authorization", authorization).build()).execute().use { resp ->
                if (!resp.isSuccessful) throw JellyfinException("Couldn't load subtitles (HTTP ${resp.code}).", resp.code)
                PictureTrack(resp.body?.bytes() ?: ByteArray(0))
            }
        }

        suspend fun loadFile(file: java.io.File): PictureTrack = withContext(Dispatchers.IO) { PictureTrack(file.readBytes()) }
    }
}

/** Draws [picture] over a video of [videoWidth] by [videoHeight] that fills the space it can. [lift] is the room the buttons take. */
@Composable
fun PictureSubtitles(picture: SubtitlePicture?, videoWidth: Int, videoHeight: Int, lift: Dp, modifier: Modifier = Modifier) {
    val images = remember(picture) {
        picture?.pieces.orEmpty().map { it to Bitmap.createBitmap(it.pixels, it.width, it.height, Bitmap.Config.ARGB_8888).asImageBitmap() }
    }
    if (picture == null || images.isEmpty() || videoWidth <= 0 || videoHeight <= 0 || picture.width <= 0 || picture.height <= 0) return
    Canvas(modifier) {
        // Films are often cut to their own shape, while the subtitles were made for the whole 16:9 screen around it.
        val fit = min(size.width / videoWidth, size.height / videoHeight)
        val k = max(videoWidth * fit / picture.width, videoHeight * fit / picture.height)
        val left = (size.width - picture.width * k) / 2
        val top = (size.height - picture.height * k) / 2
        val low = top + images.maxOf { (p, _) -> p.y + p.height } * k
        val up = max(0f, low - (size.height - lift.toPx()))
        clipRect {
            for ((p, image) in images) drawImage(
                image,
                dstOffset = IntOffset((left + p.x * k).roundToInt(), (top + p.y * k - up).roundToInt()),
                dstSize = IntSize((p.width * k).roundToInt().coerceAtLeast(1), (p.height * k).roundToInt().coerceAtLeast(1)),
                filterQuality = FilterQuality.Medium,
            )
        }
    }
}
