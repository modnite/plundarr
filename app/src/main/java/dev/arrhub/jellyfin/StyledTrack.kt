package dev.arrhub.jellyfin

import android.util.Log
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import dev.arrhub.api.ArrHttp
import io.github.peerless2012.ass.Ass
import io.github.peerless2012.ass.AssRender
import io.github.peerless2012.ass.AssTexType
import io.github.peerless2012.ass.AssTrack
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** A font that came inside the video file, for its styled subtitles. */
data class JfFont(val name: String, val url: String)

/** One piece of a styled subtitle, in the pixels of the [StyledPicture] it belongs to. */
class StyledPiece(val image: ImageBitmap, val x: Int, val y: Int)

/** Everything a styled track shows at one moment, drawn for a video of [width] by [height]. */
class StyledPicture(val width: Int, val height: Int, val pieces: List<StyledPiece>)

/**
 * Styled subtitles (ASS and SSA): signs, moving text and the show's own letters, drawn by libass the way they were made.
 * The website does the same in ass.js. Tracks with nothing but spoken lines stay with [SubtitleTrack], in the viewer's
 * own size and colour.
 */
class StyledTrack private constructor(private val text: String, private val fonts: List<Pair<String, ByteArray>>) {
    private var ass: Ass? = null
    private var render: AssRender? = null
    private var track: AssTrack? = null
    private var look = ""
    private var frame = 0 to 0
    private var closed = false
    private var last: StyledPicture? = null

    /**
     * What is on screen at [timeMs] of a [width] by [height] video, or null for nothing. The same object comes back while
     * nothing changes.
     */
    @Synchronized
    fun at(timeMs: Long, width: Int, height: Int, by: Float, yellow: Boolean): StyledPicture? {
        if (closed || width <= 0 || height <= 0) return null
        val lib = ass ?: Ass().also { a -> fonts.forEach { (name, bytes) -> a.addFont(name, bytes) }; ass = a }
        val drawer = render ?: lib.createRender().also { render = it }
        var fresh = false
        if (track == null || look != "$by $yellow") {
            val bytes = restyle(text, by, yellow).toByteArray()
            val old = track
            track = lib.createTrack().also { it.readBuffer(bytes); drawer.setTrack(it) }
            old?.release()
            look = "$by $yellow"; fresh = true
        }
        if (frame != width to height) {
            drawer.setStorageSize(width, height); drawer.setFrameSize(width, height)
            frame = width to height; fresh = true
        }
        val now = drawer.renderFrame(timeMs, AssTexType.BITMAP_RGBA)
        val images = now?.images
        last = when {
            now == null -> null
            images != null -> StyledPicture(width, height, images.mapNotNull { i -> i.bitmap?.let { StyledPiece(it.asImageBitmap(), i.x, i.y) } })
            // Nothing changed since the last frame.
            fresh -> null
            else -> last
        }
        return last
    }

    @Synchronized
    fun close() {
        closed = true; last = null
        track?.release(); render?.release(); ass?.release()
        track = null; render = null; ass = null
    }

    companion object {
        /** Drawn at most this tall; the screen makes it larger if it has to. */
        const val TALLEST = 1080

        private val fancy = Regex("""\\(?:pos|move|org|i?clip|p[1-9]|k|K|t|fr[xyz]?|fa[xy]|fsc[xy])(?![a-z])""")
        private val braces = Regex("""\{[^}]*\}""")

        /** Whether [text] has signs, moving text or drawings, which only libass can show. */
        fun isFancy(text: String): Boolean = text.lineSequence().any { l -> l.startsWith("Dialogue:") && braces.findAll(l).any { fancy.containsMatchIn(it.value) } }

        /** The same file with its spoken lines [by] times as large, and yellow when asked. Signs keep their own look. */
        fun restyle(text: String, by: Float, yellow: Boolean): String {
            if (by == 1f && !yellow) return text
            val rows = text.split("\n").map { it.removeSuffix("\r") }
            val signs = HashSet<String>(); val spoken = HashSet<String>()
            var form = emptyList<String>()
            fun columns(l: String) = l.substring(7).split(',').map { it.trim().lowercase() }
            for (l in rows) {
                if (l.startsWith("Format:")) form = columns(l)
                else if (l.startsWith("Dialogue:")) {
                    val name = l.substring(9).split(',').getOrNull(form.indexOf("style")).orEmpty().trim().removePrefix("*")
                    (if (fancy.containsMatchIn(l)) signs else spoken) += name
                }
            }
            return rows.joinToString("\n") { l ->
                if (l.startsWith("Format:")) form = columns(l)
                if (!l.startsWith("Style:")) return@joinToString l
                val f = l.substring(6).split(',').toMutableList()
                val name = f[0].trim().removePrefix("*")
                if (name in signs || name !in spoken) return@joinToString l
                val size = form.indexOf("fontsize"); val colour = form.indexOf("primarycolour")
                f.getOrNull(size)?.trim()?.toFloatOrNull()?.let { f[size] = ((it * by * 10).roundToInt() / 10f).toString() }
                if (yellow && colour > 0 && colour < f.size) f[colour] = "&H004DE1FF"
                "Style:" + f.joinToString(",")
            }
        }

        private val client by lazy { ArrHttp.client.newBuilder().readTimeout(120, TimeUnit.SECONDS).build() }

        private fun get(url: String, authorization: String): ByteArray =
            client.newCall(Request.Builder().url(url).header("Authorization", authorization).build()).execute().use { r ->
                if (!r.isSuccessful) throw JellyfinException("Couldn't load subtitles (HTTP ${r.code}).", r.code)
                r.body?.bytes() ?: ByteArray(0)
            }

        /** The styled track at [url], or null when it has nothing [SubtitleTrack] can't show. A font that doesn't arrive is left out. */
        suspend fun load(url: String, fonts: List<JfFont>, authorization: String): StyledTrack? = withContext(Dispatchers.IO) {
            val text = get(url, authorization).toString(Charsets.UTF_8)
            if (!isFancy(text)) return@withContext null
            val own = coroutineScope {
                fonts.map { f -> async { runCatching { f.name to get(f.url, authorization) }.onFailure { Log.w("Plundarr", "font ${f.name} not loaded: ${it.message}") }.getOrNull() } }.awaitAll()
            }
            StyledTrack(text, own.filterNotNull())
        }

        /** The styled file saved beside the plain one [vtt] of a download, if there is one. */
        suspend fun loadFile(vtt: File): StyledTrack? = withContext(Dispatchers.IO) {
            val file = File(vtt.path.removeSuffix(".vtt") + ".ass")
            if (!vtt.path.endsWith(".vtt") || !file.exists()) return@withContext null
            val fonts = file.parentFile?.listFiles { f -> f.name.startsWith(FONT) }.orEmpty()
            StyledTrack(file.readText(), fonts.map { it.name to it.readBytes() })
        }

        /** Fonts saved with a download start with this. */
        const val FONT = "font-"
    }
}

/** Draws [picture] over a video of [videoWidth] by [videoHeight]. Words low in the picture stay [lift] clear of the bottom; signs keep their place. */
@Composable
fun StyledSubtitles(picture: StyledPicture?, videoWidth: Int, videoHeight: Int, lift: Dp, modifier: Modifier = Modifier) {
    if (picture == null || picture.pieces.isEmpty() || videoWidth <= 0 || videoHeight <= 0) return
    Canvas(modifier) {
        val fit = min(size.width / videoWidth, size.height / videoHeight)
        val k = videoWidth * fit / picture.width
        val left = (size.width - videoWidth * fit) / 2
        val top = (size.height - videoHeight * fit) / 2
        val low = picture.pieces.filter { it.y > picture.height * 0.72f }
        val up = if (low.isEmpty()) 0f else max(0f, top + low.maxOf { it.y + it.image.height } * k - (size.height - lift.toPx()))
        clipRect {
            for (p in picture.pieces) drawImage(
                p.image,
                dstOffset = IntOffset((left + p.x * k).roundToInt(), (top + p.y * k - if (p.y > picture.height * 0.72f) up else 0f).roundToInt()),
                dstSize = IntSize((p.image.width * k).roundToInt().coerceAtLeast(1), (p.image.height * k).roundToInt().coerceAtLeast(1)),
                filterQuality = FilterQuality.Medium,
            )
        }
    }
}
