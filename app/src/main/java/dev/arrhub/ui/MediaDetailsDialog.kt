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
import androidx.compose.runtime.derivedStateOf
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
import dev.arrhub.jellyfin.findNow
import dev.arrhub.jellyfin.searchTitle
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import kotlinx.coroutines.launch
import dev.arrhub.api.lowQuality
import dev.arrhub.api.nothingToSearch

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

/** The page of a title in the library, opened from somewhere else (search, the calendar), with its files and removing it. */
@Composable
fun LibraryTitlePage(client: ArrClient, item: MediaItem, onDismiss: () -> Unit, onRemoved: () -> Unit = {}) {
    // Its newest copy, so the page follows what happens while it is open.
    val fresh = rememberLoader(client, item.id) { item.id?.let { client.title(it) } ?: item }
    RefreshOnQueueChange(client.service, fresh)
    val now = (fresh.state as? Load.Ok)?.value ?: item
    var files by remember(item.id) { mutableStateOf(false) }
    var removing by remember(item.id) { mutableStateOf(false) }
    val say = rememberSay()
    MediaDetailsDialog(client, now, onDismiss, onFiles = { files = true }, onDelete = { removing = true })
    if (files) MediaFilesDialog(client, now, onDismiss = { files = false; fresh.refresh() })
    if (removing) DeleteMediaDialog(client, listOf(now), onDismiss = { removing = false }, onDeleted = { ok, _ ->
        removing = false
        if (ok > 0) { say("Removed ${now.title}"); onRemoved(); onDismiss() } else say("Couldn't remove ${now.title}")
    })
}

/** Draws the page asked for through [LocalDetailsHost], if any. Put it last in the root so it covers everything. */
@Composable
fun DetailsHostOverlay(host: DetailsHost) {
    val r = host.current ?: return
    key(r.token, r.item.id ?: r.item.title) { DetailsPage(r) }
}

private enum class DetailsSheet { DOWNLOAD, PLAYERS, CAST, RELEASES }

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
    val monitoring = dev.arrhub.ui.rememberMonitoring(client, item, "Monitoring is on. It downloads when a release is found.", "Monitoring is off. It won't be downloaded or upgraded.")
    val monitored = monitoring.on
    var note by remember(item.id) { mutableStateOf<String?>(null) }
    var searching by remember(item.id) { mutableStateOf(false) }
    val upgrading = Upgrades.running(item)
    var sheet by remember(item.id) { mutableStateOf<DetailsSheet?>(null) }
    var downloading by remember(item.id) { mutableStateOf<JfItem?>(null) }
    val scope = rememberCoroutineScope()
    // What a search or an upgrade came to: on the page while it is open, as a message once it is closed.
    val toast = rememberSay()
    val here = remember { booleanArrayOf(true) }
    DisposableEffect(Unit) { onDispose { here[0] = false } }
    val tell: (String) -> Unit = { if (here[0]) note = it else toast(it) }
    val scroll = rememberScrollState()
    // Picking several episodes; the bar along the bottom says what can be done with them.
    val picks = remember(item.id) { Picks() }
    BackHandler(enabled = picks.on) { picks.stop() }
    val offline = dev.arrhub.jellyfin.rememberOfflineUser() != null
    val radarr = client as? dev.arrhub.api.RadarrClient
    val low = item.lowQuality?.takeIf { radarr != null && item.inLibrary }
    val cast = rememberLoader(client, item.id ?: item.title) { client.cast(item) }
    val people = (cast.state as? Load.Ok<List<CastMember>>)?.value.orEmpty()

    // What Play plays: the movie itself, or the show's half-watched or next episode.
    val nextUp = rememberLoader(jf?.id, matches) { if (isShow && jf != null) matches.episodeToPlay(jf) else null }
    val playable: JfItem? = if (isShow) (nextUp.state as? Load.Ok<JfItem?>)?.value else jf

    // A torrent on its way: it can be watched before it is complete.
    val arriving = dev.arrhub.jellyfin.rememberArriving(client, item.id, matches != null && (isShow || item.missing), tell)
    val coming = if (playable == null) arriving.first else null

    val setMonitored: () -> Unit = { monitoring.set(!monitoring.on, tell) }
    val search: () -> Unit = {
        if (item.nothingToSearch(service)) note = NOTHING_MONITORED
        else {
            searching = true
            dev.arrhub.jellyfin.AppScope.launch {
                tell(try {
                    client.searchTitle(item)
                } catch (e: Exception) { "Couldn't start a search: ${e.message ?: "unknown error"}" })
                searching = false
            }
        }
    }
    val upgrade: () -> Unit = { if (radarr != null) Upgrades.start(radarr, item, tell) }

    val show = if (isShow && item.id != null) rememberShowEpisodes(client, item.id, matches, jf, fileCount(item, service)) else null
    var pickedSeason by androidx.compose.runtime.saveable.rememberSaveable(item.id) { mutableStateOf<Int?>(null) }
    val season = show?.let { s -> pickedSeason?.takeIf { it in s.seasons } ?: s.start(playable?.season) }
    // Quality, Watched: the same questions as after Select in the library.
    val manage = if (item.inLibrary && item.id != null && r.action == null) titleActions(client, listOf(item), matches) else null
    val profiles = rememberLoader(client, manage != null) { if (manage != null) client.qualityProfiles() else emptyList() }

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
                            SlimText(metaLine(item, facts), 14.sp, FontWeight.Medium, cs.onSurfaceVariant, fit = true)
                            StatusLine(item, service, monitored, jf)
                            if (coming != null) SlimText(coming.words, 13.sp, FontWeight.Medium, cs.onSurfaceVariant)
                            when {
                                playable != null -> SlimText("Next up: " + listOfNotNull(playable.name, playable.leftText).joinToString(", "), 13.sp, FontWeight.Medium, cs.onSurfaceVariant, fit = true)
                                jf?.played == true && nextUp.state is Load.Ok -> SlimText("All watched", 13.sp, FontWeight.Medium, cs.onSurfaceVariant)
                            }
                        }
                    }
                } else {
                    Box(Modifier.fillMaxWidth().height(212.dp).background(cs.surfaceContainerHigh)) {
                        val pic = facts.fanartUrl ?: item.posterUrl
                        if (pic != null) AsyncImage(pic, null, contentScale = ContentScale.Crop, modifier = Modifier.matchParentSize())
                    }
                    Column(page(20), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            item.title, maxLines = 3, overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.headlineMedium.copy(fontSize = 27.sp, lineHeight = 33.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = (-0.54).sp),
                        )
                        metaLine(item, facts).takeIf { it.isNotEmpty() }?.let { SlimText(it, 14.sp, FontWeight.Medium, cs.onSurfaceVariant, fit = true) }
                        if (coming != null) DotLine(coming.words, LocalAccent.current) else StatusLine(item, service, monitored, jf)
                    }
                }

                Column(page(18), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    // A cam or telesync copy: said in one line, with the way out beside it.
                    if (low != null) Row(
                        Modifier.fillMaxWidth().background(cs.surfaceContainer, RoundedCornerShape(12.dp)).padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        SlimText("This copy is a $low.", 14.sp, FontWeight.SemiBold, modifier = Modifier.weight(1f))
                        InvertedButton(if (upgrading) "Searching" else "Upgrade", upgrade, enabled = !upgrading, corner = ButtonCorner, pad = 18.dp)
                    }
                    val resume = playable?.canResume == true
                    val act = r.action
                    val start: (JfItem, Boolean) -> Unit = { p, from -> dev.arrhub.jellyfin.playJellyfin(context, p, resume = from) }
                    when {
                        act != null -> MainButton(act.first, act.second, Modifier.fillMaxWidth(), icon = if (item.inLibrary) null else Glyph.Plus, iconSize = 20.dp)
                        !item.inLibrary || item.id == null -> {}
                        coming != null -> Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            if (coming.ready && !arriving.starting) MainButton("Play now${coming.code}", { note = null; arriving.play(coming) }, Modifier.fillMaxWidth(), icon = Glyph.Play)
                            else Box(Modifier.fillMaxWidth().height(52.dp).background(cs.surfaceVariant, RoundedCornerShape(12.dp)), contentAlignment = Alignment.Center) {
                                SlimText(if (arriving.starting) "Starting" else coming.whyNot, 16.sp, FontWeight.SemiBold, cs.onSurfaceVariant, Modifier.padding(horizontal = 12.dp), fit = true)
                            }
                            SlimBar(coming.progress)
                        }
                        playable == null -> if (isShow || item.missing) MainButton(if (searching) "Searching" else "Search", search, Modifier.fillMaxWidth(), icon = Glyph.Search, iconSize = 20.dp, enabled = !searching)
                        isShow -> MainButton((if (resume) "Resume " else "Play ") + (playable.episodeLabel ?: "next"), { start(playable, true) }, Modifier.fillMaxWidth(), icon = Glyph.Play)
                        resume -> ButtonRow(gap = 10.dp) {
                            MainButton("Resume", { start(playable, true) }, icon = Glyph.Play)
                            SideButton("Start over", { start(playable, false) }, icon = Glyph.Restart)
                        }
                        else -> MainButton(if (playable.played) "Play again" else "Play", { start(playable, false) }, Modifier.fillMaxWidth(), icon = Glyph.Play)
                    }
                    // Everything else you can do, in sight: no menu to look in.
                    if (act == null && item.inLibrary && item.id != null) Row(Modifier.fillMaxWidth().padding(top = 4.dp)) {
                        val m = Modifier.weight(1f)
                        if (isShow && playable != null && resume) ActionTile("Start over", Glyph.Restart, { start(playable, false) }, m)
                        if (!isShow && playable != null && offline) {
                            val entry = dev.arrhub.jellyfin.rememberOfflineEntry(playable.id)
                            ActionTile(dev.arrhub.jellyfin.downloadLabelShort(entry), if (entry?.done == true) Glyph.Check else Glyph.Download, { downloading = playable; sheet = DetailsSheet.DOWNLOAD }, m)
                        }
                        if (playable != null || coming != null || !(isShow || item.missing)) ActionTile(if (searching) "Searching" else "Search", Glyph.Search, search, m, enabled = !searching)
                        if (radarr != null && !item.missing) ActionTile(if (upgrading) "Searching" else "Upgrade", Glyph.Upgrade, upgrade, m, enabled = !upgrading)
                        if (isShow && people.isNotEmpty()) ActionTile("Actors", Glyph.People, { sheet = DetailsSheet.CAST }, m)
                        ActionTile(if (monitored) "Monitored" else "Monitor", if (monitored) Glyph.BookmarkFilled else Glyph.Bookmark, setMonitored, m, on = monitored)
                    }
                    note?.let { SlimText(it, 13.sp, FontWeight.Medium, cs.onSurfaceVariant, maxLines = 4) }
                }

                if (show != null) Episodes(
                    client, show, season, { pickedSeason = it }, matches, offline, page(14), picks, arriving, tell,
                    onDownload = { downloading = it; sheet = DetailsSheet.DOWNLOAD },
                )

                Column(page(18), verticalArrangement = Arrangement.spacedBy(18.dp)) {
                    Overview(item.overview?.ifBlank { null } ?: "No summary available.")
                    Column {
                        (fileFact(item, service) ?: ("None" to null).takeIf { r.onFiles != null })?.let { (main, detail) -> FactRow(if (service == ArrService.RADARR) "File" else "Files", main, detail, r.onFiles) }
                        if (people.isNotEmpty()) FactRow("Cast", castLine(people), null) { sheet = DetailsSheet.CAST }
                        facts.studioOrNetwork?.takeIf { it.isNotBlank() }?.let { FactRow(if (service == ArrService.RADARR) "Studio" else "Network", it, null, null) }
                        if (manage != null) {
                            val id = item.raw.int("qualityProfileId")
                            FactRow("Quality profile", (profiles.state as? Load.Ok)?.value?.firstOrNull { it.id == id }?.name ?: "Change", null, manage.quality)
                            manage.watched?.let { ask -> FactRow("Watched", watchedText(jf), null, ask) }
                            LinkRow("Choose a release") { sheet = DetailsSheet.RELEASES }
                        }
                        if (playable != null) LinkRow("Play on another device") { sheet = DetailsSheet.PLAYERS }
                        r.onDelete?.let { LinkRow("Remove from the library", cs.error, it) }
                    }
                }
            }
            // Back stays in reach: over the picture as a round button, and once the page has moved under it as a bar
            // with the title, so that it never sits on top of the text.
            val inset = androidx.compose.foundation.layout.WindowInsets.statusBars.getTop(LocalDensity.current)
            val barAt = if (isShow) 0 else with(LocalDensity.current) { (212.dp - 60.dp).roundToPx() } - inset
            val bar by remember(barAt) { derivedStateOf { scroll.value > barAt } }
            if (picks.on) BulkBar(picks, Modifier.align(Alignment.BottomCenter))
            if (bar) Box(Modifier.fillMaxWidth().background(cs.background)) { BackHeader(item.title, r.onDismiss) }
            else if (!isShow) RoundIconButton(
                Glyph.Back, "Back", r.onDismiss,
                Modifier.statusBarsPadding().padding(start = 16.dp, top = 8.dp), overImage = true,
            )
        }
    }

    when (sheet) {
        DetailsSheet.DOWNLOAD -> downloading?.let { d -> matches?.let { m -> dev.arrhub.jellyfin.DownloadSheet(m.client, d) { sheet = null } } }
        DetailsSheet.PLAYERS -> playable?.let { p -> matches?.let { m -> dev.arrhub.jellyfin.PlayersSheet(m.client, p) { sheet = null } } }
        DetailsSheet.CAST -> CastSheet(people) { sheet = null }
        DetailsSheet.RELEASES -> ReleaseChooser(client, item, show, season) { sheet = null }
        null -> {}
    }
}

internal const val NOTHING_MONITORED = "Nothing in this show is monitored, so there is nothing to search for. Use Select to search for episodes."

/** "Yes", "No", or how much of a show is left. */
internal fun watchedText(jf: JfItem?): String = when {
    jf == null || !jf.isSeries -> if (jf?.played == true) "Yes" else "No"
    (jf.unplayed ?: 0) == 0 -> "All"
    else -> "${jf.unplayed} left"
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
    val coming = Percents.of[service]?.get(item.id)?.let { "Downloading $it%" }
    if (service == ArrService.RADARR) {
        if (item.missing && coming != null) return listOfNotNull(coming, off).joinToString(" · ") to true
        val words = if (!item.missing) listOfNotNull("On disk", jf?.leftText, off)
        else listOfNotNull(if (item.status.startsWith("Not yet")) "Not released" else "Missing", nextRelease(item), off)
        return words.joinToString(" · ") to !item.missing
    }
    val stats = item.raw.obj("statistics")
    val have = stats?.int("episodeFileCount") ?: 0
    val total = stats?.int("episodeCount") ?: 0
    val words = listOfNotNull(item.raw.str("status")?.replaceFirstChar { it.uppercase() }, "$have of $total on disk".takeIf { total > 0 && (have > 0 || coming == null) }, coming.takeIf { have == 0 }, off)
    return if (words.isEmpty()) null else words.joinToString(" · ") to (have > 0 || coming != null)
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

/** Something to do rather than a fact: its name on the left, the arrow on the right, a hairline above. */
@Composable
private fun LinkRow(name: String, color: Color = MaterialTheme.colorScheme.onSurface, onClick: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    Column {
        androidx.compose.material3.HorizontalDivider(thickness = 1.dp, color = cs.outlineVariant)
        Row(Modifier.fillMaxWidth().height(51.dp).softTap(Modifier.clickable(onClick = onClick)), verticalAlignment = Alignment.CenterVertically) {
            SlimText(name, 14.sp, FontWeight.SemiBold, color, Modifier.weight(1f))
            Icon(Glyph.ChevronRight, null, Modifier.size(16.dp), tint = cs.onSurfaceVariant)
        }
    }
}

@Composable
internal fun CastSheet(people: List<CastMember>, onDismiss: () -> Unit) = AppSheet(onDismiss, "Actors") { _ ->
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
    /** How far its download is, in percent, while it is on its way. */
    val coming: Int? get() = if (missing) sonarr?.id?.let { Percents.episodes[it] } else null
    val line: String get() = when {
        jf?.canResume == true -> "In progress"
        jf?.played == true -> "Watched"
        jf?.runTimeTicks != null -> dev.arrhub.jellyfin.minutesText(jf.runTimeTicks)
        jf != null || sonarr?.hasFile == true -> "On disk"
        upcoming -> java.time.format.DateTimeFormatter.ofPattern("d MMM").withZone(java.time.ZoneId.systemDefault()).format(air)
        else -> coming?.let { "Downloading $it%" } ?: "Missing"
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
fun rememberShowEpisodes(client: ArrClient, seriesId: Int, matches: dev.arrhub.jellyfin.JellyfinMatches?, jf: JfItem?, files: Int): ShowEpisodes {
    val sonarr = rememberLoader(client, seriesId) { client.episodes(seriesId) }
    // Files that arrived or were deleted while the page is open: the episodes follow.
    val had = remember(seriesId) { intArrayOf(files) }
    androidx.compose.runtime.LaunchedEffect(files) { if (had[0] != files) { had[0] = files; sonarr.refresh() } }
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

/** The seasons, how many of the open one's episodes are on disk, and the episodes. */
@Composable
private fun Episodes(
    client: ArrClient, show: ShowEpisodes, season: Int?, onSeason: (Int) -> Unit, matches: dev.arrhub.jellyfin.JellyfinMatches?,
    offline: Boolean, modifier: Modifier, picks: Picks, arriving: dev.arrhub.jellyfin.ArrivingTitle, tell: (String) -> Unit, onDownload: (JfItem) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val context = LocalContext.current
    if (season == null) {
        Column(modifier) {
            when {
                show.loading -> ProgressBar(Modifier.fillMaxWidth())
                show.error != null -> {
                    SlimText("Couldn't load episodes: ${show.error}", 13.sp, color = cs.error, maxLines = 4)
                    SideButton("Try again", show.reload, Modifier.padding(top = 12.dp).width(220.dp))
                }
                else -> SlimText("No episodes listed yet.", 14.sp, color = cs.onSurfaceVariant)
            }
        }
        return
    }
    val numbers = show.seasons.keys.toList()
    val rows = show.seasons.getValue(season)
    if (picks.on) EpisodeBulk(client, rows, picks, matches, offline, show.reload)
    Column(modifier) {
        if (picks.on) PickHeader(picks, outdent = 10.dp)
        else {
            // The seasons get the whole width: beside a button the third one was cut off.
            TextTabs(numbers.map(::seasonName), numbers.indexOf(season), { onSeason(numbers[it]) }, Modifier.fillMaxWidth())
            Row(Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                SlimText(rows.onDiskText(), 13.sp, FontWeight.Medium, cs.onSurfaceVariant, Modifier.weight(1f), fit = true)
                SelectButton({ picks.start() })
            }
        }
        // Each line keeps its own state (a search's tick), also when another season takes its place.
        rows.forEach { e ->
            key(e.pickKey) { EpisodeLine(e, offline, picks, arriving.episode(e.sonarr?.id).takeIf { e.jf == null }, arriving.play, onPlay = { dev.arrhub.jellyfin.playJellyfin(context, it, resume = true) }, onDownload = onDownload, onSearch = { id -> tell(client.findNow(dev.arrhub.api.ReleaseTarget.Episode(id), e.title)) }) }
        }
    }
}

@Composable
private fun EpisodeLine(e: EpisodeRow, offline: Boolean, picks: Picks, coming: dev.arrhub.jellyfin.Arriving?, onPlayNow: (dev.arrhub.jellyfin.Arriving) -> Unit, onPlay: (JfItem) -> Unit, onDownload: (JfItem) -> Unit, onSearch: suspend (Int) -> Unit) {
    val cs = MaterialTheme.colorScheme
    val jf = e.jf
    Column {
        Row(Modifier.fillMaxWidth().heightIn(min = 59.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(
                Modifier.weight(1f).heightIn(min = 59.dp).let { if (picks.on) it.softTap(Modifier.clickable { picks.toggle(e.pickKey) }) else if (jf != null) it.softTap(Modifier.clickable { onPlay(jf) }) else if (coming?.ready == true) it.softTap(Modifier.clickable { onPlayNow(coming) }) else it },
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                if (picks.on) SelectBadge(e.pickKey in picks, onPicture = false)
                SlimText("${e.number ?: ""}", 15.sp, FontWeight.SemiBold, cs.onSurfaceVariant, Modifier.widthIn(min = 22.dp))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    SlimText(e.title, 16.sp, FontWeight.SemiBold)
                    SlimText(coming?.words ?: e.line, 13.sp, FontWeight.Medium, if (e.missing) cs.primary else cs.onSurfaceVariant)
                }
            }
            if (picks.on) {} else if (jf != null && offline) DownloadGlyph(jf, e.title) { onDownload(jf) }
            else if (coming?.ready == true) Box(
                Modifier.offset(x = 10.dp).size(44.dp).clip(RoundedCornerShape(ButtonCorner)).clickable { onPlayNow(coming) }.semantics { contentDescription = "Play now ${e.title}" },
                contentAlignment = Alignment.Center,
            ) { Icon(Glyph.Play, null, Modifier.size(20.dp), tint = cs.onSurface) }
            else if (e.missing && e.coming == null && e.sonarr != null) SearchGlyph(e.title) { onSearch(e.sonarr.id) }
        }
        androidx.compose.material3.HorizontalDivider(thickness = 1.dp, color = cs.outlineVariant)
    }
}

/** Looks for one missing episode; a tick once the search has started. */
@Composable
private fun SearchGlyph(title: String, onSearch: suspend () -> Unit) {
    var state by remember { mutableStateOf(0) } // 1 asking, 2 started, 3 failed
    Box(
        Modifier.offset(x = 10.dp).size(44.dp).clip(RoundedCornerShape(ButtonCorner))
            .clickable(enabled = state != 1 && state != 2) { state = 1; dev.arrhub.jellyfin.AppScope.launch { state = if (runCatching { onSearch() }.isSuccess) 2 else 3 } }
            .semantics { contentDescription = when (state) { 2 -> "Searching for $title"; 3 -> "Couldn't search for $title. Try again"; else -> "Search for $title" } },
        contentAlignment = Alignment.Center,
    ) {
        val cs = MaterialTheme.colorScheme
        Icon(when (state) { 2 -> Glyph.Check; 3 -> Glyph.Warning; else -> Glyph.Search }, null, Modifier.size(22.dp), tint = if (state == 3) cs.error else cs.onSurface.copy(alpha = if (state == 1) 0.4f else 1f))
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
