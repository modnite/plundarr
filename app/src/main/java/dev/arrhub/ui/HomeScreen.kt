package dev.arrhub.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SettingsRemote
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import dev.arrhub.api.ArrClient
import dev.arrhub.api.CalendarEntry
import dev.arrhub.api.MediaItem
import dev.arrhub.api.QueueEntry
import dev.arrhub.api.QueuePhase
import dev.arrhub.api.facts
import dev.arrhub.api.obj
import dev.arrhub.api.str
import dev.arrhub.auth.ArrService
import dev.arrhub.jellyfin.JellyfinMatches
import dev.arrhub.jellyfin.JfItem
import dev.arrhub.jellyfin.nextUpFor
import dev.arrhub.jellyfin.playJellyfin
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.format.TextStyle
import java.util.Locale

/**
 * Home tab: a full-bleed backdrop hero (what you're watching, or the newest arrival) with the
 * Movies/Shows switch floating over it, then rows: Continue watching, Downloading, Recently added,
 * Airing soon and Missing.
 */
@Composable
fun HomeScreen(
    client: ArrClient,
    library: Loader<List<MediaItem>>,
    switcher: @Composable () -> Unit,
    onSearch: () -> Unit,
    onOpenRemote: (() -> Unit)?,
    onSeeAll: () -> Unit,
    onQueue: () -> Unit,
    onCalendar: () -> Unit,
    bottomPadding: Dp,
) {
    val service = client.service
    val matches = dev.arrhub.jellyfin.rememberJellyfinMatches()
    val all = (library.state as? Load.Ok<List<MediaItem>>)?.value.orEmpty()
    fun jfFor(item: MediaItem) = matches?.forItem(service, item)
    var open by remember(client) { mutableStateOf<MediaItem?>(null) }
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    fun play(item: MediaItem) {
        val jf = jfFor(item) ?: run { open = item; return }
        val m = matches ?: return
        when {
            jf.isPlayable -> playJellyfin(ctx, jf, resume = true)
            m.inProgress(jf) -> scope.launch {
                val next = runCatching { with(m.client) { nextUpFor(m.userId, jf.id) } }.getOrNull()
                if (next != null) playJellyfin(ctx, next, resume = true) else open = item
            }
            else -> open = item
        }
    }

    val resume = remember(all, matches) {
        if (matches == null) emptyList() else all.filter { matches.inProgress(matches.forItem(service, it)) }
            .sortedBy { matches.progressRank(matches.forItem(service, it)) }
    }
    val recent = remember(all) {
        all.filter { !it.missing || (service == ArrService.SONARR && (it.raw.obj("statistics")?.let { s -> (s["episodeFileCount"] as? kotlinx.serialization.json.JsonPrimitive)?.content?.toIntOrNull() } ?: 0) > 0) }
            .sortedByDescending { it.raw.obj("movieFile")?.str("dateAdded") ?: it.raw.str("added") ?: "" }
            .take(20)
    }
    val missing = remember(all) { all.filter { it.missing && it.monitored && !it.status.startsWith("Not yet") }.take(20) }
    val hero = resume.firstOrNull() ?: recent.firstOrNull { it.facts().fanartUrl != null } ?: all.firstOrNull()
    val queue = rememberQueue(client)
    val calendar = rememberLoader(client) {
        val today = LocalDate.now()
        client.calendar(today, today.plusDays(14)).filter { !it.hasFile }.take(20)
    }
    val upcoming = (calendar.state as? Load.Ok<List<CalendarEntry>>)?.value.orEmpty()
    val byTitle = remember(all) { all.associateBy { it.title.lowercase() } }
    val byId = remember(all) { all.filter { it.id != null }.associateBy { it.id!! } }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = bottomPadding + 20.dp)) {
        item(key = "hero") {
            Hero(
                hero, label = if (hero != null && hero in resume) "Continue watching" else if (hero != null) "Recently added" else null,
                jf = hero?.let(::jfFor), service = service, matches = matches,
                loading = library.state is Load.Loading, failed = library.state as? Load.Failed, onRetry = library.reload,
                switcher = switcher, onSearch = onSearch, onOpenRemote = onOpenRemote,
                onPlay = { hero?.let(::play) }, onDetails = { open = hero },
            )
        }
        if (resume.size > 1) item(key = "resume") {
            PosterRow("Continue watching", resume.drop(1), ::jfFor) { open = it }
        }
        if (queue.isNotEmpty()) item(key = "queue") {
            DownloadingRow(queue, service, byId, onQueue)
        }
        if (recent.isNotEmpty()) item(key = "recent") {
            PosterRow("Recently added", recent, ::jfFor, trailing = "See all", onTrailing = onSeeAll) { open = it }
        }
        if (upcoming.isNotEmpty()) item(key = "upcoming") {
            UpcomingRow(if (service == ArrService.SONARR) "Airing soon" else "Coming soon", upcoming, byTitle, onCalendar)
        }
        if (missing.isNotEmpty()) item(key = "missing") {
            PosterRow("Missing", missing, ::jfFor) { open = it }
        }
    }

    open?.let { item -> LibraryItemDetails(client, item, onClose = { open = null }, onChanged = library.reload) }
}

/** The details page for a library title, with its Files and Remove dialogs. */
@Composable
fun LibraryItemDetails(client: ArrClient, item: MediaItem, onClose: () -> Unit, onChanged: () -> Unit) {
    var filesFor by remember(item) { mutableStateOf<MediaItem?>(null) }
    var deleting by remember(item) { mutableStateOf(false) }
    MediaDetailsDialog(client = client, item = item, onDismiss = onClose, onFiles = { filesFor = item }, onDelete = { deleting = true })
    filesFor?.let { MediaFilesDialog(client, it, onDismiss = { filesFor = null; onChanged() }) }
    if (deleting) DeleteMediaDialog(client, listOf(item), onDismiss = { deleting = false }, onDeleted = { _, _ -> deleting = false; onClose(); onChanged() })
}

/** The server's queue, refreshed every 10 seconds while the app is in front. */
@Composable
private fun rememberQueue(client: ArrClient): List<QueueEntry> {
    var list by remember(client) { mutableStateOf<List<QueueEntry>>(emptyList()) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(client) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                try {
                    list = client.queue().sortedWith(compareBy({ it.phase != QueuePhase.DOWNLOADING }, { -it.progress }))
                } catch (e: CancellationException) { throw e } catch (_: Exception) { }
                delay(10_000)
            }
        }
    }
    return list
}

@Composable
private fun Hero(
    item: MediaItem?, label: String?, jf: JfItem?, service: ArrService, matches: JellyfinMatches?,
    loading: Boolean, failed: Load.Failed?, onRetry: () -> Unit,
    switcher: @Composable () -> Unit, onSearch: () -> Unit, onOpenRemote: (() -> Unit)?,
    onPlay: () -> Unit, onDetails: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val facts = remember(item) { item?.facts() }
    Box(Modifier.fillMaxWidth().heightIn(min = 440.dp)) {
        BackdropImage(facts?.fanartUrl ?: item?.posterUrl, Modifier.matchParentSize(), fade = 0.3f)
        Row(
            Modifier.statusBarsPadding().padding(horizontal = Stream.edge, vertical = 8.dp).fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            switcher()
            Spacer(Modifier.weight(1f))
            if (onOpenRemote != null) RoundIconButton(dev.arrhub.ui.Glyph.Remote, "Jellyfin remote", onOpenRemote, overImage = true)
            RoundIconButton(dev.arrhub.ui.Glyph.Search, "Search and add", onSearch, overImage = true)
        }
        Column(
            Modifier.align(Alignment.BottomStart).padding(horizontal = Stream.edge).padding(top = 120.dp, bottom = 22.dp).widthIn(max = 720.dp).fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            when {
                item != null -> {
                    label?.let {
                        Text(it.uppercase(), style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold, letterSpacing = 1.sp), color = heroLabelColor())
                    }
                    Text(item.title, style = MaterialTheme.typography.headlineLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    val left = jf?.takeIf { it.canResume }?.runTimeTicks?.let { (it - jf.positionTicks) / 10_000 / 60_000 }?.takeIf { it > 0 }
                    val meta = listOfNotNull(
                        item.year?.toString(),
                        facts?.runtimeMinutes?.let(::runtimeText),
                        facts?.extra,
                        left?.let { "${runtimeText(it.toInt())} left" },
                    )
                    if (meta.isNotEmpty()) Text(meta.joinToString(" · "), style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    jf?.progress?.let { ThinProgress(it, cs.onSurface, Modifier.padding(top = 8.dp), height = 4.dp) }
                    Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        if (jf != null) {
                            val resumeIt = jf.canResume || (matches?.inProgress(jf) == true)
                            PrimaryPill(if (resumeIt) "Resume" else "Play", onPlay, icon = dev.arrhub.ui.Glyph.Play)
                            SecondaryPill("Details", onDetails)
                        } else {
                            PrimaryPill("Details", onDetails, icon = dev.arrhub.ui.Glyph.Info)
                        }
                    }
                }
                loading -> Box(Modifier.fillMaxWidth().height(120.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                failed != null -> {
                    Text("Couldn't reach ${service.displayName}", style = MaterialTheme.typography.headlineSmall)
                    Text(failed.message, style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant, maxLines = 3, overflow = TextOverflow.Ellipsis)
                    PrimaryPill("Try again", onRetry, Modifier.padding(top = 10.dp))
                }
                else -> {
                    Text("Nothing here yet", style = MaterialTheme.typography.headlineLarge)
                    Text("Find something to add to ${service.displayName}.", style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant)
                    PrimaryPill("Search", onSearch, Modifier.padding(top = 10.dp), icon = dev.arrhub.ui.Glyph.Search)
                }
            }
        }
    }
}

/** Gold on dark backdrops (status-like "now" marker); the theme's strong colour on light. */
@Composable
private fun heroLabelColor() =
    if (LocalIsDark.current) StatusColors.warn else MaterialTheme.colorScheme.primary

@Composable
private fun PosterRow(
    title: String, items: List<MediaItem>, jfFor: (MediaItem) -> JfItem?,
    trailing: String? = null, onTrailing: (() -> Unit)? = null, onOpen: (MediaItem) -> Unit,
) {
    Column(Modifier.padding(top = 22.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        SectionHeader(title, trailing = trailing, onTrailing = onTrailing)
        LazyRow(contentPadding = PaddingValues(horizontal = Stream.edge), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            items(items, key = { it.id ?: it.title.hashCode() }) { m ->
                val jf = jfFor(m)
                PosterImage(m, Modifier.width(108.dp).height(160.dp).clickable { onOpen(m) }) {
                    jf?.progress?.let { p ->
                        Box(Modifier.align(Alignment.BottomCenter).padding(8.dp)) { ThinProgress(p, MaterialTheme.colorScheme.onSurface, height = 3.dp) }
                    }
                    if (jf?.played == true) StatusDotOverlay(StatusColors.good)
                }
            }
        }
    }
}

@Composable
private fun androidx.compose.foundation.layout.BoxScope.StatusDotOverlay(color: androidx.compose.ui.graphics.Color) {
    Box(Modifier.align(Alignment.TopEnd).padding(7.dp).size(10.dp).clip(androidx.compose.foundation.shape.CircleShape).background(color))
}

@Composable
private fun DownloadingRow(queue: List<QueueEntry>, service: ArrService, byId: Map<Int, MediaItem>, onQueue: () -> Unit) {
    Column(Modifier.padding(top = 22.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        SectionHeader("Downloading", trailing = "${queue.size} item${if (queue.size == 1) "" else "s"}", onTrailing = onQueue)
        LazyRow(contentPadding = PaddingValues(horizontal = Stream.edge), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            items(queue, key = { it.id }) { q ->
                val media = q.mediaId?.let { byId[it] }
                Row(
                    Modifier.width(240.dp).clip(Stream.card).background(cardColor()).clickable(onClick = onQueue).padding(10.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Box(Modifier.width(36.dp).height(52.dp).clip(androidx.compose.foundation.shape.RoundedCornerShape(6.dp)).background(MaterialTheme.colorScheme.surfaceContainerHighest)) {
                        media?.posterUrl?.let { coil3.compose.AsyncImage(it, null, contentScale = androidx.compose.ui.layout.ContentScale.Crop, modifier = Modifier.matchParentSize()) }
                    }
                    Column(Modifier.weight(1f)) {
                        val episode = if (service == ArrService.SONARR) q.detail.substringBefore(" ·").takeIf { it.matches(Regex("S\\d+E\\d+.*")) } else null
                        Text(listOfNotNull(q.title, episode).joinToString(" "), style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        val attention = q.phase.needsAttention
                        val line = if (q.phase == QueuePhase.DOWNLOADING) listOfNotNull("${(q.progress * 100).toInt()}%", q.timeLeft?.let(::shortTimeLeft)).joinToString(" · ") else q.phase.label
                        Text(line, style = MaterialTheme.typography.bodySmall, color = if (attention) StatusColors.bad else MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                        ThinProgress(q.progress, if (attention) StatusColors.bad else service.accent(), Modifier.padding(top = 6.dp))
                    }
                }
            }
        }
    }
}

/** "00:06:12" -> "6 min", "1.02:00:00" -> "1 d". */
private fun shortTimeLeft(t: String): String {
    val days = t.substringBefore('.', "").toIntOrNull()
    val hms = t.substringAfter('.').split(':').mapNotNull { it.toIntOrNull() }
    if (days != null && days > 0) return "$days d"
    if (hms.size < 3) return t
    val (h, m, _) = hms
    return when {
        h > 0 -> "${h} h ${m} min"
        m > 0 -> "$m min"
        else -> "<1 min"
    }
}

@Composable
private fun UpcomingRow(title: String, list: List<CalendarEntry>, byTitle: Map<String, MediaItem>, onCalendar: () -> Unit) {
    Column(Modifier.padding(top = 22.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        SectionHeader(title, trailing = "Calendar", onTrailing = onCalendar)
        LazyRow(contentPadding = PaddingValues(horizontal = Stream.edge), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            items(list) { e ->
                val media = byTitle[e.title.lowercase()]
                Row(
                    Modifier.width(250.dp).clip(Stream.card).background(cardColor()).clickable(onClick = onCalendar).padding(10.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Column(
                        Modifier.width(44.dp).clip(androidx.compose.foundation.shape.RoundedCornerShape(10.dp)).background(MaterialTheme.colorScheme.surfaceContainerHighest).padding(vertical = 6.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text(e.date.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.getDefault()), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                        Text("${e.date.dayOfMonth}", style = MaterialTheme.typography.titleMedium, maxLines = 1)
                    }
                    Column(Modifier.weight(1f)) {
                        Text(e.title, style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(e.detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                    if (media?.posterUrl != null) {
                        Box(Modifier.width(34.dp).height(50.dp).clip(androidx.compose.foundation.shape.RoundedCornerShape(6.dp))) {
                            coil3.compose.AsyncImage(media.posterUrl, null, contentScale = androidx.compose.ui.layout.ContentScale.Crop, modifier = Modifier.matchParentSize())
                        }
                    }
                }
            }
        }
    }
}
