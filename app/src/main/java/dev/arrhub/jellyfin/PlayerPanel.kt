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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CastConnected
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Speaker
import androidx.compose.material.icons.filled.Tv
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.GroupAdd
import androidx.compose.material.icons.filled.Search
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
import androidx.mediarouter.media.MediaRouter
import kotlinx.coroutines.launch
import androidx.compose.ui.node.invalidateDraw
import kotlinx.coroutines.delay

private val PanelBg = Color(0xF7131318)
private val Dim = Color.White.copy(alpha = 0.6f)
private val SIZES = listOf(0.75f to "Small", 1f to "Normal", 1.3f to "Large", 1.6f to "Huge")
private val SPEEDS = listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f)

/**
 * The player's menus (subtitles, audio, speed, watch together) as a slim panel on the right, so the
 * picture and the subtitles stay visible while you change them. Tap outside or press Back to close.
 * On a TV the remote stays inside the panel and focus starts on the current choice.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun PlayerPanel(c: PlayerController, menu: Menu, isTv: Boolean, onDismiss: () -> Unit) {
    val first = remember { FocusRequester() }
    Box(Modifier.fillMaxSize()) {
        // Scrim: tapping the picture closes the panel.
        Box(Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures { onDismiss() } })
        AnimatedVisibility(
            visibleState = remember { MutableTransitionState(false).apply { targetState = true } }, modifier = Modifier.align(Alignment.CenterEnd),
            enter = slideInHorizontally { it / 3 } + fadeIn(), exit = slideOutHorizontally { it / 3 } + fadeOut(),
        ) {
            Column(
                Modifier.fillMaxHeight().width(if (isTv) 420.dp else 340.dp)
                    .clip(RoundedCornerShape(topStart = 18.dp, bottomStart = 18.dp))
                    .background(PanelBg)
                    // Swallow taps on the panel's empty space so they don't reach the scrim or the player.
                    .pointerInput(Unit) { detectTapGestures { } }
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.End + WindowInsetsSides.Vertical))
                    .focusProperties { exit = { FocusRequester.Cancel } }
                    .focusGroup()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = if (isTv) 20.dp else 14.dp, vertical = if (isTv) 20.dp else 10.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
              // The panel's rows draw their own ring (focusRing): drop the app-wide TV indication here,
              // which would add a second, pill-shaped ring clipped by each row's corners.
              CompositionLocalProvider(androidx.compose.foundation.LocalIndication provides PressOnlyIndication) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(start = 6.dp, bottom = 4.dp)) {
                    Text(
                        when (menu) {
                            Menu.SUBTITLES -> "Subtitles"; Menu.AUDIO -> "Audio"; Menu.SPEED -> "Playback speed"
                            Menu.TOGETHER -> "Watch together"; Menu.CAST -> "Cast to"; Menu.NONE -> ""
                        },
                        color = Color.White, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f),
                    )
                    // Touch only: on a TV, Back closes the panel and a close button would just be one more stop.
                    if (!isTv) Box(
                        Modifier.size(36.dp).focusRing().clip(CircleShape).clickable(onClick = onDismiss),
                        contentAlignment = Alignment.Center,
                    ) { Icon(Icons.Filled.Close, "Close", Modifier.size(20.dp), tint = Dim) }
                }
                when (menu) {
                    Menu.SUBTITLES -> SubtitlesPanel(c, first)
                    Menu.AUDIO -> {
                        if (c.audioOptions.isEmpty()) Note("This video has one audio track.")
                        c.audioOptions.forEachIndexed { i, o ->
                            PanelRow(o.label, o.selected, focus = if (o.selected || (i == 0 && c.audioOptions.none { it.selected })) first else null) {
                                c.selectAudio(o); onDismiss()
                            }
                        }
                    }
                    Menu.SPEED -> {
                        Segmented(SPEEDS.take(4), { c.speed == it }, { speedLabel(it) }, { c.setSpeed(it) }, first.takeIf { SPEEDS.take(4).contains(c.speed) })
                        Spacer(Modifier.height(6.dp))
                        Segmented(SPEEDS.drop(4), { c.speed == it }, { speedLabel(it) }, { c.setSpeed(it) }, first.takeIf { SPEEDS.drop(4).contains(c.speed) })
                        if (c.sync.inGroup) Note("Speed is yours only; the group stays in sync on play, pause and seek.")
                    }
                    Menu.TOGETHER -> TogetherPanel(c, first)
                    Menu.CAST -> CastPanel(first, onDismiss)
                    Menu.NONE -> Unit
                }
              }
            }
        }
    }
    LaunchedEffect(menu) { delay(60); runCatching { first.requestFocus() } }
}

@Composable
private fun SubtitlesPanel(c: PlayerController, first: FocusRequester) {
    val streams = c.playback?.subtitleStreams.orEmpty()
    PanelRow("Off", c.subtitleIndex < 0, focus = if (c.subtitleIndex < 0) first else null) { c.selectSubtitle(-1) }
    streams.forEach { s ->
        val tags = listOfNotNull(
            "Forced".takeIf { s.isForced }, "SDH".takeIf { s.isHearingImpaired },
            s.codec?.uppercase()?.replace("SUBRIP", "SRT")?.replace("PGSSUB", "PGS")?.replace("DVD_SUBTITLE", "DVD")?.replace("HDMV_PGS_SUBTITLE", "PGS"),
            if (!s.isText) "Picture, needs converting" else if (s.isExternal) "External" else null,
        )
        val lang = SubtitleLanguages.nameOf(s.language)
        val label = when {
            lang == null -> s.name ?: s.title
            s.name != null && !s.name.equals(lang, true) && !(s.isForced && s.name.equals("Forced", true)) -> "$lang · ${s.name}"
            else -> lang
        }
        PanelRow(label, c.subtitleIndex == s.index, detail = tags.joinToString(" · "), focus = if (c.subtitleIndex == s.index) first else null) {
            c.selectSubtitle(s.index)
        }
    }
    if (streams.isEmpty()) Note("No subtitles in this video yet.")
    // A downloaded file that turned out wrong (other cut, out of sync) can be removed from the server.
    streams.firstOrNull { it.index == c.subtitleIndex && it.isExternal }?.let { cur ->
        var confirm by remember(cur.index) { mutableStateOf(false) }
        PanelRow(
            if (confirm) "Press again to delete it" else "Delete this subtitle file",
            false,
            detail = if (confirm) "Removes it from the server for every app" else "For a download that's out of sync",
            icon = Icons.Filled.DeleteOutline,
        ) { if (confirm) c.deleteSubtitle(cur.index) else confirm = true }
    }

    // Find online: Jellyfin's subtitle downloader (Open Subtitles plugin or similar).
    // A download plays offline with the subtitles saved beside it.
    if (!c.local) OnlineSection(c)

    // The TV draws cast subtitles itself, so delay, size and style only apply on this device.
    if (c.casting) { Spacer(Modifier.height(4.dp)); return }
    Header("Delay", action = if (c.subtitleDelayMs != 0L) "Reset" else null) { c.setSubtitleDelay(0) }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        SmallButton("−1 s") { c.nudgeSubtitleDelay(-1_000) }
        SmallButton("−0.1") { c.nudgeSubtitleDelay(-100) }
        Text(
            delayLabel(c.subtitleDelayMs), color = if (c.subtitleDelayMs == 0L) Dim else Color.White,
            style = MaterialTheme.typography.labelLarge, textAlign = TextAlign.Center, maxLines = 1, softWrap = false,
            modifier = Modifier.weight(1f),
        )
        SmallButton("+0.1") { c.nudgeSubtitleDelay(100) }
        SmallButton("+1 s") { c.nudgeSubtitleDelay(1_000) }
    }
    Header("Size")
    Segmented(SIZES.map { it.first }, { c.subtitleScale == it }, { v -> SIZES.first { it.first == v }.second }, { c.subtitleScale = it })
    Header("Style")
    Segmented(SubStyle.entries, { c.subtitleStyle == it }, { it.label }, { c.subtitleStyle = it })
    Spacer(Modifier.height(4.dp))
}

@Composable
private fun OnlineSection(c: PlayerController) {
    val lang = c.subLanguage.name
    // The row the remote was on disappears as the search moves along (Find -> Searching -> results),
    // so focus follows it instead of falling out of the panel.
    val here = remember { FocusRequester() }
    var asked by remember { mutableStateOf(false) }
    LaunchedEffect(c.online) { if (asked) { delay(30); runCatching { here.requestFocus() } } }
    when (val o = c.online) {
        OnlineSubs.Idle, OnlineSubs.NoneFound, is OnlineSubs.Failed -> {
            PanelRow("Find $lang subtitles online", false, icon = Icons.Filled.Search, focus = here) { asked = true; c.searchOnline() }
            when (o) {
                OnlineSubs.NoneFound -> Note("No $lang subtitles found for this video.")
                is OnlineSubs.Failed -> Note(o.message)
                else -> Unit
            }
        }
        OnlineSubs.Searching -> Busy("Searching for $lang subtitles…", Modifier.focusRequester(here))
        is OnlineSubs.Downloading -> Busy("Downloading…", Modifier.focusRequester(here))
        OnlineSubs.NoProvider -> Note(
            "Jellyfin has no subtitle downloader yet. An admin can add one in Dashboard > Plugins > Catalog " +
                "(Open Subtitles is the usual pick), then turn it on under the library's Subtitle downloads."
        )
        OnlineSubs.NotAllowed -> Note(
            "This Jellyfin user can't download subtitles. An admin can allow it in Dashboard > Users > " +
                "your user > Allow subtitle management."
        )
        is OnlineSubs.Results -> {
            Header("Online · $lang")
            o.list.take(8).forEachIndexed { i, r ->
                val detail = listOfNotNull(
                    // The match comes first so a long line never cuts it off.
                    "Matches the file".takeIf { r.hashMatch }, "Same release".takeIf { !r.hashMatch && r.releaseMatch }, "SDH".takeIf { r.hearingImpaired }, "Forced".takeIf { r.forced },
                    r.provider, r.format?.uppercase(), r.downloads?.takeIf { it > 0 }?.let { "${compact(it)} downloads" },
                ).joinToString(" · ")
                PanelRow(r.name, false, detail = detail, icon = Icons.Filled.CloudDownload, focus = if (i == 0) here else null) { asked = true; c.downloadOnline(r) }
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
        PanelRow("Leave group", false, focus = first) { c.leaveGroup() }
        return
    }
    PanelRow("Start a group", false, icon = Icons.Filled.GroupAdd, focus = first) { c.createGroup("Watching ${c.title()}") }
    Note("Uses Jellyfin SyncPlay, so friends can join from any Jellyfin app on the same server.")
    var refresh by remember { mutableIntStateOf(0) }
    val groups by produceState<List<SyncGroup>?>(null, refresh) { value = runCatching { c.groups() }.getOrDefault(emptyList()) }
    Header("Open groups", action = "Refresh") { refresh++ }
    when (val list = groups) {
        null -> Busy("Looking for groups…")
        else -> if (list.isEmpty()) Note("No groups right now.")
        else list.forEach { g ->
            PanelRow(g.name, false, detail = g.participants.joinToString(", ").ifBlank { null }) { c.joinGroup(g) }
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
        PanelRow(active.name.toString(), true, detail = if (connecting) "Connecting…" else "Casting now", icon = Icons.Filled.CastConnected) { }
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
        PanelRow("Stop casting", false, icon = Icons.Filled.Close, focus = first) {
            router.unselect(MediaRouter.UNSELECT_REASON_STOPPED); onDismiss()
        }
        return
    }
    if (routes.isEmpty()) {
        Busy("Looking for devices…", Modifier.focusRequester(first))
        Note("Chromecasts and Google TVs on the same Wi‑Fi show up here.")
    }
    routes.forEachIndexed { i, r ->
        val connecting = r.connectionState == MediaRouter.RouteInfo.CONNECTION_STATE_CONNECTING
        PanelRow(
            r.name.toString(), false,
            detail = if (connecting) "Connecting…" else r.description?.toString()?.takeIf { it.isNotBlank() },
            icon = if (r.deviceType == MediaRouter.RouteInfo.DEVICE_TYPE_SPEAKER) Icons.Filled.Speaker else Icons.Filled.Tv,
            focus = if (i == 0) first else null,
        ) { router.selectRoute(r); onDismiss() }
    }
}

// ---- Building blocks ----

/** One choice: a tick when selected, the label on one line, an optional detail line under it. */
@Composable
private fun PanelRow(
    label: String, selected: Boolean, detail: String? = null, icon: ImageVector? = null,
    focus: FocusRequester? = null, onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(10.dp)
    Row(
        Modifier.fillMaxWidth().heightIn(min = 42.dp)
            .then(if (focus != null) Modifier.focusRequester(focus) else Modifier)
            .focusRing(shape).clip(shape)
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(22.dp), contentAlignment = Alignment.Center) {
            when {
                selected -> Icon(Icons.Filled.Check, null, Modifier.size(20.dp), tint = playerAccent)
                icon != null -> Icon(icon, null, Modifier.size(18.dp), tint = Dim)
            }
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(
                label, color = Color.White, style = MaterialTheme.typography.bodyMedium,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            if (!detail.isNullOrBlank()) Text(detail, color = Dim, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** A row of equal-width choices; the current one is filled. */
@Composable
private fun <T> Segmented(
    options: List<T>, isSelected: (T) -> Boolean, label: (T) -> String, onPick: (T) -> Unit, focus: FocusRequester? = null,
) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        options.forEach { v ->
            val sel = isSelected(v)
            val shape = RoundedCornerShape(8.dp)
            Box(
                Modifier.weight(1f).height(36.dp)
                    .then(if (sel && focus != null) Modifier.focusRequester(focus) else Modifier)
                    .focusRing(shape).clip(shape)
                    .background(if (sel) playerAccent else Color.White.copy(alpha = 0.10f))
                    .clickable { onPick(v) },
                contentAlignment = Alignment.Center,
            ) {
                Text(label(v), color = if (sel) playerOnAccent else Color.White, style = MaterialTheme.typography.labelLarge, maxLines = 1, softWrap = false)
            }
        }
    }
}

@Composable
private fun SmallButton(label: String, width: Dp = 52.dp, onClick: () -> Unit) {
    val shape = RoundedCornerShape(8.dp)
    Box(
        Modifier.width(width).height(36.dp).focusRing(shape).clip(shape)
            .background(Color.White.copy(alpha = 0.10f)).clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { Text(label, color = Color.White, style = MaterialTheme.typography.labelLarge, maxLines = 1, softWrap = false) }
}

/** Section title, with an optional small action on the right (Reset, Refresh). */
@Composable
private fun Header(text: String, action: String? = null, onAction: () -> Unit = {}) {
    Row(Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 4.dp).heightIn(min = 28.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(text, color = Dim, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f).padding(start = 6.dp))
        if (action != null) {
            val shape = RoundedCornerShape(8.dp)
            Text(
                action, color = playerAccent, style = MaterialTheme.typography.labelLarge, maxLines = 1, softWrap = false,
                modifier = Modifier.focusRing(shape).clip(shape).clickable(onClick = onAction).padding(horizontal = 8.dp, vertical = 4.dp),
            )
        }
    }
}

@Composable
private fun Note(text: String) {
    Text(text, color = Dim, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp))
}

@Composable
private fun Busy(text: String, modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(10.dp)
    // Focusable so the remote has somewhere to sit while it waits.
    Row(modifier.focusRing(shape).focusable().fillMaxWidth().heightIn(min = 42.dp).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        CircularProgressIndicator(Modifier.size(18.dp), color = playerAccent, strokeWidth = 2.dp)
        Spacer(Modifier.width(14.dp))
        Text(text, color = Dim, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

private fun compact(n: Int): String = when {
    n >= 1_000_000 -> "%.1fM".format(n / 1_000_000.0)
    n >= 1_000 -> "%.0fk".format(n / 1_000.0)
    else -> n.toString()
}

internal fun delayLabel(ms: Long): String = if (ms == 0L) "No delay" else "%+.1f s".format(ms / 1000.0).replace("-", "−")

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
