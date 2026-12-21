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

/** Jellyfin's purple, used for the play state so it reads as "from Jellyfin". */
val JellyfinAccent = Color(0xFFAA5CC3)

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
) {
    Box(modifier) {
        when {
            jf.played -> Box(
                Modifier.align(Alignment.TopEnd).padding(4.dp).size(20.dp).clip(CircleShape).background(JellyfinAccent),
                contentAlignment = Alignment.Center,
            ) { Icon(dev.arrhub.ui.Glyph.Check, "Watched", Modifier.size(14.dp), tint = Color.White) }
            jf.isSeries && (jf.unplayed ?: 0) > 0 -> Box(
                Modifier.align(Alignment.TopEnd).padding(4.dp).clip(RoundedCornerShape(10.dp)).background(JellyfinAccent)
                    .padding(horizontal = 6.dp, vertical = 1.dp),
            ) { Text("${jf.unplayed}", color = Color.White, style = MaterialTheme.typography.labelSmall) }
            // Not watched yet: a purple dot (in place of the green "on disk" dot) marks it as ready to play.
            else -> Box(Modifier.align(Alignment.TopEnd).padding(6.dp).size(10.dp).clip(CircleShape).background(JellyfinAccent))
        }
        jf.progress?.let { p ->
            Box(Modifier.align(Alignment.BottomCenter).padding(horizontal = progressInset).fillMaxWidth().height(4.dp).background(Color.Black.copy(alpha = 0.5f))) {
                Box(Modifier.fillMaxHeight().fillMaxWidth(p).background(JellyfinAccent))
            }
        }
    }
}

/**
 * Play controls for the details page. Movies: Resume / Play, Restart, Play on another device.
 * Shows: Next up (the episode list is shown by the page itself when [episodesInline] is false).
 * [accent] colours the progress line (the server's colour: status, not decoration).
 */
@Composable
fun JellyfinPlaySection(service: ArrService, item: MediaItem, jf: JfItem, accent: Color = JellyfinAccent, episodesToggle: Boolean = true) {
    val matches = rememberJellyfinMatches() ?: return
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (service == ArrService.SONARR || jf.isSeries) SeriesPlay(matches, jf, episodesToggle) else ItemPlay(matches, jf, accent)
    }
}

/** The season picker and playable episode list for a show that Jellyfin has. */
@Composable
fun JellyfinEpisodes(series: JfItem) {
    val matches = rememberJellyfinMatches() ?: return
    EpisodePicker(matches, series)
}

@Composable
private fun ItemPlay(matches: JellyfinMatches, jf: JfItem, accent: Color) {
    val context = LocalContext.current
    // Main button takes the row, with "play on another device" beside it (no row of its own for one icon).
    Row(verticalAlignment = Alignment.CenterVertically) {
        dev.arrhub.ui.PrimaryPill(
            if (jf.canResume) "Resume ${clock(jf.positionTicks)}" else if (jf.played) "Play again" else "Play",
            onClick = { playJellyfin(context, jf, resume = jf.canResume) },
            icon = dev.arrhub.ui.Glyph.Play, height = 48.dp, modifier = Modifier.weight(1f),
        )
        Spacer(Modifier.width(10.dp))
        PlayOnDevice(matches, jf)
        // Phone with a Jellyfin user: save it for offline viewing.
        if (rememberOfflineUser() != null) {
            Spacer(Modifier.width(10.dp))
            DownloadButton(matches.client, jf)
        }
    }
    jf.progress?.let { dev.arrhub.ui.ThinProgress(it, accent, height = 4.dp) }
    if (jf.canResume) dev.arrhub.ui.SecondaryPill("Restart", onClick = { playJellyfin(context, jf, resume = false) }, icon = dev.arrhub.ui.Glyph.Restart, height = 40.dp)
}

@Composable
private fun SeriesPlay(matches: JellyfinMatches, series: JfItem, episodesToggle: Boolean) {
    val context = LocalContext.current
    val client = matches.client
    val userId = matches.userId
    @Suppress("UNCHECKED_CAST")
    val nextUp = rememberLoader(series.id, matches) { matches.episodeFor(series) }
    var showEpisodes by remember { mutableStateOf(false) }

    val next = (nextUp.state as? Load.Ok<JfItem?>)?.value
    next?.let { ep ->
        // Short button label ("Play S01E02"); the episode title goes in a caption underneath.
        Row(verticalAlignment = Alignment.CenterVertically) {
            dev.arrhub.ui.PrimaryPill(
                (if (ep.canResume) "Resume " else "Play ") + (ep.episodeLabel ?: "next"),
                onClick = { playJellyfin(context, ep, resume = true) },
                icon = dev.arrhub.ui.Glyph.Play, height = 48.dp, modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(10.dp))
            PlayOnDevice(matches, ep)
            if (rememberOfflineUser() != null) {
                Spacer(Modifier.width(10.dp))
                DownloadButton(client, ep)
            }
        }
        Text(
            "Next up: " + ep.name + (if (ep.canResume) " · ${clock(ep.positionTicks)} in" else ""),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    if (nextUp.state is Load.Ok<*> && next == null && series.played) {
        Text("All watched in Jellyfin.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    if (!episodesToggle) return
    TextButton(onClick = { showEpisodes = !showEpisodes }, contentPadding = TextButtonPadding) {
        Icon(if (showEpisodes) dev.arrhub.ui.Glyph.ChevronUp else dev.arrhub.ui.Glyph.ChevronDown, null, Modifier.size(20.dp))
        Spacer(Modifier.width(8.dp)); ButtonLabel(if (showEpisodes) "Hide episodes" else "Episodes")
    }
    if (showEpisodes) EpisodePicker(matches, series)
}

@Composable
private fun EpisodePicker(matches: JellyfinMatches, series: JfItem) {
    val context = LocalContext.current
    val client = matches.client
    val userId = matches.userId
    val seasons = rememberLoader(series.id) { client.seasons(userId, series.id) }
    @Suppress("UNCHECKED_CAST")
    val list = (seasons.state as? Load.Ok<List<JfItem>>)?.value
    when {
        seasons.state is Load.Loading -> dev.arrhub.ui.ProgressBar(Modifier.fillMaxWidth(), color = JellyfinAccent)
        seasons.state is Load.Failed -> Text((seasons.state as Load.Failed).message, color = MaterialTheme.colorScheme.error)
        list.isNullOrEmpty() -> Text("No episodes in Jellyfin yet.")
        else -> {
            var selected by remember(list) { mutableIntStateOf(list.indexOfFirst { (it.unplayed ?: 0) > 0 }.coerceAtLeast(0)) }
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                list.forEachIndexed { i, s ->
                    dev.arrhub.ui.PillChip(s.name.replace("Season 0", "Specials"), i == selected, { selected = i })
                }
            }
            val season = list[selected.coerceIn(0, list.lastIndex)]
            val episodes = rememberLoader(season.id) { client.episodes(userId, series.id, season.id) }
            when (val st = episodes.state) {
                Load.Loading -> dev.arrhub.ui.ProgressBar(Modifier.fillMaxWidth(), color = JellyfinAccent)
                is Load.Failed -> Text(st.message, color = MaterialTheme.colorScheme.error)
                is Load.Ok -> Column {
                    val cs = MaterialTheme.colorScheme
                    // The mockup's rows: number, title, and Watched / In progress on the right; tap to play.
                    st.value.forEachIndexed { i, ep ->
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = 58.dp).softTap(Modifier.clickable { playJellyfin(context, ep, resume = true) }).padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text("${ep.episode ?: ""}", style = MaterialTheme.typography.bodyLarge.copy(fontSize = 16.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold), color = cs.onSurfaceVariant, modifier = Modifier.width(38.dp))
                            Text(ep.name, style = MaterialTheme.typography.bodyLarge.copy(fontSize = 17.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Medium), maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                            Spacer(Modifier.width(8.dp))
                            Text(
                                when { ep.canResume -> "In progress"; ep.played -> "Watched"; else -> ep.runTimeTicks?.let(::minutes) ?: "" },
                                style = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Medium), color = cs.onSurfaceVariant,
                            )
                            DownloadButton(client, ep, size = 40.dp, plain = true)
                        }
                        if (i < st.value.lastIndex) androidx.compose.material3.HorizontalDivider(thickness = 1.dp, color = cs.outlineVariant)
                    }
                }
            }
        }
    }
}

/** "Send to TV": starts the item on another Jellyfin player. */
@Composable
private fun PlayOnDevice(matches: JellyfinMatches, jf: JfItem) {
    val scope = rememberCoroutineScope()
    var open by remember { mutableStateOf(false) }
    var players by remember { mutableStateOf<List<JfSession>?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    Box {
        dev.arrhub.ui.RoundIconButton(dev.arrhub.ui.Glyph.Cast, "Play on another device", onClick = {
            open = true; players = null; message = null
            scope.launch { players = runCatching { matches.client.sessions().filter { it.controllable } }.getOrDefault(emptyList()) }
        }, size = 48.dp)
        DropdownMenu(
            expanded = open, onDismissRequest = { open = false },
            shape = androidx.compose.foundation.shape.RoundedCornerShape(14.dp), containerColor = MaterialTheme.colorScheme.surfaceContainer,
            tonalElevation = 0.dp, shadowElevation = 0.dp, border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        ) {
            val list = players
            when {
                list == null -> DropdownMenuItem(text = { Text("Looking for players…") }, onClick = {}, enabled = false)
                list.isEmpty() -> DropdownMenuItem(text = { Text("No Jellyfin players open right now") }, onClick = {}, enabled = false)
                else -> list.forEach { s ->
                    DropdownMenuItem(
                        text = { Text("${s.deviceName} · ${s.client}") },
                        onClick = {
                            open = false
                            scope.launch {
                                message = try {
                                    matches.client.playOnSession(s.id, jf.id, if (jf.canResume) jf.positionTicks else 0L)
                                    "Playing on ${s.deviceName}"
                                } catch (e: CancellationException) { throw e } catch (e: Exception) { e.message }
                            }
                        },
                    )
                }
            }
        }
    }
    // A short toast: the icon sits beside the Play button, so a text line here would squeeze it.
    val ctx = LocalContext.current
    LaunchedEffect(message) { message?.let { android.widget.Toast.makeText(ctx, it, android.widget.Toast.LENGTH_SHORT).show() } }
}

internal fun minutes(ticks: Long): String {
    val m = ticks / TICKS_PER_MS / 60_000
    return if (m >= 60) "${m / 60}h ${m % 60}m" else "${m}m"
}

internal fun clock(ticks: Long): String {
    val total = ticks / TICKS_PER_MS / 1000
    val h = total / 3600; val m = (total % 3600) / 60; val s = total % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
}
