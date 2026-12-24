package dev.arrhub.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

/**
 * The redesign's icons: thin outlined glyphs on a 24-unit grid with a 1.8 round stroke, taken from the
 * approved mockups' SVGs (and drawn in the same style where the mockups had none). Use them with Icon(),
 * which tints them with the content colour. Icon-only buttons still pass a content description.
 */
object Glyph {
    private fun circle(cx: Float, cy: Float, r: Float) =
        "M${cx - r} ${cy}a$r $r 0 1 0 ${2 * r} 0a$r $r 0 1 0 ${-2 * r} 0z"

    private fun rrect(x: Float, y: Float, w: Float, h: Float, rx: Float) =
        "M${x + rx} ${y}h${w - 2 * rx}a$rx $rx 0 0 1 $rx ${rx}v${h - 2 * rx}a$rx $rx 0 0 1 ${-rx} ${rx}" +
            "h${-(w - 2 * rx)}a$rx $rx 0 0 1 ${-rx} ${-rx}v${-(h - 2 * rx)}a$rx $rx 0 0 1 $rx ${-rx}z"

    private fun stroked(name: String, vararg paths: String, width: Float = 1.8f): ImageVector =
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

    // From the mockups.
    val Back by lazy { stroked("back", "M14.5 5.5 8 12l6.5 6.5") }
    val Remote by lazy { stroked("remote", rrect(7.5f, 3f, 9f, 18f, 3f), circle(12f, 8f, 1.6f), "M12 13v.01M12 16.5v.01") }
    val Downloads by lazy { stroked("downloads", circle(12f, 12f, 8.5f), "M12 8v7M9 12.5l3 3 3-3") }
    val Layout by lazy {
        stroked("layout", rrect(4f, 4f, 6.5f, 6.5f, 1f), rrect(13.5f, 4f, 6.5f, 6.5f, 1f), rrect(4f, 13.5f, 6.5f, 6.5f, 1f), rrect(13.5f, 13.5f, 6.5f, 6.5f, 1f))
    }
    val Search by lazy { stroked("search", circle(11f, 11f, 6.5f), "m16 16 4 4") }
    val Mic by lazy { stroked("mic", rrect(9f, 3.5f, 6f, 11f, 3f), "M5.5 11.5a6.5 6.5 0 0 0 13 0M12 18v3") }
    val Activity by lazy { stroked("activity", "M4 7h16M4 12h9M4 17h6", circle(17.5f, 16f, 3.5f), "M17.5 14.5V16l1 .8") }
    val Settings by lazy { stroked("settings", "M4 7h10M18 7h2M4 17h2M10 17h10", circle(16f, 7f, 2f), circle(8f, 17f, 2f)) }
    val Play by lazy { filled("play", "M7 4.5v15l13-7.5z") }
    val Pause by lazy { filled("pause", rrect(6f, 5f, 4.5f, 14f, 1f), rrect(13.5f, 5f, 4.5f, 14f, 1f)) }
    val Previous by lazy { stroked("previous", "M18 6v12L9 12zM6.5 6v12") }
    val Next by lazy { stroked("next", "M6 6v12l9-6zM17.5 6v12") }

    // Drawn in the same style for places the mockups don't show.
    val Close by lazy { stroked("close", "M6.5 6.5l11 11M17.5 6.5l-11 11") }
    val Check by lazy { stroked("check", "M5 12.5l4.5 4.5L19 7.5") }
    val Plus by lazy { stroked("plus", "M12 5v14M5 12h14") }
    val ChevronRight by lazy { stroked("chevron-right", "M9.5 5.5 16 12l-6.5 6.5") }
    val ChevronDown by lazy { stroked("chevron-down", "M5.5 9.5 12 16l6.5-6.5") }
    val ChevronUp by lazy { stroked("chevron-up", "M5.5 14.5 12 8l6.5 6.5") }
    val More by lazy { stroked("more", "M12 6v.01M12 12v.01M12 18v.01", width = 2.6f) }
    val Refresh by lazy { stroked("refresh", "M19.5 12a7.5 7.5 0 1 1-2.2-5.3M19.5 4.5V8H16") }
    val Servers by lazy { stroked("servers", rrect(4f, 4.5f, 16f, 6f, 2f), rrect(4f, 13.5f, 16f, 6f, 2f), "M7.5 7.5h.01M7.5 16.5h.01") }
    val Jellyfin by lazy { stroked("jellyfin", rrect(3.5f, 5f, 17f, 12f, 2.5f), "M10.5 8.8v4.4l3.6-2.2z", "M9 20h6") }
    val Indexers by lazy { stroked("indexers", "M4 6h9M4 11h5M4 16h5", circle(15f, 14f, 3.5f), "m17.6 16.6 2.9 2.9") }
    val Bell by lazy { stroked("bell", "M6.5 16.5V11a5.5 5.5 0 0 1 11 0v5.5l1.5 2h-14z", "M10 20.5a2 2 0 0 0 4 0") }
    val Devices by lazy { stroked("devices", "M4 8.5h14M15 5.5l3 3-3 3M20 15.5H6M9 12.5l-3 3 3 3") }
    val Backup by lazy { stroked("backup", "M5 15v3a1.5 1.5 0 0 0 1.5 1.5h11A1.5 1.5 0 0 0 19 18v-3", "M12 15V4.5M8.5 8l3.5-3.5L15.5 8") }
    val Update by lazy { stroked("update", "M19.5 12a7.5 7.5 0 1 1-2.2-5.3", "M19.5 4.5v4h-4") }
    val LogOut by lazy { stroked("log-out", "M10 4.5H6.5A1.5 1.5 0 0 0 5 6v12a1.5 1.5 0 0 0 1.5 1.5H10", "M10 12h9.5M16 8.5l3.5 3.5-3.5 3.5") }
    val Appearance by lazy { stroked("appearance", circle(12f, 12f, 8.5f), "M12 3.5v17", "M12 3.5a8.5 8.5 0 0 1 0 17") }
    val Trash by lazy { stroked("trash", "M5 7h14M9.5 7V4.8h5V7M7 7l.8 12h8.4L17 7M10.3 10.5v5M13.7 10.5v5") }
    val Bookmark by lazy { stroked("bookmark", "M7 4.5h10v15l-5-3.5-5 3.5z") }
    val Folder by lazy { stroked("folder", "M4 7.5A1.5 1.5 0 0 1 5.5 6H10l2 2h6.5A1.5 1.5 0 0 1 20 9.5v8a1.5 1.5 0 0 1-1.5 1.5h-13A1.5 1.5 0 0 1 4 17.5z") }
    val Tv by lazy { stroked("tv", rrect(3.5f, 6.5f, 17f, 11.5f, 2f), "M8.5 3l3.5 3.5L15.5 3M9 21h6") }
    val Warning by lazy { stroked("warning", "M12 4.5 3.5 19h17z", "M12 10v4M12 16.8v.01") }
    val Info by lazy { stroked("info", circle(12f, 12f, 8.5f), "M12 11v5M12 8v.01") }
    val Eye by lazy { stroked("eye", "M2.5 12s3.5-6.5 9.5-6.5 9.5 6.5 9.5 6.5-3.5 6.5-9.5 6.5S2.5 12 2.5 12z", circle(12f, 12f, 2.8f)) }
    val EyeOff by lazy { stroked("eye-off", "M2.5 12s3.5-6.5 9.5-6.5 9.5 6.5 9.5 6.5-3.5 6.5-9.5 6.5S2.5 12 2.5 12z", circle(12f, 12f, 2.8f), "M4 4l16 16") }
    val Calendar by lazy { stroked("calendar", rrect(4f, 5.5f, 16f, 14.5f, 2f), "M4 10h16M8.5 3.5v4M15.5 3.5v4") }
    val Upgrade by lazy { stroked("upgrade", circle(12f, 12f, 8.5f), "M12 16V8.5M8.8 11.5 12 8.3l3.2 3.2") }
    val Block by lazy { stroked("block", circle(12f, 12f, 8.5f), "M6 6l12 12") }
    val Import by lazy { stroked("import", "M12 4v10M8 10.5l4 4 4-4", "M4.5 15v3a1.5 1.5 0 0 0 1.5 1.5h12a1.5 1.5 0 0 0 1.5-1.5v-3") }
    val Restart by lazy { stroked("restart", "M4.5 12a7.5 7.5 0 1 0 2.2-5.3M4.5 4.5V8H8") }
    val Qr by lazy {
        stroked("qr", rrect(4f, 4f, 6f, 6f, 1f), rrect(14f, 4f, 6f, 6f, 1f), rrect(4f, 14f, 6f, 6f, 1f), "M14 14h2.5v2.5M20 14v.01M14 20h.01M17 17v3h3M20 17v.01")
    }
    val Link by lazy { stroked("link", "M10 14a3.5 3.5 0 0 0 5 0l3-3a3.5 3.5 0 0 0-5-5l-1 1", "M14 10a3.5 3.5 0 0 0-5 0l-3 3a3.5 3.5 0 0 0 5 5l1-1") }
    val Star by lazy { stroked("star", "M12 4.5l2.3 4.7 5.2.8-3.8 3.6.9 5.2L12 16.4l-4.6 2.4.9-5.2-3.8-3.6 5.2-.8z") }
    val Subtitles by lazy { stroked("subtitles", rrect(3.5f, 5.5f, 17f, 13f, 2f), "M7 12.5h3M12.5 12.5H17M7 15.5h6M15 15.5h2") }
    val Audio by lazy { stroked("audio", "M4.5 9.5v5h3l4.5 4v-13l-4.5 4z", "M15.5 9a4 4 0 0 1 0 6M18 6.5a7.5 7.5 0 0 1 0 11") }
    val BookmarkFilled by lazy { filled("bookmark-filled", "M6.1 4.5A.9.9 0 0 1 7 3.6h10a.9.9 0 0 1 .9.9v15a.9.9 0 0 1-1.42.74L12 17.1l-4.48 3.14A.9.9 0 0 1 6.1 19.5z") }
    val ListView by lazy { stroked("list", "M9 7h11M9 12h11M9 17h11M4.5 7h.01M4.5 12h.01M4.5 17h.01", width = 1.8f) }
    val Downloaded by lazy { stroked("downloaded", circle(12f, 12f, 8.5f), "M8.5 12.2l2.4 2.4 4.6-4.8") }
    val Cast by lazy { stroked("cast", "M3.5 9V7a2 2 0 0 1 2-2h13a2 2 0 0 1 2 2v10a2 2 0 0 1-2 2h-5", "M3.5 13a6 6 0 0 1 6 6M3.5 16.5a2.5 2.5 0 0 1 2.5 2.5") }
    val Forward by lazy { stroked("forward", "M13.5 6.5 19 12l-5.5 5.5M19 12H5") }
    val Stop by lazy { filled("stop", "M7 6h10a1 1 0 0 1 1 1v10a1 1 0 0 1-1 1H7a1 1 0 0 1-1-1V7a1 1 0 0 1 1-1z") }

    // Added with the slimmer interface, from its mockups.
    val MoreHorizontal by lazy { filled("more-horizontal", circle(5.5f, 12f, 1.9f), circle(12f, 12f, 1.9f), circle(18.5f, 12f, 1.9f)) }
    val Download by lazy { stroked("download", "M12 4.5V15M8.5 11.5 12 15l3.5-3.5", "M5 15v3a1.5 1.5 0 0 0 1.5 1.5h11A1.5 1.5 0 0 0 19 18v-3") }
    val Film by lazy { stroked("film", rrect(4f, 5f, 16f, 14f, 2f), "M8 5v14M16 5v14M4 9.7h4M4 14.3h4M16 9.7h4M16 14.3h4") }
    val Antenna by lazy { stroked("antenna", rrect(3.5f, 6.5f, 17f, 11.5f, 2f), "M8.5 3 12 6.5 15.5 3M9 21h6") }
    val SkipAhead by lazy { stroked("skip-ahead", "M5 5.5v13l8-6.5zM13 5.5v13l8-6.5z") }
    val NextTrack by lazy { stroked("next-track", "M6 5.5v13l9.5-6.5z", "M18.5 5.5v13") }
    val Speed by lazy { stroked("speed", "M5.2 17.5a8.2 8.2 0 1 1 13.6 0", "m12 13.5 3.8-4.2", circle(12f, 13.5f, 1.2f)) }
    val Clock by lazy { stroked("clock", circle(12f, 12f, 8.5f), "M12 7.5V12l3 2") }
    val Sun by lazy { stroked("sun", circle(12f, 12f, 3.8f), "M12 3.5v2M12 18.5v2M3.5 12h2M18.5 12h2M6 6l1.4 1.4M16.6 16.6 18 18M18 6l-1.4 1.4M7.4 16.6 6 18") }
    val Pip by lazy {
        ImageVector.Builder("pip", 24.dp, 24.dp, 24f, 24f).apply {
            addPath(addPathNodes(rrect(3.5f, 5f, 17f, 14f, 2.5f)), stroke = SolidColor(Color.Black), strokeLineWidth = 1.8f)
            addPath(addPathNodes(rrect(11.5f, 11.5f, 6f, 4.5f, 1f)), fill = SolidColor(Color.Black), stroke = SolidColor(Color.Black), strokeLineWidth = 1.8f)
        }.build()
    }
    val People by lazy { stroked("people", circle(9f, 9f, 3.2f), "M3.5 18.5a5.5 5.5 0 0 1 11 0", "M15.5 6.2a3 3 0 0 1 0 5.6M17.5 14a5 5 0 0 1 3 4.5") }
    val Subs by lazy { stroked("subs", rrect(3.5f, 5f, 17f, 14f, 2.5f), "M7 12h4M14 12h3M7 15.5h7") }
    val File by lazy { stroked("file", "M7 3.5h6.5L18 8v11a1.5 1.5 0 0 1-1.5 1.5h-9A1.5 1.5 0 0 1 6 19V5", "M13.5 3.5V8H18") }
    val Volume by lazy { stroked("volume", "M4.5 9.5v5H8l4.5 4v-13L8 9.5zM16 9a4.5 4.5 0 0 1 0 6") }
    val Globe by lazy { stroked("globe", circle(12f, 12f, 8.5f), "M3.5 12h17M12 3.5c5 5 5 12 0 17M12 3.5c-5 5-5 12 0 17") }
    val Gesture by lazy { stroked("gesture", "M12 3.5v17M3.5 12h17M9.5 6 12 3.5 14.5 6M9.5 18l2.5 2.5 2.5-2.5M6 9.5 3.5 12 6 14.5M18 9.5l2.5 2.5-2.5 2.5") }
    val Headphones by lazy { stroked("headphones", "M4 14v-3a8 8 0 0 1 16 0v3", rrect(3.5f, 13.5f, 4f, 6f, 1.5f), rrect(16.5f, 13.5f, 4f, 6f, 1.5f)) }
    val Timing by lazy { stroked("timing", circle(12f, 12f, 8.5f), "M12 7v5l3.2 2") }
    val Minus by lazy { stroked("minus", "M5 12h14") }
    val Wifi by lazy { stroked("wifi", "M3.5 9.5a12.5 12.5 0 0 1 17 0M6.5 13a8 8 0 0 1 11 0M9.6 16.3a3.6 3.6 0 0 1 4.8 0M12 19.4v.01") }
}
