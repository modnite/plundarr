package dev.arrhub.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

/**
 * The redesign's icons: thin outlined glyphs on a 24-unit grid with a 1.7 round stroke, taken from the
 * approved mockups' SVGs (and drawn in the same style where the mockups had none). Use them with Icon(),
 * which tints them with the content colour. Icon-only buttons still pass a content description.
 */
object Glyph {
    private fun circle(cx: Float, cy: Float, r: Float) =
        "M${cx - r} ${cy}a$r $r 0 1 0 ${2 * r} 0a$r $r 0 1 0 ${-2 * r} 0z"

    private fun rrect(x: Float, y: Float, w: Float, h: Float, rx: Float) =
        "M${x + rx} ${y}h${w - 2 * rx}a$rx $rx 0 0 1 $rx ${rx}v${h - 2 * rx}a$rx $rx 0 0 1 ${-rx} ${rx}" +
            "h${-(w - 2 * rx)}a$rx $rx 0 0 1 ${-rx} ${-rx}v${-(h - 2 * rx)}a$rx $rx 0 0 1 $rx ${-rx}z"

    private fun stroked(name: String, vararg paths: String, width: Float = 1.7f): ImageVector =
        ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).apply {
            paths.forEach {
                addPath(
                    addPathNodes(it), stroke = SolidColor(Color.Black), strokeLineWidth = width,
                    strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round,
                )
            }
        }.build()

    private fun filled(name: String, vararg paths: String): ImageVector =
        ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).apply {
            paths.forEach { addPath(addPathNodes(it), fill = SolidColor(Color.Black)) }
        }.build()

    /** Outlined, with some parts filled. */
    private fun both(name: String, lines: List<String>, fills: List<String>): ImageVector =
        ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).apply {
            lines.forEach { addPath(addPathNodes(it), stroke = SolidColor(Color.Black), strokeLineWidth = 1.7f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) }
            fills.forEach { addPath(addPathNodes(it), fill = SolidColor(Color.Black)) }
        }.build()

    // From the drawings.
    val Back by lazy { stroked("back", "m15 5-7 7 7 7") }
    val Remote by lazy { stroked("tv", rrect(3f, 5f, 18f, 12.5f, 2f), "M8.5 21h7") }
    val Downloads by lazy { stroked("down", "M12 4v11m-4.5-4.5L12 15l4.5-4.5M4 16v4h16v-4") }
    val Layout by lazy {
        stroked("layout", rrect(4f, 4f, 6.5f, 6.5f, 1f), rrect(13.5f, 4f, 6.5f, 6.5f, 1f), rrect(4f, 13.5f, 6.5f, 6.5f, 1f), rrect(13.5f, 13.5f, 6.5f, 6.5f, 1f))
    }
    val Search by lazy { stroked("search", circle(10.5f, 10.5f, 6.5f), "m15.5 15.5 5 5") }
    val Mic by lazy { stroked("mic", rrect(9f, 3f, 6f, 11.5f, 3f), "M5.5 11.5a6.5 6.5 0 0 0 13 0M12 18v3") }
    val Activity by lazy { stroked("act", "M4 6h16M4 12h9M4 18h6", "M17 11v8m-3-3 3 3 3-3") }
    val Settings by lazy { stroked("set", "M4 8h9M19 8h1M4 16h1M11 16h9", circle(16f, 8f, 2.6f), circle(8f, 16f, 2.6f)) }
    val Play by lazy { filled("play", "M7 4.5v15l12-7.5z") }
    val Pause by lazy { filled("pause", "M7 5h3.5v14H7zM13.5 5H17v14h-3.5z") }
    val Previous by lazy { stroked("prev", "M18 5.500 8.500 12l9.500 6.500zM6 5.500v13") }
    val Next by lazy { stroked("nxt", "M6 5.500 15.500 12 6 18.500zM18 5.500v13") }

    // Drawn in the same style for places the mockups don't show.
    val Close by lazy { stroked("close", "M6.5 6.5l11 11M17.5 6.5l-11 11") }
    val Check by lazy { stroked("check", "m5 12.5 4.5 4.5L19 7.5") }
    val Plus by lazy { stroked("plus", "M12 5v14M5 12h14") }
    val ChevronRight by lazy { stroked("chev", "m9 5 7 7-7 7") }
    val ChevronDown by lazy { stroked("dn", "m6 9 6 6 6-6") }
    val ChevronUp by lazy { stroked("chevron-up", "M5.5 14.5 12 8l6.5 6.5") }
    val More by lazy { stroked("more", "M12 6v.01M12 12v.01M12 18v.01", width = 2.6f) }
    val Refresh by lazy { stroked("restart", "M4 12a8 8 0 1 0 2.6-5.9M4 4v5h5") }
    val Servers by lazy { stroked("srv", rrect(4f, 4.5f, 16f, 6f, 1.5f), rrect(4f, 13.5f, 16f, 6f, 1.5f), "M7.5 7.5h.5M7.5 16.5h.5") }
    val Jellyfin by lazy { stroked("jellyfin", rrect(3.5f, 5f, 17f, 12f, 2.5f), "M10.5 8.8v4.4l3.6-2.2z", "M9 20h6") }
    val Indexers by lazy { stroked("indexers", "M4 6h9M4 11h5M4 16h5", circle(15f, 14f, 3.5f), "m17.6 16.6 2.9 2.9") }
    val Bell by lazy { stroked("bell", "M6 16V11a6 6 0 0 1 12 0v5l1.5 2h-15zM10 21h4") }
    val Devices by lazy { stroked("copy", "M4 8h15l-3.5-3.5M20 16H5l3.5 3.5") }
    val Backup by lazy { stroked("backup", "M5 15v3a1.5 1.5 0 0 0 1.5 1.5h11A1.5 1.5 0 0 0 19 18v-3", "M12 15V4.5M8.5 8l3.5-3.5L15.5 8") }
    val Update by lazy { stroked("restart", "M4 12a8 8 0 1 0 2.6-5.9M4 4v5h5") }
    val LogOut by lazy { stroked("out", "M10 4H4v16h6M9 12h11m-4-4 4 4-4 4") }
    val Appearance by lazy { both("brush", listOf(circle(12f, 12f, 8.5f)), listOf("M12 3.5a8.5 8.5 0 0 1 0 17z")) }
    val Trash by lazy { stroked("bin", "M4 7h16M9 7V4h6v3M6 7l1 13h10l1-13") }
    val Bookmark by lazy { stroked("mark", "M6 4h12v16l-6-4.5L6 20z") }
    val Folder by lazy { stroked("folder", "M3.5 6h6l2 2.5h9V19h-17z") }
    val Tv by lazy { stroked("tv", rrect(3f, 5f, 18f, 12.5f, 2f), "M8.5 21h7") }
    val Warning by lazy { stroked("warning", "M12 4.5 3.5 19h17z", "M12 10v4M12 16.8v.01") }
    val Info by lazy { stroked("info", circle(12f, 12f, 8.5f), "M12 11v5.5M12 7.5v.5") }
    val Eye by lazy { stroked("eye", "M2.5 12S6 5.5 12 5.5 21.5 12 21.5 12 18 18.5 12 18.5 2.5 12 2.5 12z", circle(12f, 12f, 3f)) }
    val EyeOff by lazy { stroked("eye-off", "M2.5 12s3.5-6.5 9.5-6.5 9.5 6.5 9.5 6.5-3.5 6.5-9.5 6.5S2.5 12 2.5 12z", circle(12f, 12f, 2.8f), "M4 4l16 16") }
    val Calendar by lazy { stroked("calendar", rrect(4f, 5.5f, 16f, 14.5f, 2f), "M4 10h16M8.5 3.5v4M15.5 3.5v4") }
    val Upgrade by lazy { stroked("up", circle(12f, 12f, 8.5f), "M12 16V8.5M8.8 11.5 12 8.3l3.2 3.2") }
    val Block by lazy { stroked("block", circle(12f, 12f, 8.5f), "m6 6 12 12") }
    val Import by lazy { stroked("hand", "M12 4v10m-4-4 4 4 4-4M4 19h16") }
    val Restart by lazy { stroked("restart", "M4 12a8 8 0 1 0 2.6-5.9M4 4v5h5") }
    val Qr by lazy {
        stroked("qr", rrect(4f, 4f, 6f, 6f, 1f), rrect(14f, 4f, 6f, 6f, 1f), rrect(4f, 14f, 6f, 6f, 1f), "M14 14h2.5v2.5M20 14v.01M14 20h.01M17 17v3h3M20 17v.01")
    }
    val Link by lazy { stroked("link", "M10 14a3.5 3.5 0 0 0 5 0l3-3a3.5 3.5 0 0 0-5-5l-1 1", "M14 10a3.5 3.5 0 0 0-5 0l-3 3a3.5 3.5 0 0 0 5 5l1-1") }
    val Star by lazy { stroked("star", "M12 4.5l2.3 4.7 5.2.8-3.8 3.6.9 5.2L12 16.4l-4.6 2.4.9-5.2-3.8-3.6 5.2-.8z") }
    val Subtitles by lazy { stroked("cc", rrect(3f, 5f, 18f, 14f, 2f), "M7 11h4M13 11h4M7 15h7") }
    val Audio by lazy { stroked("vol", "M4 9.5v5h3.5L12 18.5v-13L7.5 9.5zM15.5 9a4 4 0 0 1 0 6M18 6.5a8 8 0 0 1 0 11") }
    val BookmarkFilled by lazy { filled("markf", "M6 4h12v16l-6-4.5L6 20z") }
    val ListView by lazy { stroked("list", "M9 6h11M9 12h11M9 18h11M4 6h.5M4 12h.5M4 18h.5") }
    val Downloaded by lazy { stroked("downloaded", circle(12f, 12f, 8.5f), "M8.5 12.2l2.4 2.4 4.6-4.8") }
    val Cast by lazy { stroked("cast", "M3 8V5h18v14h-7M3 12a7 7 0 0 1 7 7M3 15.5A3.5 3.5 0 0 1 6.5 19") }
    val Forward by lazy { stroked("fwd", "M20 12a8 8 0 1 1-2.600-5.900M20 4v5h-5") }
    val Stop by lazy { filled("stop", "M7 6h10a1 1 0 0 1 1 1v10a1 1 0 0 1-1 1H7a1 1 0 0 1-1-1V7a1 1 0 0 1 1-1z") }

    // Added with the slimmer interface, from its mockups.
    val MoreHorizontal by lazy { filled("more-horizontal", circle(5.5f, 12f, 1.9f), circle(12f, 12f, 1.9f), circle(18.5f, 12f, 1.9f)) }
    val Download by lazy { stroked("down", "M12 4v11m-4.5-4.5L12 15l4.5-4.5M4 16v4h16v-4") }
    val Film by lazy { stroked("film", rrect(4f, 4f, 16f, 16f, 2f), "M8.5 4v16M15.5 4v16M4 12h16") }
    val Antenna by lazy { stroked("tv", rrect(3f, 5f, 18f, 12.5f, 2f), "M8.5 21h7") }
    val SkipAhead by lazy { stroked("fwd", "M20 12a8 8 0 1 1-2.600-5.900M20 4v5h-5") }
    val NextTrack by lazy { stroked("nxt", "M6 5.500 15.500 12 6 18.500zM18 5.500v13") }
    val Speed by lazy { stroked("speed", "M4.5 18a9 9 0 1 1 15 0M12 13.5l4-5") }
    val Clock by lazy { stroked("clock", circle(12f, 12f, 8.5f), "M12 7.5V12l3 2") }
    val Sun by lazy { stroked("sun", circle(12f, 12f, 3.8f), "M12 3v2M12 19v2M3 12h2M19 12h2M5.6 5.6 7 7M17 17l1.4 1.4M18.4 5.6 17 7M7 17l-1.4 1.4") }
    val Pip by lazy { both("pip", listOf(rrect(3f, 5f, 18f, 14f, 2f)), listOf(rrect(12f, 11.5f, 6.5f, 5f, 0.01f))) }
    val People by lazy { stroked("people", circle(9f, 8.5f, 3.5f), "M2.5 20c0-4 3-6 6.5-6s6.5 2 6.5 6M16 5.3a3.5 3.5 0 0 1 0 6.5M18.5 14.5c2 .8 3 2.7 3 5.5") }
    val Subs by lazy { stroked("cc", rrect(3f, 5f, 18f, 14f, 2f), "M7 11h4M13 11h4M7 15h7") }
    val File by lazy { stroked("file", "M7 3.5h6.5L18 8v11a1.5 1.5 0 0 1-1.5 1.5h-9A1.5 1.5 0 0 1 6 19V5", "M13.5 3.5V8H18") }
    val Volume by lazy { stroked("vol", "M4 9.5v5h3.5L12 18.5v-13L7.5 9.5zM15.5 9a4 4 0 0 1 0 6M18 6.5a8 8 0 0 1 0 11") }
    val Globe by lazy { stroked("globe", circle(12f, 12f, 8.5f), "M3.5 12h17M12 3.5c5 5 5 12 0 17M12 3.5c-5 5-5 12 0 17") }
    val Gesture by lazy { stroked("gesture", "M12 3.5v17M3.5 12h17M9.5 6 12 3.5 14.5 6M9.5 18l2.5 2.5 2.5-2.5M6 9.5 3.5 12 6 14.5M18 9.5l2.5 2.5-2.5 2.5") }
    val Headphones by lazy { stroked("headphones", "M4 14v-3a8 8 0 0 1 16 0v3", rrect(3.5f, 13.5f, 4f, 6f, 1.5f), rrect(16.5f, 13.5f, 4f, 6f, 1.5f)) }
    val Timing by lazy { stroked("timing", circle(12f, 12f, 8.5f), "M12 7v5l3.2 2") }
    val Minus by lazy { stroked("minus", "M5 12h14") }
    val Wifi by lazy { stroked("wifi", "M3.5 9.5a12.5 12.5 0 0 1 17 0M6.5 13a8 8 0 0 1 11 0M9.6 16.3a3.6 3.6 0 0 1 4.8 0M12 19.4v.01") }
    val VolumeLow by lazy { stroked("volm", "M6.500 9.5v5H10l4.5 4v-13l-4.500 4z") }
    val Mute by lazy { stroked("mute", "M3 9.5v5h3.500l4.500 4v-13l-4.500 4zM15.500 9.500l5 5m0-5-5 5") }
    val FullScreen by lazy { stroked("full", "M4 9V4h5M15 4h5v5M20 15v5h-5M9 20H4v-5") }
}
