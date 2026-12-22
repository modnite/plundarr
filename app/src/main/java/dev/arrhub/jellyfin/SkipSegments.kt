package dev.arrhub.jellyfin

import android.content.Context
import dev.arrhub.api.long
import dev.arrhub.api.objects
import dev.arrhub.api.str
import kotlinx.serialization.json.JsonObject

/** Parts of a video Jellyfin has marked (10.10+ media segments, filled in by a plugin such as Intro Skipper). */
enum class SegmentKind { INTRO, RECAP, CREDITS }

data class Segment(val kind: SegmentKind, val startMs: Long, val endMs: Long)

/** The intro, recap and credits of [itemId]; empty when the server has none (or is too old to know about them). */
suspend fun JellyfinClient.segments(itemId: String): List<Segment> {
    val items = (get("MediaSegments/$itemId") as? JsonObject)?.get("Items") ?: return emptyList()
    return items.objects().mapNotNull { o ->
        val kind = when (o.str("Type")) {
            "Intro" -> SegmentKind.INTRO
            "Recap" -> SegmentKind.RECAP
            "Outro" -> SegmentKind.CREDITS
            else -> return@mapNotNull null
        }
        val start = (o.long("StartTicks") ?: return@mapNotNull null) / TICKS_PER_MS
        val end = (o.long("EndTicks") ?: return@mapNotNull null) / TICKS_PER_MS
        Segment(kind, start, end).takeIf { end - start >= 3_000 }
    }.sortedBy { it.startMs }
}

/** Segments of downloaded titles, kept on the phone so skipping also works offline. */
class SegmentCache(context: Context) {
    private val prefs = context.getSharedPreferences("media_segments", Context.MODE_PRIVATE)

    fun put(itemId: String, list: List<Segment>) {
        if (list.isEmpty()) prefs.edit().remove(itemId).apply()
        else prefs.edit().putString(itemId, list.joinToString(";") { "${it.kind.name},${it.startMs},${it.endMs}" }).apply()
    }

    fun get(itemId: String): List<Segment> = prefs.getString(itemId, null)?.split(';')?.mapNotNull { s ->
        runCatching { s.split(',').let { Segment(SegmentKind.valueOf(it[0]), it[1].toLong(), it[2].toLong()) } }.getOrNull()
    }.orEmpty()

    fun remove(itemId: String) = prefs.edit().remove(itemId).apply()
}

/** What the player offers over the picture right now. */
sealed interface SkipPrompt {
    /** Jump to [toMs]; null = nothing but credits left, so finish the video. */
    data class Skip(val label: String, val toMs: Long?) : SkipPrompt
    /** The next episode starts by itself when [seconds] runs out. */
    data class UpNext(val next: JfItem, val seconds: Int, val inCredits: Boolean) : SkipPrompt
}

/**
 * Decides what to offer at a position. Pure, so it can be tested without a player.
 * Credits that run to the end lead to the next episode; when a scene follows them they can only be skipped.
 */
object SkipRules {
    const val COUNTDOWN_MS = 5_000L
    /** Credits ending this close to the end of the file have nothing after them. */
    private const val TAIL_MS = 15_000L

    /** Where the credits begin when nothing follows them; null when none are marked. */
    fun finalCredits(segments: List<Segment>, durationMs: Long): Long? =
        segments.lastOrNull { it.kind == SegmentKind.CREDITS && it.endMs >= durationMs - TAIL_MS && it.startMs > durationMs / 2 }?.startMs

    /** Where the countdown to the next episode begins. */
    fun upNextFrom(segments: List<Segment>, durationMs: Long): Long =
        (finalCredits(segments, durationMs) ?: Long.MAX_VALUE).coerceAtMost(durationMs - COUNTDOWN_MS)

    fun skip(segments: List<Segment>, positionMs: Long, durationMs: Long): SkipPrompt.Skip? {
        val s = segments.firstOrNull { positionMs >= it.startMs && positionMs < it.endMs - 1_000 } ?: return null
        return when (s.kind) {
            SegmentKind.INTRO -> SkipPrompt.Skip("Skip intro", s.endMs)
            SegmentKind.RECAP -> SkipPrompt.Skip("Skip recap", s.endMs)
            SegmentKind.CREDITS -> SkipPrompt.Skip("Skip credits", s.endMs.takeIf { durationMs <= 0 || it < durationMs - TAIL_MS })
        }
    }
}
