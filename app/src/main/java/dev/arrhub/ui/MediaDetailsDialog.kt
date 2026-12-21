package dev.arrhub.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsTopHeight
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.BookmarkBorder
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil3.compose.AsyncImage
import dev.arrhub.api.ArrClient
import dev.arrhub.api.CastMember
import dev.arrhub.api.EpisodeRef
import dev.arrhub.api.MediaItem
import dev.arrhub.api.facts
import dev.arrhub.api.formatBytesPublic
import dev.arrhub.api.int
import dev.arrhub.api.long
import dev.arrhub.api.obj
import dev.arrhub.api.str
import dev.arrhub.auth.ArrService
import kotlinx.coroutines.launch
import dev.arrhub.api.lowQuality
import dev.arrhub.api.upgrade
import dev.arrhub.api.describe

/** What a screen asked to show full-screen. */
class DetailsRequest(
    val token: Any,
    val client: ArrClient,
    val item: MediaItem,
    val onDismiss: () -> Unit,
    val action: Pair<String, () -> Unit>?,
    val onFiles: (() -> Unit)?,
    val onDelete: (() -> Unit)?,
)

/** Shows the details page over the whole app (above the tabs and the nav bar), for whichever screen asked. */
class DetailsHost { var current by mutableStateOf<DetailsRequest?>(null) }

val LocalDetailsHost = staticCompositionLocalOf<DetailsHost?> { null }

/**
 * Full-screen details page for a movie or show: backdrop, poster, Play/Resume, actions, overview,
 * file facts, seasons and cast. Back (or the back arrow) closes it. The calling screen keeps owning
 * the state: while this is in its composition the page is shown; [onDismiss] removes it.
 */
@Composable
fun MediaDetailsDialog(
    client: ArrClient,
    item: MediaItem,
    onDismiss: () -> Unit,
    action: Pair<String, () -> Unit>? = null,
    /** Library items only: open the files list / remove from the library. */
    onFiles: (() -> Unit)? = null,
    onDelete: (() -> Unit)? = null,
) {
    val host = LocalDetailsHost.current
    val token = remember { Any() }
    val request = DetailsRequest(token, client, item, onDismiss, action, onFiles, onDelete)
    if (host != null) {
        SideEffect { host.current = request }
        DisposableEffect(host) { onDispose { if (host.current?.token === token) host.current = null } }
    } else {
        Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
            DetailsPage(request)
        }
    }
}

/** Draws the page asked for through [LocalDetailsHost], if any. Put it last in the root so it covers everything. */
@Composable
fun DetailsHostOverlay(host: DetailsHost) {
    val r = host.current ?: return
    key(r.token, r.item.id ?: r.item.title) { DetailsPage(r) }
}

@Composable
fun DetailsPage(r: DetailsRequest) {
    BackHandler { r.onDismiss() }
    val client = r.client
    val item = r.item
    val service = client.service
    val facts = remember(item) { item.facts() }
    val cs = MaterialTheme.colorScheme
    val jf = if (item.inLibrary) dev.arrhub.jellyfin.rememberJellyfinMatches()?.forItem(service, item) else null
    var monitored by remember(item.id) { mutableStateOf(item.monitored) }
    var note by remember(item.id) { mutableStateOf<String?>(null) }
    var searching by remember(item.id) { mutableStateOf(false) }
    var upgrading by remember(item.id) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val scroll = rememberScrollState()
    val isShow = service == ArrService.SONARR && item.inLibrary

    Surface(Modifier.fillMaxSize(), color = cs.background, contentColor = cs.onBackground) {
        Box(Modifier.fillMaxSize()) {
            Column(
                Modifier.fillMaxSize().verticalScroll(scroll).navigationBarsPadding().padding(bottom = 28.dp),
            ) {
                // Shows (XShow): a page header, then the poster beside the facts. Movies (XMovie): a flat
                // backdrop (no fades), then the title, facts and status line on the page.
                if (isShow) {
                    BackHeader(item.title, r.onDismiss)
                } else Box(Modifier.fillMaxWidth().height(200.dp).background(cs.surfaceContainerHigh)) {
                    val pic = facts.fanartUrl ?: item.posterUrl
                    if (pic != null) AsyncImage(pic, null, contentScale = ContentScale.Crop, modifier = Modifier.matchParentSize())
                }
                Row(
                    Modifier.padding(horizontal = Stream.edge).padding(top = if (isShow) 8.dp else 20.dp).widthIn(max = 720.dp).fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                if (isShow) {
                    Box(Modifier.width(96.dp).height(144.dp).clip(androidx.compose.foundation.shape.RoundedCornerShape(10.dp)).background(cs.surfaceContainerHigh)) {
                        item.posterUrl?.let { AsyncImage(it, null, contentScale = ContentScale.Crop, modifier = Modifier.matchParentSize()) }
                    }
                    Spacer(Modifier.width(16.dp))
                }
                Column(
                    Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (!isShow) Text(
                        item.title, maxLines = 3, overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.headlineMedium.copy(fontSize = 30.sp, lineHeight = 33.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold, letterSpacing = (-0.6).sp),
                    )
                    val meta = listOfNotNull(
                        item.year?.toString(),
                        facts.runtimeMinutes?.let(::runtimeText),
                        facts.certification,
                        facts.extra,
                    ) + facts.genres.take(2)
                    if (meta.isNotEmpty()) Text(meta.joinToString(" · "), style = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.sp), color = cs.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    // Status line: a dot in the status colour, then status · quality · rating.
                    val status = statusChip(item, service)
                    val parts = listOfNotNull(
                        status?.first, qualityName(item), facts.rating?.let { "★ %.1f".format(it) },
                        if (item.inLibrary && !monitored) "Unmonitored" else null,
                    )
                    if (parts.isNotEmpty()) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Box(Modifier.size(8.dp).clip(CircleShape).background(status?.second?.takeIf { it != StatusColors.good } ?: LocalAccent.current))
                        Text(parts.joinToString(" · "), style = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Medium))
                    }
                }
                }

                Column(
                    Modifier.padding(horizontal = Stream.edge).padding(top = 18.dp).widthIn(max = 720.dp).fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(18.dp),
                ) {
                    // Main button: play (Jellyfin) for library titles, or the screen's own action (Add) for search results.
                    if (jf != null) dev.arrhub.jellyfin.JellyfinPlaySection(service, item, jf, accent = service.accent(), episodesToggle = false)
                    r.action?.let { (label, onClick) ->
                        PrimaryPill(label, onClick, Modifier.fillMaxWidth(), icon = if (item.inLibrary) null else dev.arrhub.ui.Glyph.Plus, height = 52.dp)
                    }
                    // XShow: the season pills and episodes come straight after Play.
                    if (isShow) {
                        if (jf != null) dev.arrhub.jellyfin.JellyfinEpisodes(jf)
                        else item.id?.let { SonarrEpisodes(client, it) }
                    }

                    if (item.inLibrary && item.id != null) {
                        val radarr = client as? dev.arrhub.api.RadarrClient
                        val low = item.lowQuality
                        // A cam or telesync copy: said in one line, with Upgrade among the buttons below.
                        if (radarr != null && low != null) Text("This copy is a $low.", style = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.sp), color = StatusColors.warn)
                        // The mockup's row of equal outline buttons (four to a row).
                        val tiles = buildList<@Composable (Modifier) -> Unit> {
                            add { m ->
                                ActionTile(
                                    if (monitored) dev.arrhub.ui.Glyph.BookmarkFilled else dev.arrhub.ui.Glyph.Bookmark,
                                    if (monitored) "Monitored" else "Monitor",
                                    onClick = {
                                        val want = !monitored
                                        monitored = want
                                        scope.launch {
                                            note = try {
                                                client.setMonitored(item, want)
                                                if (want) "Monitoring on: it gets downloaded when a release is found." else "Monitoring off: it won't be downloaded or upgraded."
                                            } catch (e: Exception) { monitored = !want; "Couldn't change monitoring: ${e.message ?: "unknown error"}" }
                                        }
                                    },
                                    modifier = m,
                                )
                            }
                            add { m ->
                                ActionTile(
                                    dev.arrhub.ui.Glyph.Search, if (searching) "Searching" else "Search",
                                    onClick = {
                                        searching = true
                                        scope.launch {
                                            note = try {
                                                if (client.searchNow(item) != null) "Search started. It shows in the Queue if a release is found." else "Couldn't start a search."
                                            } catch (e: Exception) { "Couldn't start a search: ${e.message ?: "unknown error"}" }
                                            searching = false
                                        }
                                    },
                                    enabled = !searching, modifier = m,
                                )
                            }
                            if (radarr != null && low != null) add { m ->
                                ActionTile(
                                    dev.arrhub.ui.Glyph.Upgrade, if (upgrading) "Searching" else "Upgrade",
                                    onClick = {
                                        upgrading = true
                                        scope.launch {
                                            note = try { radarr.upgrade(item).describe(item.title) }
                                            catch (e: Exception) { "Couldn't search for an upgrade: ${e.message ?: "unknown error"}" }
                                            upgrading = false
                                        }
                                    },
                                    enabled = !upgrading, modifier = m,
                                )
                            }
                            if (r.onDelete != null) add { m -> ActionTile(dev.arrhub.ui.Glyph.Trash, "Remove", r.onDelete, m) }
                        }
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            tiles.chunked(4).forEach { row ->
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    row.forEach { it(Modifier.weight(1f)) }
                                    repeat(if (tiles.size > 4) 4 - row.size else 0) { Spacer(Modifier.weight(1f)) }
                                }
                            }
                        }
                        note?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant) }
                    }

                    Overview(item.overview?.ifBlank { null } ?: "No summary available.")

                    // Facts as plain rows between hairlines (the mockup's Cast / File / Studio list).
                    val info = remember(item) { infoFacts(item, service, facts.studioOrNetwork) }
                    Column {
                        InfoCard(info)
                        // Files sits with the facts (the button row keeps the mockup's four).
                        r.onFiles?.let { open ->
                            if (info.isEmpty()) androidx.compose.material3.HorizontalDivider(color = cs.outlineVariant)
                            Row(
                                Modifier.fillMaxWidth().softTap(Modifier.clickable(onClick = open)).padding(vertical = 14.dp),
                                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text("Files", style = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.sp), color = cs.onSurfaceVariant, modifier = Modifier.weight(1f))
                                Text("On disk", style = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.sp))
                                Icon(dev.arrhub.ui.Glyph.ChevronRight, null, Modifier.size(18.dp), tint = cs.onSurfaceVariant)
                            }
                            androidx.compose.material3.HorizontalDivider(color = cs.outlineVariant)
                        }
                    }

                }
                CastSection(client, item)
            }
            // Once scrolled, a band behind the status bar keeps the clock readable over the page.
            if (scroll.value > 0 && !isShow) Box(
                Modifier.fillMaxWidth().windowInsetsTopHeight(androidx.compose.foundation.layout.WindowInsets.statusBars)
                    .background(cs.background.copy(alpha = 0.9f)),
            )
            if (!isShow) RoundIconButton(
                dev.arrhub.ui.Glyph.Back, "Back", r.onDismiss,
                Modifier.statusBarsPadding().padding(start = 16.dp, top = 8.dp), overImage = true,
            )
        }
    }
}

/** Overview clamped to four lines; tap "More" for the rest. */
@Composable
private fun Overview(text: String) {
    var open by remember(text) { mutableStateOf(false) }
    var long by remember(text) { mutableStateOf(false) }
    Column(Modifier.animateContentSize()) {
        Text(
            text, style = MaterialTheme.typography.bodyLarge.copy(fontSize = 15.sp, lineHeight = 22.sp),
            color = MaterialTheme.colorScheme.subText,
            maxLines = if (open) Int.MAX_VALUE else 4, overflow = TextOverflow.Ellipsis,
            onTextLayout = { if (!open) long = it.hasVisualOverflow },
            modifier = Modifier.softTap(Modifier.clickable(enabled = long || open) { open = !open }),
        )
        if (long || open) {
            ButtonLabel(
                if (open) "Less" else "More",
                Modifier.softTap(Modifier.clickable { open = !open }, outset = 10.dp, corner = 20.dp).padding(vertical = 6.dp),
                style = MaterialTheme.typography.labelLarge,
            )
        }
    }
}

/** Status chip text and colour: on disk (green), missing (red), not released or partial (amber). */
private fun statusChip(item: MediaItem, service: ArrService): Pair<String, androidx.compose.ui.graphics.Color>? {
    if (!item.inLibrary) return null
    return if (service == ArrService.RADARR) {
        when {
            !item.missing -> "Downloaded" to StatusColors.good
            item.status.startsWith("Not yet") -> "Not released" to StatusColors.warn
            item.monitored -> "Missing" to StatusColors.bad
            else -> null
        }
    } else {
        val stats = item.raw.obj("statistics")
        val have = stats?.int("episodeFileCount") ?: 0
        val total = stats?.int("episodeCount") ?: 0
        when {
            total == 0 -> null
            have >= total -> "All episodes" to StatusColors.good
            have == 0 -> "None downloaded" to StatusColors.bad
            else -> "$have of $total episodes" to StatusColors.warn
        }
    }
}

/** Radarr's quality name for the file on disk, e.g. "Bluray-1080p". */
internal fun qualityName(item: MediaItem): String? =
    item.raw.obj("movieFile")?.obj("quality")?.obj("quality")?.str("name")?.takeIf { it.isNotBlank() && it != "Unknown" }

private fun infoFacts(item: MediaItem, service: ArrService, studio: String?): List<Pair<String, String>> {
    if (!item.inLibrary) return listOfNotNull(studio?.let { (if (service == ArrService.RADARR) "Studio" else "Network") to it })
    return if (service == ArrService.RADARR) {
        val file = item.raw.obj("movieFile") ?: return listOfNotNull(studio?.let { "Studio" to it })
        val mi = file.obj("mediaInfo")
        val video = listOfNotNull(
            mi?.str("videoCodec")?.takeIf { it.isNotBlank() },
            mi?.str("resolution")?.takeIf { it.isNotBlank() },
            mi?.str("videoDynamicRangeType")?.takeIf { it.isNotBlank() },
        ).joinToString(" · ")
        val channels = (mi?.get("audioChannels") as? kotlinx.serialization.json.JsonPrimitive)?.content
        val audio = listOfNotNull(mi?.str("audioCodec")?.takeIf { it.isNotBlank() }, channels?.takeIf { it != "0" }).joinToString(" ")
        listOfNotNull(
            qualityName(item)?.let { "Quality" to it },
            file.long("size")?.let { "Size" to formatBytesPublic(it) },
            video.takeIf { it.isNotBlank() }?.let { "Video" to it },
            audio.takeIf { it.isNotBlank() }?.let { "Audio" to it },
            studio?.let { "Studio" to it },
        )
    } else {
        val stats = item.raw.obj("statistics")
        listOfNotNull(
            stats?.let { "Episodes" to "${it.int("episodeFileCount") ?: 0} of ${it.int("episodeCount") ?: 0}" },
            stats?.long("sizeOnDisk")?.let { "Size" to formatBytesPublic(it) },
            studio?.let { "Network" to it },
            item.raw.str("status")?.let { "Status" to it.replaceFirstChar { c -> c.uppercase() } },
        )
    }
}

/** Without Jellyfin: Sonarr's own seasons and episodes, showing what's on disk. */
@Composable
private fun SonarrEpisodes(client: ArrClient, seriesId: Int) {
    val eps = rememberLoader(client, seriesId) { client.episodes(seriesId) }
    when (val s = eps.state) {
        Load.Loading -> ProgressBar(Modifier.fillMaxWidth())
        is Load.Failed -> Text("Couldn't load episodes: ${s.message}", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        is Load.Ok -> {
            val bySeason = remember(s.value) { s.value.groupBy { it.season }.toSortedMap() }
            if (bySeason.isEmpty()) { Text("No episodes listed yet.", style = MaterialTheme.typography.bodySmall); return }
            val seasons = bySeason.keys.toList()
            var selected by remember(seasons) { mutableIntStateOf(seasons.indexOfLast { it > 0 }.takeIf { it >= 0 } ?: seasons.lastIndex) }
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    seasons.forEachIndexed { i, n -> PillChip(if (n == 0) "Specials" else "Season $n", i == selected, { selected = i }) }
                }
                val eps = bySeason[seasons[selected.coerceIn(0, seasons.lastIndex)]].orEmpty().sortedBy { it.number }
                Column { eps.forEachIndexed { i, e -> EpisodeLine(e, divider = i < eps.lastIndex) } }
            }
        }
    }
}

@Composable
private fun EpisodeLine(ep: EpisodeRef, divider: Boolean) {
    val cs = MaterialTheme.colorScheme
    // The mockup's row: number, title, and one word on the right (Downloaded, Missing, or the air date).
    val air = remember(ep.airDateUtc) { ep.airDateUtc?.let { runCatching { java.time.Instant.parse(it) }.getOrNull() } }
    val upcoming = air != null && air.isAfter(java.time.Instant.now())
    Column {
        Row(Modifier.fillMaxWidth().heightIn(min = 58.dp).padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("${ep.number}", style = MaterialTheme.typography.bodyLarge.copy(fontSize = 16.sp, fontWeight = FontWeight.SemiBold), color = cs.onSurfaceVariant, modifier = Modifier.width(38.dp))
            Text(ep.title, style = MaterialTheme.typography.bodyLarge.copy(fontSize = 17.sp, fontWeight = FontWeight.Medium), maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            Spacer(Modifier.width(12.dp))
            val (word, color) = when {
                ep.hasFile -> "Downloaded" to cs.onSurfaceVariant
                upcoming -> java.time.format.DateTimeFormatter.ofPattern("d MMM").withZone(java.time.ZoneId.systemDefault()).format(air) to cs.onSurfaceVariant
                else -> "Missing" to StatusColors.warn
            }
            Text(word, style = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.sp, fontWeight = FontWeight.Medium), color = color)
        }
        if (divider) androidx.compose.material3.HorizontalDivider(thickness = 1.dp, color = cs.outlineVariant)
    }
}

@Composable
private fun CastSection(client: ArrClient, item: MediaItem) {
    val cast = rememberLoader(client, item.raw) { client.cast(item) }
    val list = (cast.state as? Load.Ok<List<CastMember>>)?.value.orEmpty()
    if (list.isEmpty()) return
    Column(Modifier.padding(top = 22.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        SectionHeader("Cast")
        LazyRow(contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = Stream.edge), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            items(list) { c ->
                Column(Modifier.width(76.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(
                        Modifier.size(68.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceContainerHigh),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (c.photoUrl != null) {
                            AsyncImage(model = c.photoUrl, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.matchParentSize())
                        } else {
                            Icon(Icons.Filled.Person, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(c.name, style = MaterialTheme.typography.labelMedium, maxLines = 2, textAlign = TextAlign.Center, overflow = TextOverflow.Ellipsis)
                    c.character?.let {
                        Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, textAlign = TextAlign.Center, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}
