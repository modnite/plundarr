package dev.arrhub.jellyfin

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.times
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import dev.arrhub.tv.LocalIsTv
import dev.arrhub.ui.Glyph
import dev.arrhub.ui.SlimText
import androidx.mediarouter.media.MediaRouter
import kotlinx.coroutines.launch
import androidx.compose.ui.node.invalidateDraw
import kotlinx.coroutines.delay

private val SIZES = listOf(0.75f to "Small", 1f to "Normal", 1.3f to "Large", 1.6f to "Huge")
internal val SPEEDS = listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f)

/** How wide the side panel is; the picture's subtitles and messages keep clear of it. */
internal fun panelWidth(isTv: Boolean): Dp = if (isTv) 330.dp else 340.dp

/** Sizes that differ between the sofa and the hand (the mockups' TV panel, and the phone's). */
private val rowHeight: Dp @Composable @ReadOnlyComposable get() = if (LocalIsTv.current) 45.dp else 46.dp
private val optionHeight: Dp @Composable @ReadOnlyComposable get() = if (LocalIsTv.current) 51.dp else 50.dp
private val rowText @Composable @ReadOnlyComposable get() = if (LocalIsTv.current) 14.25.sp else 15.sp
private val tagText @Composable @ReadOnlyComposable get() = if (LocalIsTv.current) 11.25.sp else 12.sp
private val glyphSize: Dp @Composable @ReadOnlyComposable get() = if (LocalIsTv.current) 18.dp else 20.dp

/**
 * The player's two panels, Audio & subtitles and Options, and the pages behind their rows (find subtitles
 * online, timing and look, download, watch together, cast), on the right of the picture. Tap outside or press
 * Back to close; a page behind a row goes back to its panel first. On a TV the remote stays inside the panel
 * and focus starts on the current choice.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun PlayerPanel(
    c: PlayerController, menu: Menu, isTv: Boolean, phone: PhoneExtras?, onPip: (() -> Unit)?, onMenu: (Menu) -> Unit,
) {
    val first = remember(menu) { FocusRequester() }
    val cs = MaterialTheme.colorScheme
    val dismiss = { onMenu(Menu.NONE) }
    var audio by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxSize()) {
        // Tapping the picture closes the panel. A TV dims it, except where the subtitles are what you are looking at.
        Box(
            Modifier.fillMaxSize().then(if (isTv && menu != Menu.TIMING) Modifier.background(Color.Black.copy(alpha = 0.55f)) else Modifier)
                .pointerInput(Unit) { detectTapGestures { dismiss() } },
        )
        AnimatedVisibility(
            visibleState = remember { MutableTransitionState(false).apply { targetState = true } }, modifier = Modifier.align(Alignment.CenterEnd),
            enter = slideInHorizontally { it / 3 } + fadeIn(), exit = slideOutHorizontally { it / 3 } + fadeOut(),
        ) {
            Column(
                Modifier.fillMaxHeight().width(panelWidth(isTv)).background(cs.background)
                    .drawBehind { drawRect(cs.outlineVariant, size = androidx.compose.ui.geometry.Size(1.dp.toPx(), size.height)) }
                    // Swallow taps on the panel's empty space so they don't reach the picture.
                    .pointerInput(Unit) { detectTapGestures { } }
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.End + WindowInsetsSides.Vertical))
                    .focusProperties { exit = { FocusRequester.Cancel } }
                    .focusGroup()
                    .padding(start = if (isTv) 18.dp else 20.dp, end = if (isTv) 18.dp else 20.dp, top = if (isTv) 30.dp else 12.dp),
            ) {
                // The panel's rows draw their own ring: drop the app-wide TV indication here, which would add a second one.
                CompositionLocalProvider(androidx.compose.foundation.LocalIndication provides PressOnlyIndication) {
                    if (menu == Menu.TRACKS) Tabs(listOf("Subtitles", "Audio"), if (audio) 1 else 0) { audio = it == 1 }
                    else PanelHead(menu.title(c), isTv, onBack = menu.parent?.let { p -> { onMenu(p) } }, onClose = dismiss)
                    val scroll = remember(menu, audio) { androidx.compose.foundation.ScrollState(0) }
                    Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(scroll).padding(bottom = 12.dp)) {
                        when (menu) {
                            Menu.TRACKS -> if (audio) AudioRows(c, first) else SubtitleRows(c, first, onMenu)
                            Menu.ONLINE -> OnlineSection(c, first) { onMenu(Menu.TRACKS) }
                            Menu.TIMING -> TimingPanel(c, first)
                            Menu.OPTIONS -> OptionRows(c, first, phone, onPip, onMenu)
                            Menu.DOWNLOAD -> DownloadPanel(c, first) { onMenu(Menu.OPTIONS) }
                            Menu.TOGETHER -> TogetherPanel(c, first)
                            Menu.CAST -> CastPanel(first, dismiss)
                            Menu.NONE -> Unit
                        }
                    }
                }
            }
        }
    }
    LaunchedEffect(menu) { delay(60); runCatching { first.requestFocus() } }
}

private fun Menu.title(c: PlayerController): String = when (this) {
    Menu.ONLINE -> "${c.subLanguage.name} subtitles online"
    Menu.TIMING -> "Timing and look"; Menu.OPTIONS -> "Options"; Menu.DOWNLOAD -> "Download"
    Menu.TOGETHER -> "Watch together"; Menu.CAST -> "Cast to"; Menu.TRACKS, Menu.NONE -> ""
}

/** The panel's title. Touch gets a back arrow (pages behind a row) and a close button; a remote has Back. */
@Composable
private fun PanelHead(title: String, isTv: Boolean, onBack: (() -> Unit)?, onClose: () -> Unit) {
    if (isTv) {
        Box(Modifier.height(33.dp).padding(start = 9.dp), contentAlignment = Alignment.CenterStart) { SlimText(title, 21.sp, FontWeight.Bold, MaterialTheme.colorScheme.onSurface) }
        Spacer(Modifier.height(6.dp))
        return
    }
    @Composable fun button(icon: ImageVector, label: String, size: Dp, m: Modifier, onClick: () -> Unit) = Box(
        m.size(44.dp).focusRing().clip(CircleShape).clickable(onClick = onClick), contentAlignment = Alignment.Center,
    ) { Icon(icon, label, Modifier.size(size), tint = MaterialTheme.colorScheme.onSurface) }
    Row(Modifier.fillMaxWidth().height(44.dp), verticalAlignment = Alignment.CenterVertically) {
        if (onBack != null) button(Glyph.Back, "Back", 22.dp, Modifier.offset(x = (-12).dp), onBack)
        SlimText(title, 18.sp, FontWeight.Bold, MaterialTheme.colorScheme.onSurface, Modifier.weight(1f).offset(x = if (onBack != null) (-12).dp else 0.dp))
        button(Glyph.Close, "Close", 20.dp, Modifier.offset(x = 12.dp), onClose)
    }
}

/** The Subtitles / Audio switch on top of the panel. */
@Composable
private fun Tabs(labels: List<String>, selected: Int, onSelect: (Int) -> Unit) {
    val tv = LocalIsTv.current
    Track(Modifier.padding(horizontal = if (tv) 9.dp else 0.dp).padding(bottom = if (tv) 7.5.dp else 0.dp)) {
        labels.forEachIndexed { i, l -> TrackButton(l, i == selected, if (tv) 39.dp else 36.dp, if (tv) 13.5.sp else 14.sp, null) { onSelect(i) } }
    }
}

@Composable
private fun Track(modifier: Modifier = Modifier, content: @Composable RowScope.() -> Unit) = Row(
    modifier.fillMaxWidth().clip(RoundedCornerShape(if (LocalIsTv.current) 10.5.dp else 14.dp)).background(MaterialTheme.colorScheme.surfaceContainer)
        .padding(if (LocalIsTv.current) 3.dp else 4.dp),
    content = content,
)

@Composable
private fun RowScope.TrackButton(label: String, on: Boolean, height: Dp, size: TextUnit, focus: FocusRequester?, onClick: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(if (LocalIsTv.current) 7.5.dp else 10.dp)
    Box(
        Modifier.weight(1f).height(height).then(if (focus != null) Modifier.focusRequester(focus) else Modifier)
            .panelRing(shape, onFill = on).clip(shape).background(if (on) cs.onSurface else Color.Transparent)
            .clickable(role = androidx.compose.ui.semantics.Role.Tab, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { SlimText(label, size, if (on) FontWeight.Bold else FontWeight.SemiBold, if (on) cs.background else cs.onSurfaceVariant) }
}

/** "SRT", "PGS": the format as people know it. */
private fun JfMediaStream.formatTag(): String? =
    codec?.uppercase()?.replace("SUBRIP", "SRT")?.replace("HDMV_PGS_SUBTITLE", "PGS")?.replace("PGSSUB", "PGS")?.replace("DVD_SUBTITLE", "DVD")

@Composable
private fun SubtitleRows(c: PlayerController, first: FocusRequester, onMenu: (Menu) -> Unit) {
    val streams = c.playback?.subtitleStreams.orEmpty()
    PanelRow("Off", c.subtitleIndex < 0, focus = if (c.subtitleIndex < 0) first else null) { c.selectSubtitle(-1) }
    streams.forEach { s ->
        val lang = SubtitleLanguages.nameOf(s.language)
        val own = s.name?.takeIf { n -> lang == null || !(n.equals(lang, true) || n.equals("SDH", true) || n.equals("Forced", true)) }
        val label = listOfNotNull(
            // "English SDH" already says English.
            if (lang != null && own?.startsWith(lang, true) == true) own
            else listOfNotNull(lang ?: own ?: s.title, own?.takeIf { lang != null }).joinToString(" · "),
            "SDH".takeIf { s.isHearingImpaired && own?.contains("SDH", true) != true }, "forced".takeIf { s.isForced && own?.contains("forced", true) != true },
        ).joinToString(" ")
        PanelRow(label, c.subtitleIndex == s.index, tag = s.formatTag(), focus = if (c.subtitleIndex == s.index) first else null) { c.selectSubtitle(s.index) }
    }
    // A downloaded file that turned out wrong (other cut, out of sync) can be removed from the server.
    val file = streams.firstOrNull { it.index == c.subtitleIndex && it.isExternal }
    val timing = !c.casting
    // A download plays offline with the subtitles saved beside it.
    if (!c.local) PanelRow("Find ${c.subLanguage.name} subtitles online", icon = Glyph.Globe, opens = true, divider = timing || file != null) { onMenu(Menu.ONLINE) }
    // The TV draws cast subtitles itself, so delay, size and style only apply on this device.
    if (timing) PanelRow("Timing and look", icon = Glyph.Settings, opens = true, divider = file != null) { onMenu(Menu.TIMING) }
    if (file != null) {
        var confirm by remember(file.index) { mutableStateOf(false) }
        PanelRow(if (confirm) "Press again to delete it" else "Delete this subtitle file", icon = Glyph.Trash, divider = false) {
            if (confirm) c.deleteSubtitle(file.index) else confirm = true
        }
    }
}

@Composable
private fun AudioRows(c: PlayerController, first: FocusRequester) {
    val options = c.audioOptions
    if (options.isEmpty()) Note("This video has one audio track.")
    options.forEachIndexed { i, o ->
        // Jellyfin names a track "English - DTS-HD MA - 5.1 - Default": the language leads, the format is the tag.
        val lang = SubtitleLanguages.nameOf(c.playback?.audioStreams?.firstOrNull { it.index == o.jfIndex }?.language)
        val parts = o.label.split(" - ").filter { it.isNotBlank() && !it.equals("Default", true) }
        val at = parts.indexOfFirst { it.equals(lang, true) }
        val label = if (at < 0) parts.firstOrNull() ?: o.label else listOfNotNull(parts[at], parts.take(at).joinToString(" ").ifBlank { null }).joinToString(" · ")
        val tag = parts.drop(maxOf(at, 0) + 1).joinToString(" ").ifBlank { null }
        PanelRow(label, o.selected, tag = tag, divider = i < options.lastIndex, focus = if (o.selected || (i == 0 && options.none { it.selected })) first else null) { c.selectAudio(o) }
    }
}

@Composable
private fun OptionRows(c: PlayerController, first: FocusRequester, phone: PhoneExtras?, onPip: (() -> Unit)?, onMenu: (Menu) -> Unit) {
    val rows = buildList<@Composable (Boolean) -> Unit> {
        add { d -> SpeedRow(c, first, d) }
        if (c.item?.isEpisode == true) add { d -> OptionSwitch("Auto skip", Glyph.SkipAhead, c.autoSkip, d) { c.toggleAutoSkip() } }
        if (phone != null) add { d -> OptionSwitch("Full brightness", Glyph.Sun, phone.fullBrightness, d) { phone.onToggleBrightness() } }
        // Save it to the phone while watching. Once it is there, playback carries on from the copy on the phone.
        if (phone != null && c.item != null && c.jellyfin != null && !c.casting) add { d ->
            val entry = rememberOfflineEntry(c.item!!.id)
            if (c.local) PanelRow("Download", icon = Glyph.Download, value = "Playing it now", height = optionHeight, divider = d) { c.toast = "Playing the copy saved on this phone" }
            else PanelRow("Download", icon = Glyph.Download, value = entry?.let(::downloadLabel), opens = true, height = optionHeight, divider = d) { onMenu(Menu.DOWNLOAD) }
        }
        if (onPip != null) add { d -> PanelRow("Picture in picture", icon = Glyph.Pip, height = optionHeight, divider = d) { onMenu(Menu.NONE); onPip() } }
        if (!c.local) add { d -> PanelRow("Watch together", icon = Glyph.People, value = "On".takeIf { c.sync.inGroup }, opens = true, height = optionHeight, divider = d) { onMenu(Menu.TOGETHER) } }
    }
    rows.forEachIndexed { i, row -> row(i < rows.lastIndex) }
    if (c.sync.inGroup) Note("Speed is yours only. The group stays in sync on play, pause and seek.")
}

/** Speed: minus and plus for a thumb; on a TV the row itself, with Left and Right. */
@Composable
private fun SpeedRow(c: PlayerController, first: FocusRequester, divider: Boolean) {
    val cs = MaterialTheme.colorScheme
    fun step(by: Int) {
        val at = SPEEDS.indices.minByOrNull { kotlin.math.abs(SPEEDS[it] - c.speed) } ?: 2
        c.setSpeed(SPEEDS[(at + by).coerceIn(0, SPEEDS.lastIndex)])
    }
    if (LocalIsTv.current) {
        PanelRow(
            "Speed", icon = Glyph.Speed, height = optionHeight, divider = divider, focus = first,
            modifier = Modifier.onPreviewKeyEvent { e ->
                val by = when (e.key) { Key.DirectionLeft -> -1; Key.DirectionRight -> 1; else -> return@onPreviewKeyEvent false }
                if (e.type == KeyEventType.KeyDown) step(by)
                true
            },
            trailing = {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                    Icon(Glyph.Back, null, Modifier.size(15.dp), tint = cs.onSurfaceVariant)
                    SlimText(speedLabel(c.speed), 14.25.sp, FontWeight.Bold, cs.onSurface)
                    Icon(Glyph.ChevronRight, null, Modifier.size(15.dp), tint = cs.onSurfaceVariant)
                }
            },
        ) { c.setSpeed(SPEEDS[(SPEEDS.indexOf(c.speed) + 1).mod(SPEEDS.size)]) }
        return
    }
    PanelRow(
        "Speed", icon = Glyph.Speed, height = optionHeight, divider = divider, onClick = null,
        trailing = {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                StepButton(Glyph.Minus, "Slower", Modifier.focusRequester(first)) { step(-1) }
                Box(Modifier.width(48.dp), contentAlignment = Alignment.Center) { SlimText(speedLabel(c.speed), 15.sp, FontWeight.Bold, cs.onSurface) }
                StepButton(Glyph.Plus, "Faster") { step(1) }
            }
        },
    )
}

@Composable
private fun StepButton(icon: ImageVector, label: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val shape = RoundedCornerShape(10.dp)
    Box(
        modifier.size(44.dp, 38.dp).focusRing(shape).clip(shape).background(MaterialTheme.colorScheme.surfaceContainer).clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { Icon(icon, label, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurface) }
}

@Composable
private fun OptionSwitch(label: String, icon: ImageVector, on: Boolean, divider: Boolean, onToggle: () -> Unit) =
    PanelRow(label, icon = icon, height = optionHeight, divider = divider, trailing = { dev.arrhub.ui.SwitchMark(on) }, onClick = onToggle)

/** The sizes to download, or Cancel / Remove once it is on the phone. */
@Composable
private fun DownloadPanel(c: PlayerController, first: FocusRequester, onDone: () -> Unit) {
    val jf = c.item; val client = c.jellyfin
    if (jf == null || client == null) return
    val lines = rememberDownloadLines(client, jf)
    lines.forEachIndexed { i, l ->
        if (l.run == null) Note(listOfNotNull(l.title, l.sub).joinToString(": "))
        else PanelRow(l.title, value = l.sub, divider = i < lines.lastIndex, height = optionHeight, focus = first.takeIf { i == 0 }) { l.run.invoke(); onDone() }
    }
}

@Composable
private fun TimingPanel(c: PlayerController, first: FocusRequester) {
    val cs = MaterialTheme.colorScheme
    val tv = LocalIsTv.current
    Column(Modifier.padding(horizontal = if (tv) 9.dp else 0.dp)) {
        Header("Delay", action = "Reset".takeIf { c.subtitleDelayMs != 0L }, tall = true) { c.setSubtitleDelay(0) }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            val m = Modifier.weight(1f)
            SmallButton("−1 s", m.focusRequester(first)) { c.nudgeSubtitleDelay(-1_000) }
            SmallButton("−0.1", m) { c.nudgeSubtitleDelay(-100) }
            Box(Modifier.weight(1.3f), contentAlignment = Alignment.Center) { SlimText(delayLabel(c.subtitleDelayMs), if (tv) 14.25.sp else 16.sp, FontWeight.Bold, cs.onSurface) }
            SmallButton("+0.1", m) { c.nudgeSubtitleDelay(100) }
            SmallButton("+1 s", m) { c.nudgeSubtitleDelay(1_000) }
        }
        Header("Size")
        Segmented(SIZES.map { it.first }, { c.subtitleScale == it }, { v -> SIZES.first { it.first == v }.second }, { c.subtitleScale = it })
        Header("Style")
        Segmented(SubStyle.entries, { c.subtitleStyle == it }, { it.label }, { c.subtitleStyle = it })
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
            PanelRow("Search again", icon = Glyph.Refresh, divider = false, focus = first) { c.searchOnline() }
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
        is OnlineSubs.Results -> o.list.take(8).let { list ->
            list.forEachIndexed { i, r ->
                val detail = listOfNotNull(
                    // The match comes first so a long line never cuts it off.
                    "Matches the file".takeIf { r.hashMatch }, "Same release".takeIf { !r.hashMatch && r.releaseMatch }, "SDH".takeIf { r.hearingImpaired }, "Forced".takeIf { r.forced },
                    r.provider, r.format?.uppercase(), r.downloads?.takeIf { it > 0 }?.let { "${compact(it)} downloads" },
                ).joinToString(" · ")
                PanelRow(r.name, detail = detail, divider = i < list.lastIndex, focus = first.takeIf { i == 0 }) { c.downloadOnline(r) }
            }
        }
    }
}

@Composable
private fun TogetherPanel(c: PlayerController, first: FocusRequester) {
    val sync = c.sync
    if (!sync.available) { Note(sync.unavailableReason ?: "Watch together isn't available."); return }
    if (c.casting) { Note("Stop casting to watch together."); return }
    if (sync.inGroup) {
        Note("You're in ${sync.groupName ?: "a group"}. Play, pause and seeking stay in sync for everyone.")
        if (sync.people.isNotEmpty()) Note("Watching: " + sync.people.joinToString(", "))
        PanelRow("Leave group", divider = false, focus = first) { c.leaveGroup() }
        return
    }
    PanelRow("Start a group", icon = Glyph.People, focus = first) { c.createGroup("Watching ${c.title()}") }
    Note("Uses Jellyfin SyncPlay, so friends can join from any Jellyfin app on the same server.")
    var refresh by remember { mutableIntStateOf(0) }
    val groups by produceState<List<SyncGroup>?>(null, refresh) { value = runCatching { c.groups() }.getOrDefault(emptyList()) }
    Header("Open groups", action = "Refresh") { refresh++ }
    when (val list = groups) {
        null -> Busy("Looking for groups")
        else -> if (list.isEmpty()) Note("No groups right now.")
        else list.forEach { g ->
            PanelRow(g.name, detail = g.participants.joinToString(", ").ifBlank { null }) { c.joinGroup(g) }
        }
    }
}

/**
 * Chromecast devices on the network, or the one in use with its volume and Stop. Replaces the stock
 * MediaRouter dialogs. Scans only while the panel is open.
 */
@Composable
private fun CastPanel(first: FocusRequester, onDismiss: () -> Unit) {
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
    if (selector == null) { Note("Casting needs Google Play services on this device."); return }
    val active = selected.takeIf { !it.isDefault && it.matchesSelector(selector) }
    if (active != null) {
        val connecting = active.connectionState == MediaRouter.RouteInfo.CONNECTION_STATE_CONNECTING
        PanelRow(active.name.toString(), true, detail = if (connecting) "Connecting" else "Casting now", icon = Glyph.Cast) { }
        if (active.volumeHandling == MediaRouter.RouteInfo.PLAYBACK_VOLUME_VARIABLE && active.volumeMax > 0) {
            Header("Volume")
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                SmallButton("−") { active.requestUpdateVolume(-1) }
                Text(
                    "${(volume * 100 / active.volumeMax.coerceAtLeast(1))} %", color = Color.White,
                    style = MaterialTheme.typography.labelLarge, textAlign = TextAlign.Center, maxLines = 1, softWrap = false,
                    modifier = Modifier.weight(1f),
                )
                SmallButton("+") { active.requestUpdateVolume(1) }
            }
            Spacer(Modifier.height(8.dp))
        }
        PanelRow("Stop casting", icon = Glyph.Stop, divider = false, focus = first) {
            router.unselect(MediaRouter.UNSELECT_REASON_STOPPED); onDismiss()
        }
        return
    }
    if (routes.isEmpty()) {
        Busy("Looking for devices", Modifier.focusRequester(first))
        Note("Chromecasts and Google TVs on the same Wi‑Fi show up here.")
    }
    routes.forEachIndexed { i, r ->
        val connecting = r.connectionState == MediaRouter.RouteInfo.CONNECTION_STATE_CONNECTING
        PanelRow(
            r.name.toString(), divider = i < routes.lastIndex,
            detail = if (connecting) "Connecting" else r.description?.toString()?.takeIf { it.isNotBlank() },
            icon = if (r.deviceType == MediaRouter.RouteInfo.DEVICE_TYPE_SPEAKER) Glyph.Volume else Glyph.Antenna,
            focus = if (i == 0) first else null,
        ) { router.selectRoute(r); onDismiss() }
    }
}

// ---- Building blocks ----

/**
 * One row: a grey glyph, the label with a small tag beside it (or a line under it), then a value, an arrow when it
 * opens a page, the tick of the current choice, or a control of its own. A hairline under it unless it is the last.
 */
@Composable
private fun PanelRow(
    label: String, selected: Boolean = false, detail: String? = null, icon: ImageVector? = null,
    focus: FocusRequester? = null, tag: String? = null, value: String? = null, opens: Boolean = false, divider: Boolean = true,
    height: Dp = rowHeight, modifier: Modifier = Modifier, trailing: (@Composable () -> Unit)? = null, onClick: (() -> Unit)?,
) {
    val cs = MaterialTheme.colorScheme
    val tv = LocalIsTv.current
    val shape = RoundedCornerShape(if (tv) 9.dp else 10.dp)
    Row(
        modifier.fillMaxWidth().heightIn(min = height)
            .drawBehind { if (divider) drawLine(cs.outlineVariant, androidx.compose.ui.geometry.Offset(0f, size.height), androidx.compose.ui.geometry.Offset(size.width, size.height), 1.dp.toPx()) }
            .then(if (focus != null && onClick != null) Modifier.focusRequester(focus) else Modifier)
            .then(if (onClick != null) Modifier.panelRing(shape).clip(shape).clickable(onClick = onClick) else Modifier)
            .padding(horizontal = if (tv) 9.dp else 0.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (icon != null) Icon(icon, null, Modifier.size(glyphSize), tint = cs.onSurfaceVariant)
        Column(Modifier.weight(1f).padding(vertical = if (detail.isNullOrBlank()) 0.dp else 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SlimText(label, rowText, FontWeight.SemiBold, cs.onSurface, Modifier.weight(1f, fill = false))
                if (tag != null) SlimText(tag, tagText, FontWeight.SemiBold, cs.onSurfaceVariant)
            }
            if (!detail.isNullOrBlank()) SlimText(detail, tagText, FontWeight.Medium, cs.onSurfaceVariant)
        }
        if (value != null) SlimText(value, tagText * 1.1f, FontWeight.Medium, cs.onSurfaceVariant)
        trailing?.invoke()
        if (selected) Icon(Glyph.Check, "Selected", Modifier.size(glyphSize), tint = playerAccent)
        if (opens) Icon(Glyph.ChevronRight, null, Modifier.size(if (tv) 15.dp else 16.dp), tint = cs.onSurfaceVariant)
    }
}

/** A row of equal-width choices on one soft track; the current one is filled. */
@Composable
private fun <T> Segmented(options: List<T>, isSelected: (T) -> Boolean, label: (T) -> String, onPick: (T) -> Unit) = Track {
    options.forEach { v -> TrackButton(label(v), isSelected(v), if (LocalIsTv.current) 33.dp else 36.dp, if (LocalIsTv.current) 12.sp else 13.sp, null) { onPick(v) } }
}

@Composable
private fun SmallButton(label: String, modifier: Modifier = Modifier.width(52.dp), onClick: () -> Unit) {
    val shape = RoundedCornerShape(10.dp)
    Box(
        modifier.height(if (LocalIsTv.current) 36.dp else 40.dp).panelRing(shape).clip(shape)
            .background(MaterialTheme.colorScheme.surfaceContainer).clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { SlimText(label, if (LocalIsTv.current) 12.sp else 13.sp, FontWeight.SemiBold, MaterialTheme.colorScheme.onSurface) }
}

/** Section title, with an optional small action on the right (Reset, Refresh). */
@Composable
private fun Header(text: String, action: String? = null, tall: Boolean = false, onAction: () -> Unit = {}) {
    val cs = MaterialTheme.colorScheme
    Row(
        (if (tall || action != null) Modifier.height(44.dp) else Modifier.padding(top = 18.dp, bottom = 10.dp)).fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SlimText(text, 14.sp, FontWeight.SemiBold, cs.onSurfaceVariant, Modifier.weight(1f))
        if (action != null) {
            val shape = RoundedCornerShape(10.dp)
            Box(
                Modifier.offset(x = 8.dp).height(36.dp).panelRing(shape).clip(shape).clickable(onClick = onAction).padding(horizontal = 8.dp),
                contentAlignment = Alignment.Center,
            ) { SlimText(action, 14.sp, FontWeight.SemiBold, playerAccent) }
        }
    }
}

@Composable
private fun Note(text: String) = SlimText(
    text, 13.sp, FontWeight.Medium, MaterialTheme.colorScheme.onSurfaceVariant,
    Modifier.padding(vertical = 10.dp).padding(horizontal = if (LocalIsTv.current) 9.dp else 0.dp), maxLines = 8,
)

@Composable
private fun Busy(text: String, modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(10.dp)
    // Focusable so the remote has somewhere to sit while it waits.
    Row(
        modifier.panelRing(shape).focusable().fillMaxWidth().heightIn(min = rowHeight).padding(horizontal = if (LocalIsTv.current) 9.dp else 0.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        CircularProgressIndicator(Modifier.size(18.dp), color = playerAccent, strokeWidth = 2.dp)
        SlimText(text, rowText, FontWeight.Medium, MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** The white ring on the row or button the remote is on, just inside its edge so the panel never clips it. */
@Composable
private fun Modifier.panelRing(shape: RoundedCornerShape, onFill: Boolean = false): Modifier {
    var focused by remember { mutableStateOf(false) }
    val accent = playerAccent
    return onFocusChanged { focused = it.isFocused }.drawWithContent {
        drawContent()
        if (focused) {
            val w = (if (shape.topStart.toPx(size, this) > 0f) 2.25.dp else 2.dp).toPx()
            val r = shape.topStart.toPx(size, this) - w / 2
            // On the filled half of a switch a white ring would vanish: the accent there.
            drawRoundRect(
                if (onFill) accent else Color.White, androidx.compose.ui.geometry.Offset(w / 2, w / 2),
                androidx.compose.ui.geometry.Size(size.width - w, size.height - w), androidx.compose.ui.geometry.CornerRadius(r),
                style = androidx.compose.ui.graphics.drawscope.Stroke(w),
            )
        }
    }
}

private fun compact(n: Int): String = when {
    n >= 1_000_000 -> "%.1fM".format(n / 1_000_000.0)
    n >= 1_000 -> "%.0fk".format(n / 1_000.0)
    else -> n.toString()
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
