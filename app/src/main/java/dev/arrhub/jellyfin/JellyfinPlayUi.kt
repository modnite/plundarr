package dev.arrhub.jellyfin

import dev.arrhub.ui.DropdownMenuItem
import dev.arrhub.ui.softTap
import dev.arrhub.ui.TextButton

import androidx.compose.runtime.LaunchedEffect

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cast
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import dev.arrhub.api.MediaItem
import dev.arrhub.auth.ArrService
import dev.arrhub.ui.rememberLoader
import dev.arrhub.ui.ButtonLabel
import dev.arrhub.ui.ButtonPadding
import dev.arrhub.ui.TextButtonPadding
import dev.arrhub.ui.Load
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** Accent for the player's coloured parts: the accent picked in Appearance (the player theme's primary). */
val playerAccent: Color
    @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.primary

/** Text or icon colour on top of [playerAccent] (dark on light accents such as Gold). */
val playerOnAccent: Color
    @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.onPrimary

/**
 * Watched tick or unwatched-episode count (top end) and a progress bar (bottom) for a poster.
 * Draw it inside the poster's Box with Modifier.matchParentSize().
 */
@Composable
fun JellyfinPosterBadge(
    jf: JfItem, modifier: Modifier = Modifier,
    /** Keeps the progress bar inside the straight part of the bottom edge, for posters whose corners are not clipped. */
    progressInset: androidx.compose.ui.unit.Dp = 0.dp,
    /** Small posters have no words under them: a dot says it is there to play. */
    dot: Boolean = false,
) {
    val accent = dev.arrhub.ui.LocalAccent.current
    val ink = dev.arrhub.ui.onColorFor(accent)
    Box(modifier) {
        when {
            jf.played -> Box(
                Modifier.align(Alignment.TopEnd).padding(4.dp).size(22.dp).clip(RoundedCornerShape(7.dp)).background(accent),
                contentAlignment = Alignment.Center,
            ) { Icon(dev.arrhub.ui.Glyph.Check, "Watched", Modifier.size(14.dp), tint = ink) }
            jf.isSeries && (jf.unplayed ?: 0) > 0 -> Box(
                Modifier.align(Alignment.TopEnd).padding(4.dp).clip(RoundedCornerShape(7.dp)).background(accent)
                    .padding(horizontal = 7.dp, vertical = 2.dp),
            ) { Text("${jf.unplayed}", color = ink, style = MaterialTheme.typography.labelMedium.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)) }
            dot -> Box(Modifier.align(Alignment.TopEnd).padding(6.dp).size(10.dp).clip(CircleShape).background(accent))
        }
        jf.progress?.let { p ->
            Box(Modifier.align(Alignment.BottomCenter).padding(horizontal = progressInset).fillMaxWidth().height(4.dp).background(Color.Black.copy(alpha = 0.5f))) {
                Box(Modifier.fillMaxHeight().fillMaxWidth(p).background(accent))
            }
        }
    }
}

/** "51 min", "1h 26m": how long, or how long is left, on the details pages. */
internal fun minutesText(ticks: Long): String {
    val m = (ticks / TICKS_PER_MS / 60_000).coerceAtLeast(1)
    return if (m >= 60) dev.arrhub.ui.runtimeText(m.toInt()) else "$m min"
}

/** What is left of something started, or null when it wasn't. */
internal val JfItem.leftText: String?
    get() = runTimeTicks?.takeIf { canResume && it > positionTicks }?.let { minutesText(it - positionTicks) + " left" }

/** For short jobs a closing sheet starts: they carry on after it is gone. */
internal val AppScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Main)

/** Starts [jf] on another player from where you stopped, and says how it went. */
internal fun playOn(context: android.content.Context, client: JellyfinClient, s: JfSession, jf: JfItem) {
    val app = context.applicationContext
    AppScope.launch {
        val message = try {
            client.playOnSession(s.id, jf.id, if (jf.canResume) jf.positionTicks else 0L)
            "Playing on ${s.deviceName}"
        } catch (e: CancellationException) { throw e } catch (e: Exception) { e.message ?: "Couldn't start it there." }
        dev.arrhub.ui.say(app, message)
    }
}

/** The Jellyfin players open right now, to start [jf] on one of them. */
@Composable
fun PlayersSheet(client: JellyfinClient, jf: JfItem, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val players = rememberLoader(jf.id) { client.sessions().filter { it.controllable } }
    val tv = dev.arrhub.tv.LocalIsTv.current
    dev.arrhub.ui.AppSheet(onDismiss, "Play on another device", foot = if (tv) null else ({ sheet -> dev.arrhub.ui.SideButton("Cancel", { sheet.close {} }) })) { sheet ->
        when (val st = players.state) {
            Load.Loading -> dev.arrhub.ui.Prose("Looking for devices…", size = 16.sp)
            is Load.Failed -> dev.arrhub.ui.Prose("Can't reach Jellyfin. ${st.message}", size = 16.sp)
            is Load.Ok -> {
                st.value.forEach { s ->
                    dev.arrhub.ui.SlimRow(
                        s.deviceName, { sheet.close { playOn(context, client, s, jf) } },
                        glyph = if (s.onTv) dev.arrhub.ui.Glyph.Tv else dev.arrhub.ui.Glyph.Servers, sub = s.doing, height = 68.dp, chevron = false,
                    )
                }
                dev.arrhub.ui.Prose((if (st.value.isEmpty()) "Nothing is ready to play right now. " else "Not in the list? ") + "Open Plundarr or Jellyfin on that device first.", Modifier.padding(top = 4.dp), 14.5.sp)
            }
        }
    }
}

/** A television, going by what the player calls itself. */
internal val JfSession.onTv get() = Regex("tv|chromecast|cast|tizen|webos|roku|shield|fire", RegexOption.IGNORE_CASE).containsMatchIn("$client $deviceName")

/** What a player is doing: "Playing The Bear", "Paused: Interstellar", or which app is waiting there. */
internal val JfSession.doing: String get() = nowPlaying?.let { n -> (n.seriesName ?: n.name).let { if (isPaused) "Paused: $it" else "Playing $it" } } ?: "${client.ifBlank { "Jellyfin" }} · Ready"

internal fun minutes(ticks: Long): String {
    val m = ticks / TICKS_PER_MS / 60_000
    return if (m >= 60) "${m / 60}h ${m % 60}m" else "${m}m"
}

internal fun clock(ticks: Long): String {
    val total = ticks / TICKS_PER_MS / 1000
    val h = total / 3600; val m = (total % 3600) / 60; val s = total % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
}
