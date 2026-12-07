package dev.arrhub.jellyfin

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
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

/**
 * Watched tick or unwatched-episode count (top end) and a progress bar (bottom) for a poster.
 * Draw it inside the poster's Box with Modifier.matchParentSize().
 */
@Composable
fun JellyfinPosterBadge(jf: JfItem, modifier: Modifier = Modifier) {
    Box(modifier) {
        when {
            jf.played -> Box(
                Modifier.align(Alignment.TopEnd).padding(4.dp).size(20.dp).clip(CircleShape).background(JellyfinAccent),
                contentAlignment = Alignment.Center,
            ) { Icon(Icons.Filled.Check, "Watched", Modifier.size(14.dp), tint = Color.White) }
            jf.isSeries && (jf.unplayed ?: 0) > 0 -> Box(
                Modifier.align(Alignment.TopEnd).padding(4.dp).clip(RoundedCornerShape(10.dp)).background(JellyfinAccent)
                    .padding(horizontal = 6.dp, vertical = 1.dp),
            ) { Text("${jf.unplayed}", color = Color.White, style = MaterialTheme.typography.labelSmall) }
            // Not watched yet: a purple dot (in place of the green "on disk" dot) marks it as ready to play.
            else -> Box(Modifier.align(Alignment.TopEnd).padding(6.dp).size(10.dp).clip(CircleShape).background(JellyfinAccent))
        }
        jf.progress?.let { p ->
            Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(4.dp).background(Color.Black.copy(alpha = 0.5f))) {
                Box(Modifier.fillMaxHeight().fillMaxWidth(p).background(JellyfinAccent))
            }
        }
    }
}

/**
 * Play controls for the details dialog. Movies: Resume / Play / From start / Play on another device.
 * Shows: Next up, plus a season and episode picker.
 */
@Composable
fun JellyfinPlaySection(service: ArrService, item: MediaItem, jf: JfItem) {
    val matches = rememberJellyfinMatches() ?: return
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (service == ArrService.SONARR || jf.isSeries) SeriesPlay(matches, jf) else ItemPlay(matches, jf)
    }
}

@Composable
private fun ItemPlay(matches: JellyfinMatches, jf: JfItem) {
    val context = LocalContext.current
    // Main button gets the full width; secondary actions sit on their own row so nothing wraps on narrow cards.
    Button(
        onClick = { playJellyfin(context, jf, resume = jf.canResume) },
        colors = ButtonDefaults.buttonColors(containerColor = JellyfinAccent, contentColor = Color.White),
        contentPadding = ButtonPadding,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Icon(Icons.Filled.PlayArrow, null, Modifier.size(20.dp)); Spacer(Modifier.width(8.dp))
        ButtonLabel(if (jf.canResume) "Resume ${clock(jf.positionTicks)}" else if (jf.played) "Play again" else "Play")
    }
    jf.progress?.let { dev.arrhub.ui.ProgressBar(progress = { it }, color = JellyfinAccent, modifier = Modifier.fillMaxWidth()) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        if (jf.canResume) OutlinedButton(onClick = { playJellyfin(context, jf, resume = false) }, contentPadding = ButtonPadding) {
            Icon(Icons.Filled.Replay, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp))
            ButtonLabel("Restart")
        }
        Spacer(Modifier.weight(1f))
        PlayOnDevice(matches, jf)
    }
}

@Composable
private fun SeriesPlay(matches: JellyfinMatches, series: JfItem) {
    val context = LocalContext.current
    val client = matches.client
    val userId = matches.userId
    @Suppress("UNCHECKED_CAST")
    val nextUp = rememberLoader(series.id, matches) { client.nextUpFor(userId, series.id) }
    var showEpisodes by remember { mutableStateOf(false) }

    val next = (nextUp.state as? Load.Ok<JfItem?>)?.value
    next?.let { ep ->
        // Short button label ("Play S01E02"); the episode title goes in a caption underneath.
        Row(verticalAlignment = Alignment.CenterVertically) {
            Button(
                onClick = { playJellyfin(context, ep, resume = true) },
                colors = ButtonDefaults.buttonColors(containerColor = JellyfinAccent, contentColor = Color.White),
                contentPadding = ButtonPadding,
            ) {
                Icon(Icons.Filled.PlayArrow, null, Modifier.size(20.dp)); Spacer(Modifier.width(8.dp))
                ButtonLabel((if (ep.canResume) "Resume " else "Play ") + (ep.episodeLabel ?: "next"))
            }
            Spacer(Modifier.weight(1f))
            PlayOnDevice(matches, ep)
        }
        Text(
            "Next up: " + ep.name + (if (ep.canResume) " · ${clock(ep.positionTicks)} in" else ""),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    if (nextUp.state is Load.Ok<*> && next == null && series.played) {
        Text("All watched in Jellyfin.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    TextButton(onClick = { showEpisodes = !showEpisodes }, contentPadding = TextButtonPadding) {
        Icon(if (showEpisodes) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore, null, Modifier.size(20.dp))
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
                    FilterChip(selected = i == selected, onClick = { selected = i }, label = { ButtonLabel(s.name) })
                }
            }
            val season = list[selected.coerceIn(0, list.lastIndex)]
            val episodes = rememberLoader(season.id) { client.episodes(userId, series.id, season.id) }
            when (val st = episodes.state) {
                Load.Loading -> dev.arrhub.ui.ProgressBar(Modifier.fillMaxWidth(), color = JellyfinAccent)
                is Load.Failed -> Text(st.message, color = MaterialTheme.colorScheme.error)
                is Load.Ok -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    st.value.forEach { ep ->
                        Row(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable { playJellyfin(context, ep, resume = true) },
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(Modifier.width(120.dp).aspectRatio(16f / 9f).clip(RoundedCornerShape(6.dp)).background(MaterialTheme.colorScheme.surfaceVariant)) {
                                AsyncImage(
                                    model = client.imageUrl(ep.id, 240), contentDescription = null,
                                    contentScale = ContentScale.Crop, modifier = Modifier.matchParentSize(),
                                )
                                JellyfinPosterBadge(ep, Modifier.matchParentSize())
                                Icon(Icons.Filled.PlayArrow, null, Modifier.align(Alignment.Center).size(28.dp), tint = Color.White)
                            }
                            Spacer(Modifier.width(10.dp))
                            Column(Modifier.weight(1f)) {
                                Text(listOfNotNull(ep.episode?.let { "$it." }, ep.name).joinToString(" "), maxLines = 2, overflow = TextOverflow.Ellipsis,
                                    style = MaterialTheme.typography.bodyMedium)
                                Text(
                                    listOfNotNull(ep.runTimeTicks?.let(::minutes), if (ep.canResume) "${clock(ep.positionTicks)} watched" else null)
                                        .joinToString(" · "),
                                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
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
        IconButton(onClick = {
            open = true; players = null; message = null
            scope.launch { players = runCatching { matches.client.sessions().filter { it.controllable } }.getOrDefault(emptyList()) }
        }) { Icon(Icons.Filled.Cast, "Play on another device") }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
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
    message?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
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
