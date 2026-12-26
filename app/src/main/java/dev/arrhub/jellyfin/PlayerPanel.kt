package dev.arrhub.jellyfin

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.arrhub.tv.LocalIsTv
import dev.arrhub.ui.Glyph
import dev.arrhub.ui.SlimText
import dev.arrhub.ui.ActionButton
import dev.arrhub.ui.CapText
import dev.arrhub.ui.MainButton
import dev.arrhub.ui.Prose
import dev.arrhub.ui.SegmentedSwitch
import dev.arrhub.ui.SideButton
import dev.arrhub.ui.onColorFor
import dev.arrhub.ui.tvRowTap
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.mediarouter.media.MediaRouter
import kotlinx.coroutines.launch
import androidx.compose.ui.node.invalidateDraw
import kotlinx.coroutines.delay

private val SIZES = listOf(0.75f to "Small", 1f to "Normal", 1.3f to "Large", 1.6f to "Huge")
internal val SPEEDS = listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f)

/** The room a panel takes at its side of the picture (left on a TV, right on a phone); subtitles and messages keep clear of it. */
internal fun panelWidth(isTv: Boolean): Dp = if (isTv) 398.dp else 302.dp

/** How high each of [rows] rows is. On a TV five just fit; with more, the last one in sight is cut in half, which shows that the list goes on. */
@Composable
private fun rowHeight(rows: Int): Dp = if (!LocalIsTv.current) 43.dp else if (rows == 5) 42.dp else 46.dp

/**
 * The player's panels, one for each button (Subtitles, Audio, Speed, Together, Cast, Download), and the pages behind the
 * Subtitles rows: one glass box beside the picture, over the bar and the buttons on a TV, at the right on a phone. A tap on the
 * picture or Back closes it; a page behind a row goes back to its panel first. The remote stays inside it and starts on the
 * current choice.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun PlayerPanel(
    c: PlayerController, menu: Menu, isTv: Boolean, onMenu: (Menu) -> Unit,
) {
    val first = remember(menu) { FocusRequester() }
    val dismiss = { onMenu(Menu.NONE) }
    val shape = RoundedCornerShape(22.dp)
    BoxWithConstraints(if (isTv) Modifier.fillMaxSize() else Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing.union(WindowInsets(22.dp, 14.dp, 22.dp, 14.dp)))) {
        val upright = maxHeight > maxWidth
        val place = when {
            isTv -> Modifier.align(Alignment.TopStart).padding(start = 48.dp, top = 92.dp)
            upright -> Modifier.align(Alignment.BottomCenter)
            else -> Modifier.align(Alignment.CenterEnd)
        }
        val size = when {
            isTv -> Modifier.width(350.dp).heightIn(max = 268.dp)
            upright -> Modifier.fillMaxWidth().height(332.dp)
            else -> Modifier.width(280.dp).fillMaxHeight()
        }
        AnimatedVisibility(
            visibleState = remember { MutableTransitionState(false).apply { targetState = true } }, modifier = place,
            enter = slideInHorizontally { if (isTv) -it / 6 else it / 6 } + fadeIn(), exit = fadeOut(),
        ) {
            Column(
                size.clip(shape).background(PlayerGlass)
                    // Taps on the panel's empty space don't reach the picture.
                    .pointerInput(Unit) { detectTapGestures { } }
                    .focusProperties { exit = { FocusRequester.Cancel } }
                    .focusGroup()
                    .padding(start = 10.dp, end = 10.dp, top = 12.dp),
            ) {
                // The rows draw their own highlight: drop the app-wide TV indication here, which would add a second one.
                CompositionLocalProvider(androidx.compose.foundation.LocalIndication provides PressOnlyIndication) { CapText(1.15f) {
                    SlimText(menu.title(c, isTv), 19.sp, FontWeight.Medium, OnPicture, Modifier.padding(start = 14.dp, end = 14.dp, top = if (isTv) 2.dp else 4.dp, bottom = if (isTv) 8.dp else 10.dp), fit = true)
                    val scroll = remember(menu) { androidx.compose.foundation.ScrollState(0) }
                    Column(Modifier.fillMaxWidth().weight(1f, fill = !isTv).padding(bottom = 6.dp).verticalScroll(scroll).padding(bottom = 6.dp)) {
                        when (menu) {
                            Menu.SUBTITLES -> SubtitleRows(c, first, onMenu)
                            Menu.AUDIO -> AudioRows(c, first)
                            Menu.ONLINE -> OnlineSection(c, first) { onMenu(Menu.SUBTITLES) }
                            Menu.TIMING -> TimingPanel(c, first)
                            Menu.SPEED -> SpeedRows(c, first)
                            Menu.DOWNLOAD -> DownloadPanel(c, first, dismiss)
                            Menu.TOGETHER -> TogetherPanel(c, first)
                            Menu.CAST -> CastPanel(first, dismiss)
                            Menu.VOLUME -> VolumePanel(first)
                            Menu.NONE -> Unit
                        }
                    }
                } }
            }
        }
    }
    LaunchedEffect(menu) { delay(60); runCatching { first.requestFocus() } }
}

private fun Menu.title(c: PlayerController, tv: Boolean): String = when (this) {
    Menu.ONLINE -> if (tv) "${c.subLanguage.name} subtitles online" else "Find ${c.subLanguage.name} subtitles"
    Menu.SUBTITLES -> "Subtitles"; Menu.AUDIO -> "Audio"; Menu.SPEED -> "Speed"
    Menu.TIMING -> "Subtitle timing and size"; Menu.DOWNLOAD -> "Download"
    Menu.TOGETHER -> if (tv && c.sync.inGroup) "You’re in ${c.sync.groupName ?: "a group"}" else "Watch together"
    Menu.CAST -> "Cast to"; Menu.VOLUME -> "TV volume"; Menu.NONE -> ""
}

/** "SRT", "PGS": the format as people know it. Only shown where two tracks have the same name. */
private fun JfMediaStream.formatTag(): String? =
    codec?.uppercase()?.replace("SUBRIP", "SRT")?.replace("HDMV_PGS_SUBTITLE", "PGS")?.replace("PGSSUB", "PGS")?.replace("DVD_SUBTITLE", "DVD")

/** Names that occur more than once get what tells them apart behind them. */
private fun <T> tellApart(items: List<T>, name: (T) -> String, extra: (T) -> String?): List<String> {
    val names = items.map(name)
    return items.mapIndexed { i, x -> if (names.count { it == names[i] } > 1) listOfNotNull(names[i], extra(x)).joinToString(" · ") else names[i] }
}

@Composable
private fun SubtitleRows(c: PlayerController, first: FocusRequester, onMenu: (Menu) -> Unit) {
    val tv = LocalIsTv.current
    val streams = c.playback?.subtitleStreams.orEmpty()
    val names = tellApart(streams, ::subtitleName) { it.formatTag() }
    val h = if (tv) rowHeight(streams.size + 1 + (if (c.local) 0 else 1) + (if (c.casting) 0 else 1)) else 45.dp
    PanelRow("Off", c.subtitleIndex < 0, focus = if (c.subtitleIndex < 0) first else null, height = h) { c.selectSubtitle(-1) }
    streams.forEachIndexed { i, s ->
        PanelRow(names[i], c.subtitleIndex == s.index, now = "On now", focus = if (c.subtitleIndex == s.index) first else null, height = h) { c.selectSubtitle(s.index) }
    }
    if (!tv && !(c.local && c.casting)) Box(Modifier.padding(horizontal = 14.dp, vertical = 8.dp).fillMaxWidth().height(1.dp).background(Color(0x26FFFFFF)))
    // A download plays offline with the subtitles saved beside it.
    if (!c.local) PanelRow("Find more online", height = h, icon = if (tv) null else Glyph.Search) { onMenu(Menu.ONLINE) }
    // The TV draws cast subtitles itself, so timing, size and style only apply on this device.
    if (!c.casting) PanelRow("Timing and size", height = h, icon = if (tv) null else Glyph.Speed) { onMenu(Menu.TIMING) }
}

private fun subtitleName(s: JfMediaStream): String {
    val lang = SubtitleLanguages.nameOf(s.language)
    val own = s.name?.takeIf { n -> lang == null || !(n.equals(lang, true) || n.equals("SDH", true) || n.equals("Forced", true)) }
    return listOfNotNull(
        // "English SDH" already says English.
        if (lang != null && own?.startsWith(lang, true) == true) own
        else listOfNotNull(lang ?: own ?: s.title, own?.takeIf { lang != null }).joinToString(" · "),
        "SDH".takeIf { s.isHearingImpaired && own?.contains("SDH", true) != true }, "forced".takeIf { s.isForced && own?.contains("forced", true) != true },
    ).joinToString(" ")
}

@Composable
private fun AudioRows(c: PlayerController, first: FocusRequester) {
    val options = c.audioOptions
    if (options.isEmpty()) Note("This video has one audio track.")
    // Jellyfin names a track "English - DTS-HD MA - 5.1 - Default": the language and the channels say enough, unless two are alike.
    fun parts(o: AudioOption) = o.label.split(" - ").map { it.trim() }.filter { it.isNotBlank() && !it.equals("Default", true) }
    val channels = Regex("\\b(\\d\\.\\d|Stereo|Mono)\\b", RegexOption.IGNORE_CASE)
    fun name(o: AudioOption): String {
        val lang = SubtitleLanguages.nameOf(c.playback?.audioStreams?.firstOrNull { it.index == o.jfIndex }?.language)
        val p = parts(o)
        // What comes before the language is a name someone gave it, such as "Commentary".
        val at = p.indexOfFirst { it.equals(lang, true) }
        val own = if (at > 0) p.take(at).joinToString(" ") else null
        return listOfNotNull(own ?: lang ?: p.firstOrNull()?.replace(channels, "")?.trim()?.ifBlank { null } ?: o.label, channels.find(o.label)?.value?.lowercase()?.takeIf { own == null }).distinct().joinToString(" ")
    }
    val names = tellApart(options, ::name) { o -> parts(o).filterNot { channels.containsMatchIn(it) }.lastOrNull() }
    options.forEachIndexed { i, o ->
        PanelRow(names[i], o.selected, now = "On now", height = rowHeight(options.size), focus = if (o.selected || (i == 0 && options.none { it.selected })) first else null) { c.selectAudio(o) }
    }
}

/** Every speed in a list, the current one ticked. */
@Composable
private fun SpeedRows(c: PlayerController, first: FocusRequester) {
    val at = SPEEDS.indices.minByOrNull { kotlin.math.abs(SPEEDS[it] - c.speed) } ?: 2
    SPEEDS.forEachIndexed { i, v ->
        PanelRow(if (v == 1f) "Normal" else speedLabel(v), i == at, height = rowHeight(SPEEDS.size), focus = first.takeIf { i == at }) { c.setSpeed(v) }
    }
    if (c.sync.inGroup) Note("Speed is yours only. The group stays in step on play, pause and seeking.")
}

/** The sizes to download, or Cancel / Remove once it is on the phone. */
@Composable
private fun DownloadPanel(c: PlayerController, first: FocusRequester, onDone: () -> Unit) {
    val jf = c.item; val client = c.jellyfin
    if (jf == null || client == null) return
    val lines = rememberDownloadLines(client, jf)
    lines.forEachIndexed { i, l ->
        if (l.run == null) Note(listOfNotNull(l.title, l.sub).joinToString(": "))
        else PanelRow(l.title, value = l.sub?.substringBefore(" · "), focus = first.takeIf { i == 0 }) { l.run.invoke(); onDone() }
    }
    if (lines.any { it.run != null }) Note("Saved on this phone, so you can watch it without a connection.")
}

@Composable
private fun TimingPanel(c: PlayerController, first: FocusRequester) {
    val tv = LocalIsTv.current
    Column(Modifier.padding(horizontal = if (tv) 0.dp else 14.dp)) {
        Row(Modifier.height(if (tv) 46.dp else 52.dp).padding(horizontal = if (tv) 14.dp else 0.dp), verticalAlignment = Alignment.CenterVertically) {
            SlimText("Timing", if (tv) 17.sp else 16.sp, FontWeight.Medium, OnPicture, Modifier.weight(1f))
            // Tenths of a second; held down it goes on in tenths, then in whole seconds. It stops at 0 on the way.
            var stopped by remember { mutableStateOf(false) }
            HoldStepper(delayLabel(c.subtitleDelayMs), "Subtitle timing", if (tv) 54.dp else 52.dp, first = Modifier.focusRequester(first)) { dir, held ->
                if (held == 0) stopped = false
                if (!stopped) {
                    val from = c.subtitleDelayMs
                    val by = dir * if (held > 12) 1_000L else 100L
                    val to = from + by
                    if (held > 0 && from != 0L && (to == 0L || (from < 0) != (to < 0))) { c.nudgeSubtitleDelay(-from); stopped = true } else c.nudgeSubtitleDelay(by)
                }
            }
        }
        Prose("Later if the words come before the voices.", Modifier.padding(horizontal = if (tv) 14.dp else 0.dp).padding(top = 2.dp, bottom = if (tv) 8.dp else 10.dp), if (tv) 14.5.sp else 14.sp)
        if (!tv) SectionWord("Size", 0.dp)
        SegmentedSwitch(if (tv) SIZES.map { it.second } else listOf("S", "M", "L", "XL"), SIZES.indexOfFirst { it.first == c.subtitleScale }, { c.subtitleScale = SIZES[it].first }, Modifier.padding(horizontal = if (tv) 8.dp else 0.dp), fontSize = 16.sp, height = 38.dp)
        if (tv) Spacer(Modifier.height(8.dp)) else SectionWord("Style", 12.dp)
        SegmentedSwitch(SubStyle.entries.map { it.label }, SubStyle.entries.indexOf(c.subtitleStyle), { c.subtitleStyle = SubStyle.entries[it] }, Modifier.padding(horizontal = if (tv) 8.dp else 0.dp), fontSize = 15.sp, height = 38.dp)
        Spacer(Modifier.height(4.dp))
    }
}

/** Jellyfin's subtitle downloader (Open Subtitles or similar): searches as it opens, and goes back once one is in. */
@Composable
private fun OnlineSection(c: PlayerController, first: FocusRequester, onDone: () -> Unit) {
    val lang = c.subLanguage.name
    var fetching by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { if (c.online !is OnlineSubs.Results && c.online != OnlineSubs.Searching) c.searchOnline() }
    // The row the remote was on disappears as the search moves along, so focus follows it.
    LaunchedEffect(c.online) {
        if (c.online is OnlineSubs.Downloading) fetching = true
        else if (fetching && c.online == OnlineSubs.Idle) onDone()
        delay(30); runCatching { first.requestFocus() }
    }
    when (val o = c.online) {
        OnlineSubs.Idle, OnlineSubs.Searching -> Busy("Searching", Modifier.focusRequester(first))
        OnlineSubs.NoneFound, is OnlineSubs.Failed -> {
            Note(if (o is OnlineSubs.Failed) o.message else "No $lang subtitles found for this video.")
            PanelRow("Search again", icon = Glyph.Restart, focus = first) { c.searchOnline() }
        }
        is OnlineSubs.Downloading -> Busy("Downloading", Modifier.focusRequester(first))
        OnlineSubs.NoProvider -> Note(
            "Jellyfin has no subtitle downloader yet. An admin can add one in Dashboard > Plugins > Catalog " +
                "(Open Subtitles is the usual pick), then turn it on under the library's Subtitle downloads."
        )
        OnlineSubs.NotAllowed -> Note(
            "This Jellyfin user can't download subtitles. An admin can allow it in Dashboard > Users > " +
                "your user > Allow subtitle management."
        )
        is OnlineSubs.Results -> {
            val list = o.list.take(8)
            // What it is good for comes first; the file's own name only where that doesn't tell two apart.
            fun name(r: RemoteSubtitle) = when {
                r.forced -> "Foreign parts only"
                r.hashMatch -> "Matches the file"
                r.releaseMatch -> "Same release"
                r.hearingImpaired -> "For the hard of hearing"
                else -> r.name
            }
            val names = list.map(::name)
            list.forEachIndexed { i, r ->
                val twin = names.count { it == names[i] } > 1 && names[i] != r.name
                val detail = listOfNotNull(
                    "Hard of hearing".takeIf { r.hearingImpaired && names[i] != "For the hard of hearing" },
                    r.downloads?.takeIf { it > 0 }?.let { "%,d downloads".format(it) } ?: r.provider, r.name.takeIf { twin },
                ).joinToString(" · ")
                PanelRow(names[i], detail = detail, height = if (LocalIsTv.current) 53.dp else 56.dp, focus = first.takeIf { i == 0 }) { c.downloadOnline(r) }
            }
        }
    }
    // A downloaded file that turned out wrong (other cut, out of step) can be removed from the server.
    val file = c.playback?.subtitleStreams?.firstOrNull { it.index == c.subtitleIndex && it.isExternal }
    if (file != null && c.online !is OnlineSubs.Downloading) {
        var confirm by remember(file.index) { mutableStateOf(false) }
        PanelRow(if (confirm) "Press again to delete it" else "Delete this subtitle file") { if (confirm) c.deleteSubtitle(file.index) else confirm = true }
    }
}

@Composable
private fun TogetherPanel(c: PlayerController, first: FocusRequester) {
    val tv = LocalIsTv.current
    val sync = c.sync
    if (!sync.available) { Note(sync.unavailableReason ?: "Watch together isn't available."); return }
    if (c.casting) { Note("Stop casting to watch together."); return }
    if (sync.inGroup) {
        if (!tv) SlimText("You’re in ${sync.groupName ?: "a group"}", 17.sp, FontWeight.Medium, OnPicture, Modifier.padding(start = 14.dp, end = 14.dp, bottom = 6.dp), fit = true)
        sync.people.forEach { PanelRow(it, icon = Glyph.People, height = if (tv) 37.dp else 44.dp, onClick = null) }
        Note("Play, pause and seeking stay in step for everyone.")
        if (tv) PanelRow("Leave the group", icon = Glyph.LogOut, height = 46.dp, focus = first) { c.leaveGroup() }
        else Row(Modifier.padding(horizontal = 14.dp)) { SideButton("Leave the group", { c.leaveGroup() }, Modifier.fillMaxWidth(), icon = Glyph.LogOut, height = 50.dp) }
        return
    }
    val name = c.jellyfin?.config?.userName?.let { "$it’s group" } ?: "Watching ${c.title()}"
    Prose("Everyone sees the same moment. Play, pause and seeking stay in step.", Modifier.padding(start = 14.dp, end = 14.dp, bottom = if (tv) 8.dp else 12.dp), if (tv) 16.5.sp else 15.sp)
    if (tv) PanelRow("Start a group", icon = Glyph.People, height = 58.dp, focus = first) { c.createGroup(name) }
    else Row(Modifier.padding(horizontal = 14.dp)) { MainButton("Start a group", { c.createGroup(name) }, Modifier.fillMaxWidth(), icon = Glyph.People, height = 50.dp) }
    // Looks again by itself, so a group a friend starts just now shows up.
    val groups by produceState(emptyList<SyncGroup>()) { while (true) { value = runCatching { c.groups() }.getOrDefault(value); delay(5_000) } }
    if (groups.isEmpty()) return
    if (!tv) SectionWord("Open groups", 14.dp, 14.dp)
    groups.forEach { g ->
        val who = g.participants.joinToString(", ").ifBlank { null }
        if (tv) PanelRow("Join ${g.name}", detail = who, icon = Glyph.Play, height = 58.dp) { c.joinGroup(g) }
        else PanelRow(g.name, detail = who, height = 58.dp, onClick = null, trailing = { ActionButton("Join", onClick = { c.joinGroup(g) }) })
    }
}

/** What the phone can cast to: Chromecasts on the network. Scans only while a panel that needs it is open. */
@Composable
private fun rememberRoutes(): Triple<MediaRouter, List<MediaRouter.RouteInfo>, MediaRouter.RouteInfo?>? {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val router = remember { MediaRouter.getInstance(ctx) }
    val selector = remember { castContextOrNull(ctx)?.mergedSelector }
    var routes by remember { mutableStateOf(emptyList<MediaRouter.RouteInfo>()) }
    var selected by remember { mutableStateOf(router.selectedRoute) }
    var volume by remember { mutableIntStateOf(router.selectedRoute.volume) }
    DisposableEffect(selector) {
        if (selector == null) return@DisposableEffect onDispose { }
        fun refresh() {
            routes = router.routes.filter { !it.isDefault && it.isEnabled && it.matchesSelector(selector) }.sortedBy { it.name.toString() }
            selected = router.selectedRoute
            volume = router.selectedRoute.volume
        }
        val cb = object : MediaRouter.Callback() {
            override fun onRouteAdded(r: MediaRouter, route: MediaRouter.RouteInfo) = refresh()
            override fun onRouteRemoved(r: MediaRouter, route: MediaRouter.RouteInfo) = refresh()
            override fun onRouteChanged(r: MediaRouter, route: MediaRouter.RouteInfo) = refresh()
            override fun onRouteVolumeChanged(r: MediaRouter, route: MediaRouter.RouteInfo) = refresh()
            override fun onRouteSelected(r: MediaRouter, route: MediaRouter.RouteInfo, reason: Int) = refresh()
            override fun onRouteUnselected(r: MediaRouter, route: MediaRouter.RouteInfo, reason: Int) = refresh()
        }
        router.addCallback(selector, cb, MediaRouter.CALLBACK_FLAG_PERFORM_ACTIVE_SCAN or MediaRouter.CALLBACK_FLAG_REQUEST_DISCOVERY)
        refresh()
        onDispose { router.removeCallback(cb) }
    }
    if (selector == null) return null
    // Read here, so that a change of volume draws the panel again.
    volume
    return Triple(router, routes, selected.takeIf { !it.isDefault && it.matchesSelector(selector) })
}

@Composable
private fun CastPanel(first: FocusRequester, onDismiss: () -> Unit) {
    val (router, routes, active) = rememberRoutes() ?: return Note("Casting needs Google Play services on this device.")
    PanelRow("This phone", active == null, now = "On now", focus = first.takeIf { active == null }) {
        if (active != null) router.unselect(MediaRouter.UNSELECT_REASON_STOPPED)
        onDismiss()
    }
    routes.forEach { r ->
        val connecting = r.connectionState == MediaRouter.RouteInfo.CONNECTION_STATE_CONNECTING
        val on = r.id == active?.id
        PanelRow(r.name.toString(), on, now = if (connecting) "Connecting" else "On now", value = "Connecting".takeIf { connecting && !on }, focus = first.takeIf { on }) { if (!on) router.selectRoute(r); onDismiss() }
    }
    if (routes.isEmpty()) Busy("Looking for devices")
    Note("Chromecasts and Google TVs on the same Wi-Fi show up here.")
}

/** The volume of the TV the video plays on. */
@Composable
private fun VolumePanel(first: FocusRequester) {
    val active = rememberRoutes()?.third
    if (active == null || active.volumeHandling != MediaRouter.RouteInfo.PLAYBACK_VOLUME_VARIABLE || active.volumeMax <= 0) return Note("This device sets its own volume. Use its remote.")
    Row(Modifier.fillMaxWidth().height(60.dp), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
        HoldStepper("${active.volume * 100 / active.volumeMax}%", "TV volume", 64.dp, first = Modifier.focusRequester(first)) { dir, _ -> active.requestUpdateVolume(dir) }
    }
    Note(active.name.toString())
}

// ---- Building blocks ----

/**
 * One row of a panel: its name with a line under it, then a value, or "On now" and the tick of the current choice. On a phone
 * the current choice is white; on a TV white is where the remote is, so there it only has the tick.
 */
@Composable
private fun PanelRow(
    label: String, selected: Boolean = false, now: String = "", detail: String? = null, icon: ImageVector? = null,
    focus: FocusRequester? = null, value: String? = null, height: Dp = rowHeight(1), trailing: (@Composable () -> Unit)? = null, onClick: (() -> Unit)?,
) {
    val tv = LocalIsTv.current
    val shape = RoundedCornerShape(14.dp)
    val fill = playerAccent
    val white = selected && !tv
    val ink = if (white) onColorFor(fill) else OnPicture
    Row(
        Modifier.fillMaxWidth().heightIn(min = height)
            .then(if (focus != null && onClick != null) Modifier.focusRequester(focus) else Modifier)
            .then(
                if (onClick == null) Modifier else if (tv) Modifier.tvRowTap(14.dp, onClick = onClick)
                else Modifier.focusRing(shape).clip(shape).then(if (white) Modifier.background(fill) else Modifier).clickable(role = androidx.compose.ui.semantics.Role.Button, onClick = onClick)
            )
            .semantics { this.selected = selected }.padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(if (icon != null) 12.dp else 10.dp),
    ) {
        if (icon != null) Icon(icon, null, Modifier.size(20.dp), tint = ink)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            SlimText(label, if (tv) 17.5.sp else if (detail != null) 16.5.sp else 17.sp, FontWeight.Medium, ink, fit = true)
            if (!detail.isNullOrBlank()) SlimText(detail, if (tv) 14.5.sp else 14.sp, FontWeight.Normal, if (white) ink.copy(alpha = 0.72f) else SoftOnPicture)
        }
        if (value != null) SlimText(value, 14.5.sp, FontWeight.Medium, ink)
        trailing?.invoke()
        if (selected) {
            if (now.isNotEmpty()) SlimText(now, if (tv) 15.sp else 14.5.sp, FontWeight.Medium, ink)
            Icon(Glyph.Check, "Selected", Modifier.size(if (tv) 20.dp else 19.dp), tint = ink)
        }
    }
}

/** The word above a group of choices. */
@Composable
private fun SectionWord(text: String, top: Dp, side: Dp = 0.dp) =
    SlimText(text, 14.5.sp, FontWeight.Medium, SoftOnPicture, Modifier.padding(start = side, end = side, top = top, bottom = 6.dp))

@Composable
private fun Note(text: String) = Prose(text, Modifier.padding(horizontal = 14.dp, vertical = 10.dp), if (LocalIsTv.current) 15.5.sp else 14.5.sp)

@Composable
private fun Busy(text: String, modifier: Modifier = Modifier) {
    // Focusable so the remote has somewhere to sit while it waits.
    Row(
        modifier.focusable().fillMaxWidth().heightIn(min = 46.dp).padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        CircularProgressIndicator(Modifier.size(18.dp), color = playerAccent, strokeWidth = 2.dp)
        SlimText(text, 16.5.sp, FontWeight.Medium, SoftOnPicture)
    }
}

internal fun delayLabel(ms: Long): String = if (ms == 0L) "0.0 s" else "%+.1f s".format(ms / 1000.0).replace("-", "−")

/** Light fill while pressed (touch feedback), nothing on focus: [focusRing] shows focus. */
private object PressOnlyIndication : androidx.compose.foundation.IndicationNodeFactory {
    override fun create(interactionSource: androidx.compose.foundation.interaction.InteractionSource): androidx.compose.ui.node.DelegatableNode =
        Node(interactionSource)
    override fun equals(other: Any?) = other === this
    override fun hashCode() = 1

    private class Node(private val source: androidx.compose.foundation.interaction.InteractionSource) :
        Modifier.Node(), androidx.compose.ui.node.DrawModifierNode {
        private var pressed = 0
        override fun onAttach() {
            coroutineScope.launch {
                source.interactions.collect { i ->
                    when (i) {
                        is androidx.compose.foundation.interaction.PressInteraction.Press -> pressed++
                        is androidx.compose.foundation.interaction.PressInteraction.Release,
                        is androidx.compose.foundation.interaction.PressInteraction.Cancel -> pressed = maxOf(0, pressed - 1)
                    }
                    invalidateDraw()
                }
            }
        }
        override fun androidx.compose.ui.graphics.drawscope.ContentDrawScope.draw() {
            drawContent()
            if (pressed > 0) drawRect(Color.White.copy(alpha = 0.12f))
        }
    }
}
