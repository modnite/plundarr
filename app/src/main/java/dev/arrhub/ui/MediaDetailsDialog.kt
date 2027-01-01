package dev.arrhub.ui

import androidx.compose.ui.graphics.compositeOver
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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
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
    val onFiles: ((season: Int?) -> Unit)?,
    val onDelete: (() -> Unit)?,
    /** Where Back goes, in words. Null: the library. */
    val back: String? = null,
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
    onFiles: ((season: Int?) -> Unit)? = null,
    onDelete: (() -> Unit)? = null,
    back: String? = null,
) {
    val host = LocalDetailsHost.current
    val token = remember { Any() }
    val request = DetailsRequest(token, client, item, onDismiss, action, onFiles, onDelete, back)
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
fun LibraryTitlePage(client: ArrClient, item: MediaItem, onDismiss: () -> Unit, onRemoved: () -> Unit = {}, back: String? = null) {
    // Its newest copy, so the page follows what happens while it is open.
    val fresh = rememberLoader(client, item.id) { item.id?.let { client.title(it) } ?: item }
    RefreshOnQueueChange(client.service, fresh)
    val now = (fresh.state as? Load.Ok)?.value ?: item
    var files by remember(item.id) { mutableStateOf(false) }
    var filesOf by remember(item.id) { mutableStateOf<Int?>(null) }
    var removing by remember(item.id) { mutableStateOf(false) }
    val say = rememberSay()
    MediaDetailsDialog(client, now, onDismiss, onFiles = { files = true; filesOf = it }, onDelete = { removing = true }, back = back)
    if (files) MediaFilesDialog(client, now, filesOf, onDismiss = { files = false; fresh.refresh() })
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
    val limited = dev.arrhub.auth.OwnKey.limited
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
    val density = LocalDensity.current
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

    val parent = r.back ?: service.label()
    val picture = facts.fanartUrl ?: item.posterUrl
    val art = remember { GlassArt() }
    art.image = rememberSoftArt(picture)
    val heroHeight = if (isShow) 380.dp else 420.dp
    // Where the episodes begin: past that the seasons stay at the top, with Back to the show and Select.
    var episodesAt by remember(item.id) { mutableIntStateOf(Int.MAX_VALUE) }
    val inset = androidx.compose.foundation.layout.WindowInsets.statusBars.getTop(LocalDensity.current)
    val headerPx = with(LocalDensity.current) { 56.dp.roundToPx() } + inset
    val pinned by remember(headerPx) { derivedStateOf { episodesAt != Int.MAX_VALUE && scroll.value > episodesAt - headerPx } }
    val moved by remember(headerPx) { derivedStateOf { scroll.value > headerPx } }
    val space = LocalNavSpace.current

    Surface(Modifier.fillMaxSize(), color = cs.background, contentColor = cs.onBackground) {
        ArtGround(if (isShow) null else picture) { Box(Modifier.fillMaxSize()) {
            Box(Modifier.fillMaxWidth().height(heroHeight).graphicsLayer { translationY = -scroll.value.toFloat(); alpha = if (scroll.value > size.height) 0f else 1f; compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.Offscreen }.glassSource(art)) {
                if (picture != null) AsyncImage(picture, null, contentScale = ContentScale.Crop, alignment = androidx.compose.ui.BiasAlignment(if (isShow) 0.2f else -0.1f, -1f), modifier = Modifier.matchParentSize())
                val b = Color.Black
                val veil = if (cs.background.luminance() > 0.5f) cs.background else b
                Box(Modifier.matchParentSize().background(
                    if (isShow) androidx.compose.ui.graphics.Brush.verticalGradient(0f to veil.copy(alpha = 0.73f), 0.2f to veil.copy(alpha = 0.4f), 0.4f to veil.copy(alpha = 0.53f), 0.72f to veil.copy(alpha = 0.87f), 1f to veil)
                    else androidx.compose.ui.graphics.Brush.verticalGradient(0f to veil.copy(alpha = 0.53f), 0.3f to veil.copy(alpha = 0f), 0.44f to veil.copy(alpha = 0f), 0.72f to veil.copy(alpha = 0.47f), 1f to veil.copy(alpha = 0.6f)),
                ))
                if (!isShow) Box(Modifier.matchParentSize().drawBehind { drawRect(androidx.compose.ui.graphics.Brush.verticalGradient(0.55f to b, 1f to Color.Transparent), blendMode = androidx.compose.ui.graphics.BlendMode.DstIn) })
            }
            Column(
                Modifier.fillMaxSize().verticalScroll(scroll).statusBarsPadding().padding(start = 20.dp, end = 20.dp, top = if (isShow) 74.dp else 154.dp, bottom = 24.dp + if (picks.on) 176.dp else space.coerceAtLeast(24.dp)).widthIn(max = 720.dp),
            ) {
                val light = Color(0xFFE2E2E6).takeIf { cs.background.luminance() < 0.5f } ?: cs.subText
                val resume = playable?.canResume == true
                BigTitle(item.title)
                val status = statusWords(item, service, monitored, jf)?.first
                if (isShow) {
                    SlimText(status ?: metaLine(item, facts), 15.5.sp, FontWeight.Normal, light, Modifier.padding(top = 4.dp), fit = true)
                    val next = when {
                        coming != null -> coming.words
                        playable != null -> "Next: " + listOfNotNull(playable.episode?.let { "episode $it" + if (playable.name.isNotBlank()) ", ${playable.name}" else "" } ?: playable.name, playable.leftText).joinToString(" · ")
                        jf?.played == true && nextUp.state is Load.Ok -> "All watched"
                        else -> null
                    }
                    if (next != null) SlimText(next, 15.5.sp, FontWeight.Medium, modifier = Modifier.padding(top = 4.dp), fit = true)
                } else {
                    metaLine(item, facts).takeIf { it.isNotEmpty() }?.let { SlimText(it, 15.5.sp, FontWeight.Normal, light, Modifier.padding(top = 4.dp), fit = true) }
                    (coming?.words ?: listOfNotNull(status, low?.let { "a $it" }).joinToString(" · ").ifEmpty { null })?.let { SlimText(it, 15.5.sp, FontWeight.Medium, modifier = Modifier.padding(top = 4.dp), fit = true) }
                }
                Spacer(Modifier.height(16.dp))

                val act = r.action
                val start: (JfItem, Boolean) -> Unit = { p, from -> dev.arrhub.jellyfin.playJellyfin(context, p, resume = from) }
                val wide = Modifier.fillMaxWidth()
                val big = if (isShow) 56.dp else 58.dp
                val watched = manage?.watched
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    // The main thing, then what goes with watching it, two to a line.
                    val side = mutableListOf<PanelItem>()
                    when {
                        act != null -> MainButton(act.first, act.second, wide, icon = if (item.inLibrary) null else Glyph.Download, height = big)
                        !item.inLibrary || item.id == null -> {}
                        coming != null -> {
                            SlimBar(coming.progress, Modifier.padding(bottom = 4.dp))
                            MainButton(if (arriving.starting) "Starting" else if (coming.ready) "Play now" + coming.episode?.let { ", episode ${it.episode}" }.orEmpty() else coming.whyNot, { note = null; arriving.play(coming) }, wide, icon = Glyph.Play, enabled = coming.ready && !arriving.starting, height = big)
                            side += PanelItem("See the download", Glyph.Activity) { r.onDismiss(); PendingSettings.queue.value = true }
                        }
                        playable == null -> if (isShow || item.missing) {
                            MainButton(if (searching) "Searching" else "Search", search, wide, icon = Glyph.Search, enabled = !searching, height = big)
                            if (manage != null && !limited) side += PanelItem("Choose a release", Glyph.ListView) { sheet = DetailsSheet.RELEASES }
                        }
                        isShow -> MainButton((if (resume) "Resume" else "Play") + (playable.episode?.let { " episode $it" } ?: ""), { start(playable, true) }, wide, icon = Glyph.Play, height = big)
                        else -> MainButton(if (resume) "Resume" else if (playable.played) "Play again" else "Play", { start(playable, resume) }, wide, icon = Glyph.Play, height = big)
                    }
                    if (act == null && item.inLibrary && item.id != null) {
                        if (low != null && !limited) side += PanelItem(if (upgrading) "Looking for a better copy" else "Look for a better copy", Glyph.Upgrade, !upgrading, upgrade)
                        if (playable != null && resume) side += PanelItem("Start over", Glyph.Restart) { start(playable, false) }
                        if (watched != null && playable != null) side += PanelItem("Watched", Glyph.Eye, onClick = watched)
                        if (!isShow && playable != null && offline) {
                            val entry = dev.arrhub.jellyfin.rememberOfflineEntry(playable.id)
                            side += PanelItem(dev.arrhub.jellyfin.downloadLabelShort(entry), if (entry?.done == true) Glyph.Check else Glyph.Download) { downloading = playable; sheet = DetailsSheet.DOWNLOAD }
                        }
                        if (!isShow && playable != null) side += PanelItem("Another device", Glyph.Tv) { sheet = DetailsSheet.PLAYERS }
                    }
                    if (low != null && !limited && act == null && side.isNotEmpty()) side.removeAt(0).let { SideButton(it.label, it.onClick, wide, it.icon, it.enabled) }
                    side.chunked(2).forEach { line -> ButtonRow(wide, gap = 10.dp) { line.forEach { SideButton(it.label, it.onClick, icon = it.icon, enabled = it.enabled) } } }
                }
                note?.let { Prose(it, Modifier.padding(top = 12.dp), 15.5.sp) }
                if (coming != null) Prose("You can start watching while the rest arrives. It is ready in a few seconds.", Modifier.padding(top = 16.dp), 15.5.sp, light)
                else if (!isShow) Overview(item.overview?.ifBlank { null } ?: "No summary available.", Modifier.padding(top = 16.dp), light)

                val main = playable != null || coming != null
                if (act == null && item.inLibrary && item.id != null) Manage(listOfNotNull(
                    if (limited) null else PanelItem(if (monitored) "Monitored" else "Monitor", if (monitored) Glyph.BookmarkFilled else Glyph.Bookmark, onClick = setMonitored),
                    if (main || !(isShow || item.missing)) PanelItem(if (searching) "Searching" else "Search", Glyph.Search, !searching, search) else null,
                    if (radarr != null && !limited && !item.missing && low == null) PanelItem(if (upgrading) "Searching" else "Upgrade", Glyph.Upgrade, !upgrading, upgrade) else null,
                    if (manage != null && !limited && (main || !(isShow || item.missing))) PanelItem("Releases", Glyph.ListView) { sheet = DetailsSheet.RELEASES } else null,
                    if (manage != null && !limited) PanelItem("Quality", Glyph.Film, onClick = manage.quality) else null,
                    if (watched != null && playable == null) PanelItem("Watched", Glyph.Eye, onClick = watched) else null,
                    r.onFiles?.takeIf { !limited && fileCount(item, service) > 0 }?.let { PanelItem("Files", Glyph.Folder, onClick = { it(season) }) },
                    if (people.isNotEmpty()) PanelItem("Actors", Glyph.People) { sheet = DetailsSheet.CAST } else null,
                    r.onDelete?.takeIf { !limited }?.let { PanelItem("Remove", Glyph.Trash, onClick = it) },
                ))
                else if (people.isNotEmpty()) SideButton("Actors", { sheet = DetailsSheet.CAST }, wide.padding(top = 10.dp), icon = Glyph.People)

                if (show != null) Episodes(
                    client, show, season, { pickedSeason = it }, matches, offline,
                    Modifier.padding(top = 16.dp).onGloballyPositioned { episodesAt = (it.positionInParent().y + with(density) { (if (isShow) 74.dp else 154.dp).toPx() } + inset).toInt() },
                    picks, arriving, picture, tell, onDownload = { downloading = it; sheet = DetailsSheet.DOWNLOAD },
                )
                if (isShow) Overview(item.overview?.ifBlank { null } ?: "No summary available.", Modifier.padding(top = 16.dp), light)
                facts.studioOrNetwork?.takeIf { it.isNotBlank() }?.let { SlimText(if (isShow) "${metaLine(item, facts)} · $it" else it, 14.5.sp, FontWeight.Normal, cs.onSurfaceVariant, Modifier.padding(top = 12.dp), fit = true) }
            }
            // The header stays in reach; the page fades out under it once it has moved.
            Column(Modifier.fillMaxWidth().then(
                if (pinned || picks.on) Modifier.background(cs.background)
                else if (moved) Modifier.background(androidx.compose.ui.graphics.Brush.verticalGradient(0f to cs.background.copy(alpha = 0.95f), 0.7f to cs.background.copy(alpha = 0.8f), 1f to Color.Transparent)) else Modifier,
            ).statusBarsPadding().padding(start = 20.dp, end = 20.dp, top = 14.dp, bottom = if (moved || picks.on) 14.dp else 0.dp)) {
                androidx.compose.runtime.CompositionLocalProvider(LocalGlassArt provides if (moved) null else art) {
                    if (picks.on) PickHeader(picks)
                    else Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        if (pinned) BackButton(item.title, { scope.launch { scroll.animateScrollTo(0) } }, Modifier.weight(1f, fill = false).padding(end = 8.dp))
                        else BackButton(parent, r.onDismiss, Modifier.weight(1f, fill = false).padding(end = 8.dp))
                        if (pinned) SelectButton({ picks.start() })
                        else if (isShow && playable != null) ActionButton("Another device", Glyph.Tv, { sheet = DetailsSheet.PLAYERS })
                    }
                }
                if ((pinned || picks.on) && show != null && season != null) SeasonTabs(show, season, { pickedSeason = it }, Modifier.padding(top = 10.dp), 17.5.sp, !picks.on)
            }
            if (picks.on) BulkBar(picks, Modifier.align(Alignment.BottomCenter))
        } }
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
    val coming = Percents.of[service]?.get(item.id)?.let { dev.arrhub.api.comingWords(it) }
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

/** What isn't about watching: one panel of glass under its own heading. Settings has a switch that hides it. */
@Composable
private fun Manage(items: List<PanelItem>) {
    if (!rememberManageShown() || items.isEmpty()) return
    SlimHeading("Manage", top = 14.dp, bottom = 8.dp)
    GlassPanel(items, columns = 4)
}

@Composable
internal fun CastSheet(people: List<CastMember>, about: List<String> = emptyList(), onDismiss: () -> Unit) = AppSheet(onDismiss, if (people.isEmpty()) "About" else "Actors", foot = if (dev.arrhub.tv.LocalIsTv.current) null else ({ sheet -> MainButton("Close", { sheet.close {} }) })) { _ ->
    val cs = MaterialTheme.colorScheme
    val tv = dev.arrhub.tv.LocalIsTv.current
    // A show's TV page has no room for its summary, so it is here, above who is in it.
    about.forEachIndexed { i, it -> Prose(it, Modifier.padding(bottom = if (i == about.lastIndex) 14.dp else 6.dp), 15.5.sp, if (i == 0 && about.size > 1) cs.onSurfaceVariant else cs.subText) }
    people.forEach { c ->
        SlimRow(
            c.name, null, if (tv) Modifier.tvFocusable() else Modifier, sub = c.character?.takeIf { it.isNotBlank() }, height = 64.dp, tvHeight = 68.dp,
            picture = {
                Box(Modifier.size(if (tv) 46.dp else 48.dp).clip(CircleShape).background(cs.onSurface.copy(alpha = 0.14f).let { if (tv) it.compositeOver(cs.surfaceContainerHigh) else it }), contentAlignment = Alignment.Center) {
                    if (c.photoUrl != null) AsyncImage(c.photoUrl, null, contentScale = ContentScale.Crop, modifier = Modifier.matchParentSize())
                    else SlimText(c.name.split(" ").filter { it.isNotBlank() }.let { w -> listOfNotNull(w.firstOrNull(), w.lastOrNull()?.takeIf { w.size > 1 }) }.joinToString("") { it.take(1).uppercase() }, 16.sp, FontWeight.Medium)
                }
            },
        )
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
        jf != null || sonarr?.hasFile == true -> "On disk"
        upcoming -> java.time.format.DateTimeFormatter.ofPattern("d MMM").withZone(java.time.ZoneId.systemDefault()).format(air)
        else -> coming?.let { dev.arrhub.api.comingWords(it) } ?: "Missing"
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

/** The seasons as words, and under them how many of the open one's episodes are on disk. */
@Composable
private fun SeasonTabs(show: ShowEpisodes, season: Int, onSeason: (Int) -> Unit, modifier: Modifier, size: androidx.compose.ui.unit.TextUnit, count: Boolean) = Column(modifier) {
    val numbers = show.seasons.keys.toList()
    TextTabs(numbers.map(::seasonName), numbers.indexOf(season), { onSeason(numbers[it]) }, Modifier.fillMaxWidth(), size = size, gap = 22.dp)
    if (count) SlimText(show.seasons.getValue(season).onDiskText(), 15.sp, FontWeight.Normal, MaterialTheme.colorScheme.onSurfaceVariant, fit = true)
}

/** The seasons with Select beside them, then the open one's episodes. */
@Composable
private fun Episodes(
    client: ArrClient, show: ShowEpisodes, season: Int?, onSeason: (Int) -> Unit, matches: dev.arrhub.jellyfin.JellyfinMatches?,
    offline: Boolean, modifier: Modifier, picks: Picks, arriving: dev.arrhub.jellyfin.ArrivingTitle, showPicture: String?, tell: (String) -> Unit, onDownload: (JfItem) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val context = LocalContext.current
    if (season == null) {
        Column(modifier) {
            when {
                show.loading -> ProgressBar(Modifier.fillMaxWidth())
                show.error != null -> {
                    Prose("Couldn't load the episodes. ${show.error}")
                    SideButton("Try again", show.reload, Modifier.padding(top = 12.dp).fillMaxWidth(), icon = Glyph.Restart)
                }
                else -> Prose("No episodes listed yet.")
            }
        }
        return
    }
    val rows = show.seasons.getValue(season)
    if (picks.on) EpisodeBulk(client, rows, picks, matches, offline, show.reload)
    Column(modifier) {
        val numbers = show.seasons.keys.toList()
        Row(Modifier.fillMaxWidth().padding(bottom = 10.dp).heightIn(min = 42.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            // A little smaller than elsewhere, so that three fit beside the button; more than that scroll.
            TextTabs(numbers.map(::seasonName), numbers.indexOf(season), { onSeason(numbers[it]) }, Modifier.weight(1f), size = 15.5.sp, gap = 13.dp)
            if (!picks.on) SelectButton({ picks.start() })
        }
        // Each line keeps its own state (a search's tick), also when another season takes its place.
        rows.forEach { e ->
            key(e.pickKey) {
                val picture = e.jf?.let { j -> matches?.client?.imageUrl(j.id, 300) }
                EpisodeLine(e, picture, showPicture, offline, picks, arriving.episode(e.sonarr?.id).takeIf { e.jf == null }, arriving.play, onPlay = { dev.arrhub.jellyfin.playJellyfin(context, it, resume = true) }, onDownload = onDownload, onSearch = { id -> tell(client.findNow(dev.arrhub.api.ReleaseTarget.Episode(id), e.title)) })
            }
        }
    }
}

/** One episode: its picture, "3. Sundae" with where it stands, and at the end the one thing to do with it. */
@Composable
private fun EpisodeLine(e: EpisodeRow, picture: String?, showPicture: String?, offline: Boolean, picks: Picks, coming: dev.arrhub.jellyfin.Arriving?, onPlayNow: (dev.arrhub.jellyfin.Arriving) -> Unit, onPlay: (JfItem) -> Unit, onDownload: (JfItem) -> Unit, onSearch: suspend (Int) -> Unit) {
    val cs = MaterialTheme.colorScheme
    val jf = e.jf
    Row(Modifier.fillMaxWidth().padding(bottom = 12.dp).heightIn(min = 70.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        Row(
            Modifier.weight(1f).let { if (picks.on) it.softTap(Modifier.clickable { picks.toggle(e.pickKey) }) else if (jf != null) it.softTap(Modifier.clickable(onClickLabel = "Play") { onPlay(jf) }) else if (coming?.ready == true) it.softTap(Modifier.clickable(onClickLabel = "Play now") { onPlayNow(coming) }) else it },
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            // An episode that isn't there yet has the show's picture, dimmed.
            AsyncImage(picture ?: showPicture, null, Modifier.size(124.dp, 70.dp).clip(RoundedCornerShape(12.dp)).background(cs.surfaceVariant).graphicsLayer { alpha = if (picture == null) 0.45f else 1f }, contentScale = ContentScale.Crop)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                SlimText(listOfNotNull(e.number?.let { "$it." }, e.title).joinToString(" "), 17.sp, FontWeight.Medium, fit = true)
                val line = coming?.words ?: jf?.leftText ?: e.line
                SlimText(line, 14.5.sp, FontWeight.Normal, if (e.missing || jf?.canResume == true) cs.onSurface else cs.onSurfaceVariant, fit = true)
                (jf?.progress ?: coming?.progress ?: e.coming?.let { it / 100f })?.let { SlimBar(it, Modifier.padding(top = 2.dp), height = 4.dp) }
            }
        }
        if (picks.on) SelectBadge(e.pickKey in picks, onPicture = false)
        else if (jf != null && offline) DownloadCell(jf, e.title) { onDownload(jf) }
        else if (coming?.ready == true) EndCell("Play now", Glyph.Play, "Play now ${e.title}") { onPlayNow(coming) }
        else if (e.missing && e.coming == null && e.sonarr != null) SearchCell(e.title) { onSearch(e.sonarr.id) }
    }
}

@Composable
private fun EndCell(label: String, icon: androidx.compose.ui.graphics.vector.ImageVector, description: String, enabled: Boolean = true, onClick: () -> Unit) =
    PanelCell(PanelItem(label, icon, enabled, onClick), Modifier.width(68.dp).semantics { contentDescription = description }, height = 66.dp, icon = 21.dp, fontSize = 12.5.sp)

/** Looks for one missing episode; a tick once the search has started. */
@Composable
private fun SearchCell(title: String, onSearch: suspend () -> Unit) {
    var state by remember { mutableStateOf(0) } // 1 asking, 2 started, 3 failed
    EndCell(
        when (state) { 1, 2 -> "Searching"; 3 -> "Try again"; else -> "Search" }, when (state) { 2 -> Glyph.Check; 3 -> Glyph.Warning; else -> Glyph.Search },
        when (state) { 2 -> "Searching for $title"; 3 -> "Couldn't search for $title. Try again"; else -> "Search for $title" }, enabled = state != 1 && state != 2,
    ) { state = 1; dev.arrhub.jellyfin.AppScope.launch { state = if (runCatching { onSearch() }.isSuccess) 2 else 3 } }
}

/** The episode's own download: the arrow, how far it is while it downloads, a tick once it is on the phone. */
@Composable
private fun DownloadCell(jf: JfItem, title: String, onClick: () -> Unit) {
    val entry = dev.arrhub.jellyfin.rememberOfflineEntry(jf.id)
    EndCell(
        when { entry == null -> "Download"; entry.done -> "Saved"; entry.failed -> "Failed"; else -> entry.percent?.takeIf { it > 0f }?.let { "${it.toInt()}%" } ?: "Waiting" },
        when { entry?.done == true -> Glyph.Check; entry?.failed == true -> Glyph.Warning; else -> Glyph.Download },
        if (entry?.done == true) "$title is on this phone" else "Download $title", onClick = onClick,
    )
}

/** What it is about, clamped to four lines with the rest one tap away. */
@Composable
private fun Overview(text: String, modifier: Modifier, color: Color) {
    var open by remember(text) { mutableStateOf(false) }
    var long by remember(text) { mutableStateOf(false) }
    Column(modifier.animateContentSize()) {
        Text(
            text, style = MaterialTheme.typography.bodyLarge.copy(fontSize = 15.5.sp, lineHeight = 23.sp), color = color,
            maxLines = if (open) Int.MAX_VALUE else 4, overflow = TextOverflow.Ellipsis,
            onTextLayout = { if (!open) long = it.hasVisualOverflow },
            modifier = Modifier.softTap(Modifier.clickable(enabled = long || open) { open = !open }),
        )
        if (long || open) SlimText(if (open) "Show less" else "Read it all", 15.sp, FontWeight.SemiBold, modifier = Modifier.softTap(Modifier.clickable { open = !open }, outset = 8.dp).padding(vertical = 8.dp))
    }
}

/** Radarr's quality name for the file on disk, e.g. "Bluray-1080p". */
internal fun qualityName(item: MediaItem): String? =
    item.raw.obj("movieFile")?.obj("quality")?.obj("quality")?.str("name")?.takeIf { it.isNotBlank() && it != "Unknown" }
