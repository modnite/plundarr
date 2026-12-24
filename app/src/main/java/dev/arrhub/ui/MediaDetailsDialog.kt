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
import dev.arrhub.jellyfin.JfItem
import dev.arrhub.jellyfin.episodes
import dev.arrhub.jellyfin.leftText
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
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

private enum class DetailsSheet { MORE, DOWNLOAD, PLAYERS, CAST }

@Composable
fun DetailsPage(r: DetailsRequest) {
    BackHandler { r.onDismiss() }
    val client = r.client
    val item = r.item
    val service = client.service
    val facts = remember(item) { item.facts() }
    val cs = MaterialTheme.colorScheme
    val context = LocalContext.current
    val matches = if (item.inLibrary) dev.arrhub.jellyfin.rememberJellyfinMatches() else null
    val jf = matches?.forItem(service, item)
    val isShow = service == ArrService.SONARR && item.inLibrary
    var monitored by remember(item.id) { mutableStateOf(item.monitored) }
    var note by remember(item.id) { mutableStateOf<String?>(null) }
    var searching by remember(item.id) { mutableStateOf(false) }
    var upgrading by remember(item.id) { mutableStateOf(false) }
    var sheet by remember(item.id) { mutableStateOf<DetailsSheet?>(null) }
    var downloading by remember(item.id) { mutableStateOf<JfItem?>(null) }
    val scope = rememberCoroutineScope()
    val scroll = rememberScrollState()
    // Picking several episodes; the bar along the bottom says what can be done with them.
    val picks = remember(item.id) { Picks() }
    BackHandler(enabled = picks.on) { picks.stop() }
    val offline = dev.arrhub.jellyfin.rememberOfflineUser() != null
    val radarr = client as? dev.arrhub.api.RadarrClient
    val low = item.lowQuality?.takeIf { radarr != null && item.inLibrary }
    val cast = rememberLoader(client, item.raw) { client.cast(item) }
    val people = (cast.state as? Load.Ok<List<CastMember>>)?.value.orEmpty()

    // What Play plays: the movie itself, or the show's half-watched or next episode.
    val nextUp = rememberLoader(jf?.id, matches) { if (isShow && jf != null) matches.episodeFor(jf) else null }
    val playable: JfItem? = if (isShow) (nextUp.state as? Load.Ok<JfItem?>)?.value else jf

    val setMonitored: () -> Unit = {
        val want = !monitored
        monitored = want
        scope.launch {
            note = try {
                client.setMonitored(item, want)
                if (want) "Monitoring is on. It downloads when a release is found." else "Monitoring is off. It won't be downloaded or upgraded."
            } catch (e: Exception) { monitored = !want; "Couldn't change monitoring: ${e.message ?: "unknown error"}" }
        }
    }
    val search: () -> Unit = {
        searching = true
        scope.launch {
            note = try {
                if (client.searchNow(item) != null) "Search started. It shows in Activity if a release is found." else "Couldn't start a search."
            } catch (e: Exception) { "Couldn't start a search: ${e.message ?: "unknown error"}" }
            searching = false
        }
    }
    val upgrade: () -> Unit = {
        upgrading = true
        scope.launch {
            note = try { radarr!!.upgrade(item).describe(item.title) }
            catch (e: Exception) { "Couldn't search for an upgrade: ${e.message ?: "unknown error"}" }
            upgrading = false
        }
    }
    val more = { sheet = DetailsSheet.MORE }

    Surface(Modifier.fillMaxSize(), color = cs.background, contentColor = cs.onBackground) {
        Box(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().verticalScroll(scroll).navigationBarsPadding().padding(bottom = if (picks.on) 100.dp else 28.dp)) {
                fun page(top: Int) = Modifier.padding(top = top.dp).padding(horizontal = Stream.edge).widthIn(max = 720.dp).fillMaxWidth()
                if (isShow) {
                    BackHeader(item.title, r.onDismiss)
                    Row(page(16), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        Box(Modifier.width(96.dp).height(144.dp).clip(RoundedCornerShape(10.dp)).background(cs.surfaceContainerHigh)) {
                            item.posterUrl?.let { AsyncImage(it, null, contentScale = ContentScale.Crop, modifier = Modifier.matchParentSize()) }
                        }
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                            SlimText(metaLine(item, facts), 14.sp, FontWeight.Medium, cs.onSurfaceVariant, maxLines = 2)
                            StatusLine(item, service, monitored, jf)
                            when {
                                playable != null -> SlimText("Next up: " + listOfNotNull(playable.name, playable.leftText).joinToString(", "), 13.sp, FontWeight.Medium, cs.onSurfaceVariant, maxLines = 2)
                                jf?.played == true && nextUp.state is Load.Ok -> SlimText("All watched", 13.sp, FontWeight.Medium, cs.onSurfaceVariant)
                            }
                        }
                    }
                } else {
                    Box(Modifier.fillMaxWidth().height(200.dp).background(cs.surfaceContainerHigh)) {
                        val pic = facts.fanartUrl ?: item.posterUrl
                        if (pic != null) AsyncImage(pic, null, contentScale = ContentScale.Crop, modifier = Modifier.matchParentSize())
                    }
                    Column(page(20), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            item.title, maxLines = 3, overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.headlineMedium.copy(fontSize = 30.sp, lineHeight = 36.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.6).sp),
                        )
                        metaLine(item, facts).takeIf { it.isNotEmpty() }?.let { SlimText(it, 14.sp, FontWeight.Medium, cs.onSurfaceVariant, maxLines = 2) }
                        StatusLine(item, service, monitored, jf)
                    }
                }

                Column(page(18), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    // A cam or telesync copy: said in one line, with the way out beside it.
                    if (low != null) Row(
                        Modifier.fillMaxWidth().background(cs.surfaceContainer, RoundedCornerShape(16.dp)).padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        SlimText("This copy is a $low.", 14.sp, FontWeight.SemiBold, modifier = Modifier.weight(1f))
                        InvertedButton(if (upgrading) "Searching" else "Upgrade", upgrade, enabled = !upgrading, corner = 12.dp, pad = 18.dp)
                    }
                    val resume = playable?.canResume == true
                    val act = r.action
                    when {
                        act != null -> MainButton(act.first, act.second, Modifier.fillMaxWidth(), icon = if (item.inLibrary) null else Glyph.Plus, iconSize = 20.dp)
                        !item.inLibrary || item.id == null -> {}
                        isShow -> Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            if (playable != null) MainButton(
                                (if (resume) "Resume " else "Play ") + (playable.episodeLabel ?: "next"),
                                { dev.arrhub.jellyfin.playJellyfin(context, playable, resume = true) }, Modifier.weight(1f), icon = Glyph.Play,
                            ) else MainButton(if (searching) "Searching" else "Search", search, Modifier.weight(1f), icon = Glyph.Search, iconSize = 20.dp, enabled = !searching)
                            SideButton("More", more, Modifier.widthIn(min = 107.dp), icon = Glyph.MoreHorizontal)
                        }
                        else -> {
                            if (playable != null) {
                                MainButton(
                                    if (resume) "Resume ${dev.arrhub.jellyfin.clock(playable.positionTicks)}" else if (playable.played) "Play again" else "Play",
                                    { dev.arrhub.jellyfin.playJellyfin(context, playable, resume = resume) }, Modifier.fillMaxWidth(), icon = Glyph.Play,
                                )
                                playable.progress?.let { SlimBar(it) }
                            } else if (item.missing) MainButton(if (searching) "Searching" else "Search", search, Modifier.fillMaxWidth(), icon = Glyph.Search, iconSize = 20.dp, enabled = !searching)
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                val half = Modifier.weight(1f)
                                if (playable != null && offline) {
                                    val entry = dev.arrhub.jellyfin.rememberOfflineEntry(playable.id)
                                    SideButton(dev.arrhub.jellyfin.downloadLabelShort(entry), { downloading = playable; sheet = DetailsSheet.DOWNLOAD }, half, icon = if (entry?.done == true) Glyph.Check else Glyph.Download)
                                } else if (playable != null && resume) SideButton("Restart", { dev.arrhub.jellyfin.playJellyfin(context, playable, resume = false) }, half, icon = Glyph.Restart)
                                else SideButton(if (monitored) "Monitored" else "Monitor", setMonitored, half, icon = if (monitored) Glyph.Check else Glyph.Bookmark)
                                SideButton("More", more, half, icon = Glyph.MoreHorizontal)
                            }
                        }
                    }
                    note?.let { SlimText(it, 13.sp, FontWeight.Medium, cs.onSurfaceVariant, maxLines = 4) }
                }

                if (isShow && item.id != null) Episodes(
                    client, item.id, matches, jf, playable?.season, offline, page(20), picks,
                    onDownload = { downloading = it; sheet = DetailsSheet.DOWNLOAD },
                )

                Column(page(18), verticalArrangement = Arrangement.spacedBy(18.dp)) {
                    Overview(item.overview?.ifBlank { null } ?: "No summary available.")
                    Column {
                        fileFact(item, service)?.let { (main, detail) -> FactRow(if (service == ArrService.RADARR) "File" else "Files", main, detail, r.onFiles) }
                        if (people.isNotEmpty()) FactRow("Cast", castLine(people), null) { sheet = DetailsSheet.CAST }
                        facts.studioOrNetwork?.takeIf { it.isNotBlank() }?.let { FactRow(if (service == ArrService.RADARR) "Studio" else "Network", it, null, null) }
                    }
                }
            }
            // Once scrolled, a band behind the status bar keeps the clock readable over the page.
            if (scroll.value > 0) Box(
                Modifier.fillMaxWidth().windowInsetsTopHeight(androidx.compose.foundation.layout.WindowInsets.statusBars)
                    .background(cs.background.copy(alpha = 0.9f)),
            )
            if (picks.on) BulkBar(picks, Modifier.align(Alignment.BottomCenter))
            if (!isShow) RoundIconButton(
                Glyph.Back, "Back", r.onDismiss,
                Modifier.statusBarsPadding().padding(start = 16.dp, top = 8.dp), overImage = true,
            )
        }
    }

    // A row that opens another sheet sets it after this one has slid away, so closing must not clear the new one.
    when (sheet) {
        DetailsSheet.MORE -> AppSheet({ if (sheet == DetailsSheet.MORE) sheet = null }, item.title) { s ->
            val rows = buildList<@Composable (Boolean) -> Unit> {
                if (playable != null && (playable.canResume || isShow)) add { d ->
                    SlimRow(if (isShow) "Play ${playable.episodeLabel ?: "it"} from the start" else "Restart", { s.close { dev.arrhub.jellyfin.playJellyfin(context, playable, resume = false) } }, glyph = Glyph.Restart, height = 60.dp, divider = d)
                }
                if (playable != null) add { d -> SlimRow("Play on another device", { s.close { sheet = DetailsSheet.PLAYERS } }, glyph = Glyph.Antenna, height = 60.dp, divider = d, chevron = true) }
                if (isShow && playable != null && offline) add { d ->
                    SlimRow("Download ${playable.episodeLabel ?: "next episode"}", { s.close { downloading = playable; sheet = DetailsSheet.DOWNLOAD } }, glyph = Glyph.Download, height = 60.dp, divider = d, chevron = true)
                }
                add { d -> SlimSwitchRow("Monitored", monitored, { setMonitored() }, glyph = Glyph.Bookmark, height = 60.dp, divider = d) }
                add { d -> SlimRow(if (searching) "Searching" else "Search", { s.close(search) }, glyph = Glyph.Search, height = 60.dp, divider = d, enabled = !searching) }
                if (radarr != null && !item.missing) add { d -> SlimRow(if (upgrading) "Looking for an upgrade" else "Upgrade", { s.close(upgrade) }, glyph = Glyph.Upgrade, height = 60.dp, divider = d, enabled = !upgrading) }
                r.onFiles?.let { open -> add { d -> SlimRow("Files", { s.close(open) }, glyph = Glyph.File, value = fileCount(item, service).toString(), height = 60.dp, divider = d, chevron = true) } }
                r.onDelete?.let { remove -> add { d -> SlimRow("Remove", { s.close(remove) }, glyph = Glyph.Trash, height = 60.dp, divider = d, chevron = true) } }
            }
            rows.forEachIndexed { i, row -> row(i < rows.lastIndex) }
        }
        DetailsSheet.DOWNLOAD -> downloading?.let { d -> matches?.let { m -> dev.arrhub.jellyfin.DownloadSheet(m.client, d) { sheet = null } } }
        DetailsSheet.PLAYERS -> playable?.let { p -> matches?.let { m -> dev.arrhub.jellyfin.PlayersSheet(m.client, p) { sheet = null } } }
        DetailsSheet.CAST -> CastSheet(people) { sheet = null }
        null -> {}
    }
}

/** "2024 · 2h 08m · PG-13 · Drama · ★ 7.4"; for a show, the seasons in place of the running time. */
internal fun metaLine(item: MediaItem, facts: dev.arrhub.api.MediaFacts): String {
    val seasons = facts.extra?.substringBefore(" · ")
    return (listOfNotNull(item.year?.toString(), seasons ?: facts.runtimeMinutes?.let(::runtimeText), facts.certification) +
        facts.genres.take(2) + listOfNotNull(facts.rating?.let { "★ %.1f".format(it) })).joinToString(" · ")
}

/**
 * What is on disk, and whether that is good news (the dot takes the accent) or not: "On disk · 1h 26m left",
 * "Missing · Digital release 29 Dec", "Continuing · 21 of 24 on disk".
 */
internal fun statusWords(item: MediaItem, service: ArrService, monitored: Boolean, jf: JfItem?): Pair<String, Boolean>? {
    if (!item.inLibrary) return null
    val off = "Unmonitored".takeIf { !monitored }
    if (service == ArrService.RADARR) {
        val words = if (!item.missing) listOfNotNull("On disk", jf?.leftText, off)
        else listOfNotNull(if (item.status.startsWith("Not yet")) "Not released" else "Missing", nextRelease(item), off)
        return words.joinToString(" · ") to !item.missing
    }
    val stats = item.raw.obj("statistics")
    val have = stats?.int("episodeFileCount") ?: 0
    val total = stats?.int("episodeCount") ?: 0
    val words = listOfNotNull(item.raw.str("status")?.replaceFirstChar { it.uppercase() }, "$have of $total on disk".takeIf { total > 0 }, off)
    return if (words.isEmpty()) null else words.joinToString(" · ") to (have > 0)
}

@Composable
private fun StatusLine(item: MediaItem, service: ArrService, monitored: Boolean, jf: JfItem?) {
    val (words, good) = statusWords(item, service, monitored, jf) ?: return
    DotLine(words, if (good) LocalAccent.current else MaterialTheme.colorScheme.onSurfaceVariant)
}

/** "Digital release 29 Dec": the next date a missing movie can be had from, or null when they have all passed. */
private fun nextRelease(item: MediaItem): String? {
    val now = java.time.Instant.now()
    fun date(key: String) = item.raw.str(key)?.let { runCatching { java.time.Instant.parse(it) }.getOrNull() }?.takeIf { it.isAfter(now) }
    val (word, at) = listOfNotNull(
        date("digitalRelease")?.let { "Digital release" to it }, date("physicalRelease")?.let { "Disc release" to it },
    ).minByOrNull { it.second } ?: date("inCinemas")?.let { "In cinemas" to it } ?: return null
    val day = at.atZone(java.time.ZoneOffset.UTC).toLocalDate()
    val pattern = if (day.year == java.time.LocalDate.now().year) "d MMM" else "d MMM yyyy"
    return "$word ${day.format(java.time.format.DateTimeFormatter.ofPattern(pattern))}"
}

internal fun fileCount(item: MediaItem, service: ArrService): Int =
    if (service == ArrService.RADARR) (if (item.missing) 0 else 1) else item.raw.obj("statistics")?.int("episodeFileCount") ?: 0

/** The one File line: "Bluray-1080p · 8.4 GB" over "H.264 · DTS-HD 5.1", or a show's files and size. */
internal fun fileFact(item: MediaItem, service: ArrService): Pair<String, String?>? {
    if (!item.inLibrary) return null
    if (service != ArrService.RADARR) {
        val stats = item.raw.obj("statistics") ?: return null
        val n = stats.int("episodeFileCount") ?: 0
        if (n == 0) return null
        return listOfNotNull("$n file" + if (n == 1) "" else "s", stats.long("sizeOnDisk")?.let(::formatBytesPublic)).joinToString(" · ") to null
    }
    val file = item.raw.obj("movieFile") ?: return null
    val mi = file.obj("mediaInfo")
    val channels = (mi?.get("audioChannels") as? kotlinx.serialization.json.JsonPrimitive)?.content
    val audio = listOfNotNull(mi?.str("audioCodec")?.takeIf { it.isNotBlank() }, channels?.takeIf { it != "0" }).joinToString(" ")
    val detail = listOfNotNull(
        mi?.str("videoCodec")?.takeIf { it.isNotBlank() }, mi?.str("videoDynamicRangeType")?.takeIf { it.isNotBlank() }, audio.takeIf { it.isNotBlank() },
    ).joinToString(" · ")
    val main = listOfNotNull(qualityName(item), file.long("size")?.let(::formatBytesPublic)).joinToString(" · ")
    return main.ifEmpty { "On disk" } to detail.ifEmpty { null }
}

internal fun castLine(people: List<CastMember>): String =
    people.take(2).joinToString(", ") { it.name } + if (people.size > 2) ", ${people.size - 2} more" else ""

/** Name in grey on the left, value on the right, a hairline above; an arrow when it opens something. */
@Composable
private fun FactRow(name: String, value: String, detail: String?, onClick: (() -> Unit)?) {
    val cs = MaterialTheme.colorScheme
    Column {
        androidx.compose.material3.HorizontalDivider(thickness = 1.dp, color = cs.outlineVariant)
        Row(
            Modifier.fillMaxWidth().heightIn(min = 51.dp).let { if (onClick != null) it.softTap(Modifier.clickable(onClick = onClick)) else it },
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SlimText(name, 14.sp, FontWeight.Medium, cs.onSurfaceVariant)
            Column(Modifier.weight(1f).padding(vertical = 6.dp), horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                SlimText(value, 14.sp, FontWeight.SemiBold)
                if (detail != null) SlimText(detail, 12.sp, FontWeight.Medium, cs.onSurfaceVariant)
            }
            if (onClick != null) Icon(Glyph.ChevronRight, null, Modifier.size(16.dp), tint = cs.onSurfaceVariant)
        }
    }
}

@Composable
internal fun CastSheet(people: List<CastMember>, onDismiss: () -> Unit) = AppSheet(onDismiss, "Cast") { _ ->
    val cs = MaterialTheme.colorScheme
    people.forEachIndexed { i, c ->
        Row(Modifier.fillMaxWidth().tvFocusable().height(64.dp).padding(horizontal = if (dev.arrhub.tv.LocalIsTv.current) 9.dp else 0.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Box(Modifier.size(44.dp).clip(CircleShape).background(cs.surfaceContainerHigh), contentAlignment = Alignment.Center) {
                if (c.photoUrl != null) AsyncImage(c.photoUrl, null, contentScale = ContentScale.Crop, modifier = Modifier.matchParentSize())
                else Icon(Icons.Filled.Person, null, tint = cs.onSurfaceVariant)
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                SlimText(c.name, 16.sp, FontWeight.SemiBold)
                c.character?.takeIf { it.isNotBlank() }?.let { SlimText(it, 13.sp, FontWeight.Medium, cs.onSurfaceVariant) }
            }
        }
        if (i < people.lastIndex) androidx.compose.material3.HorizontalDivider(thickness = 1.dp, color = cs.outlineVariant)
    }
}

/** One episode, from Sonarr (what exists and what is on disk) and Jellyfin (what can play and what was watched). */
class EpisodeRow(val number: Int?, val title: String, val sonarr: EpisodeRef?, val jf: JfItem?) {
    val onDisk get() = sonarr?.hasFile ?: (jf != null)
    private val air = sonarr?.airDateUtc?.let { runCatching { java.time.Instant.parse(it) }.getOrNull() }
    private val upcoming = air != null && air.isAfter(java.time.Instant.now())
    val missing get() = jf == null && sonarr?.hasFile != true && !upcoming
    val line: String = when {
        jf?.canResume == true -> "In progress"
        jf?.played == true -> "Watched"
        jf?.runTimeTicks != null -> dev.arrhub.jellyfin.minutesText(jf.runTimeTicks)
        jf != null || sonarr?.hasFile == true -> "On disk"
        upcoming -> java.time.format.DateTimeFormatter.ofPattern("d MMM").withZone(java.time.ZoneId.systemDefault()).format(air)
        else -> "Missing"
    }
}

fun seasonName(n: Int) = if (n == 0) "Specials" else "Season $n"
fun List<EpisodeRow>.onDiskText() = "${count { it.onDisk }} of $size on disk"

/** A show's episodes by season, from both servers; empty while loading or when neither has any. */
class ShowEpisodes(val seasons: Map<Int, List<EpisodeRow>>, val loading: Boolean, val error: String?, val reload: () -> Unit = {}) {
    /** The season you are in, then the first with something unwatched, then the newest. */
    fun start(next: Int?): Int? = next?.takeIf { it in seasons }
        ?: seasons.keys.firstOrNull { n -> n > 0 && seasons.getValue(n).any { it.jf != null && !it.jf.played } }
        ?: seasons.keys.lastOrNull { it > 0 } ?: seasons.keys.lastOrNull()
}

@Composable
fun rememberShowEpisodes(client: ArrClient, seriesId: Int, matches: dev.arrhub.jellyfin.JellyfinMatches?, jf: JfItem?): ShowEpisodes {
    val sonarr = rememberLoader(client, seriesId) { client.episodes(seriesId) }
    val jellyfin = rememberLoader(jf?.id, matches) { if (jf != null && matches != null) matches.client.episodes(matches.userId, jf.id, null) else emptyList() }
    val known = (sonarr.state as? Load.Ok<List<EpisodeRef>>)?.value.orEmpty()
    val playable = (jellyfin.state as? Load.Ok<List<JfItem>>)?.value.orEmpty()
    val seasons = remember(known, playable) {
        val bySeason = java.util.TreeMap<Int, MutableList<EpisodeRow>>()
        val inJellyfin = playable.groupBy { it.season to it.episode }
        known.forEach { e -> bySeason.getOrPut(e.season) { mutableListOf() } += EpisodeRow(e.number, e.title, e, inJellyfin[e.season to e.number]?.firstOrNull()) }
        val have = known.mapTo(HashSet<Pair<Int?, Int?>>()) { it.season to it.number }
        playable.filter { (it.season to it.episode) !in have }.forEach { bySeason.getOrPut(it.season ?: 0) { mutableListOf() } += EpisodeRow(it.episode, it.name, null, it) }
        bySeason.mapValues { (_, l) -> l.sortedBy { it.number ?: Int.MAX_VALUE } }
    }
    return ShowEpisodes(seasons, sonarr.state is Load.Loading || jellyfin.state is Load.Loading, (sonarr.state as? Load.Failed)?.message) { sonarr.reload(); jellyfin.reload() }
}

/** The season button, how many of its episodes are on disk, and the episodes. */
@Composable
private fun Episodes(
    client: ArrClient, seriesId: Int, matches: dev.arrhub.jellyfin.JellyfinMatches?, jf: JfItem?, nextSeason: Int?,
    offline: Boolean, modifier: Modifier, picks: Picks, onDownload: (JfItem) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val context = LocalContext.current
    val show = rememberShowEpisodes(client, seriesId, matches, jf)
    var picked by androidx.compose.runtime.saveable.rememberSaveable(seriesId) { mutableStateOf<Int?>(null) }
    var choosing by remember { mutableStateOf(false) }
    val season = picked?.takeIf { it in show.seasons } ?: show.start(nextSeason)
    if (season == null) {
        Column(modifier) {
            when {
                show.loading -> ProgressBar(Modifier.fillMaxWidth())
                show.error != null -> SlimText("Couldn't load episodes: ${show.error}", 13.sp, color = cs.error, maxLines = 4)
                else -> SlimText("No episodes listed yet.", 14.sp, color = cs.onSurfaceVariant)
            }
        }
        return
    }
    val numbers = show.seasons.keys.toList()
    val rows = show.seasons.getValue(season)
    if (picks.on) EpisodeBulk(client, rows, picks, matches, offline, show.reload)
    Column(modifier) {
        if (picks.on) PickHeader(picks, Modifier.padding(bottom = 4.dp), outdent = 10.dp)
        else Row(Modifier.fillMaxWidth().padding(bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(
                Modifier.height(44.dp).softTap(Modifier.clickable(enabled = numbers.size > 1, onClickLabel = "Choose a season") { choosing = true }),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                SlimText(seasonName(season), 20.sp, FontWeight.Bold)
                if (numbers.size > 1) Icon(Glyph.ChevronDown, null, Modifier.size(20.dp))
            }
            Spacer(Modifier.weight(1f))
            SlimText(rows.onDiskText(), 13.sp, FontWeight.Medium, cs.onSurfaceVariant)
            Spacer(Modifier.width(10.dp))
            SelectButton({ picks.start() })
        }
        rows.forEach { e -> EpisodeLine(e, offline, picks, onPlay = { dev.arrhub.jellyfin.playJellyfin(context, it, resume = true) }, onDownload = onDownload) }
    }
    if (choosing) PickSheet("Season", numbers.map(::seasonName), numbers.indexOf(season), { choosing = false }, numbers.map { show.seasons.getValue(it).onDiskText() }) { picked = numbers[it] }
}

@Composable
private fun EpisodeLine(e: EpisodeRow, offline: Boolean, picks: Picks, onPlay: (JfItem) -> Unit, onDownload: (JfItem) -> Unit) {
    val cs = MaterialTheme.colorScheme
    val jf = e.jf
    Column {
        Row(Modifier.fillMaxWidth().heightIn(min = 59.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(
                Modifier.weight(1f).heightIn(min = 59.dp).let { if (picks.on) it.softTap(Modifier.clickable { picks.toggle(e.pickKey) }) else if (jf != null) it.softTap(Modifier.clickable { onPlay(jf) }) else it },
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                if (picks.on) SelectBadge(e.pickKey in picks, onPicture = false)
                SlimText("${e.number ?: ""}", 15.sp, FontWeight.SemiBold, cs.onSurfaceVariant, Modifier.widthIn(min = 22.dp))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    SlimText(e.title, 16.sp, FontWeight.SemiBold)
                    SlimText(e.line, 13.sp, FontWeight.Medium, if (e.missing) cs.primary else cs.onSurfaceVariant)
                }
            }
            if (jf != null && offline && !picks.on) DownloadGlyph(jf, e.title) { onDownload(jf) }
        }
        androidx.compose.material3.HorizontalDivider(thickness = 1.dp, color = cs.outlineVariant)
    }
}

/** The episode's own download button: the arrow, a ring while it downloads, a tick once it is on the phone. */
@Composable
private fun DownloadGlyph(jf: JfItem, title: String, onClick: () -> Unit) {
    val entry = dev.arrhub.jellyfin.rememberOfflineEntry(jf.id)
    val cs = MaterialTheme.colorScheme
    Box(
        Modifier.offset(x = 10.dp).size(44.dp).clip(CircleShape).clickable(onClick = onClick)
            .semantics { contentDescription = if (entry?.done == true) "$title is on this phone" else "Download $title" },
        contentAlignment = Alignment.Center,
    ) {
        when {
            entry == null -> Icon(Glyph.Download, null, Modifier.size(22.dp))
            entry.done -> Icon(Glyph.Check, null, Modifier.size(22.dp), tint = cs.primary)
            entry.failed -> Icon(Glyph.Warning, null, Modifier.size(22.dp), tint = cs.error)
            else -> {
                val p = entry.percent
                if (p != null && p > 0f) androidx.compose.material3.CircularProgressIndicator({ p / 100f }, Modifier.size(24.dp), color = cs.primary, strokeWidth = 2.5.dp)
                else androidx.compose.material3.CircularProgressIndicator(Modifier.size(24.dp), color = cs.primary, strokeWidth = 2.5.dp)
            }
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

/** Radarr's quality name for the file on disk, e.g. "Bluray-1080p". */
internal fun qualityName(item: MediaItem): String? =
    item.raw.obj("movieFile")?.obj("quality")?.obj("quality")?.str("name")?.takeIf { it.isNotBlank() && it != "Unknown" }
