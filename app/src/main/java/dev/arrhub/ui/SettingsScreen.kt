package dev.arrhub.ui

import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import dev.arrhub.api.facts
import dev.arrhub.tv.tvOwnRing
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import dev.arrhub.tv.tvPicture
import androidx.compose.material.icons.filled.Check
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Backup
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import dev.arrhub.ui.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.runtime.saveable.rememberSaveable
import dev.arrhub.auth.ArrService
import dev.arrhub.auth.CredentialStore
import dev.arrhub.auth.LogoutDialog
import dev.arrhub.auth.ServerConfig
import dev.arrhub.jellyfin.JellyfinConfig

/** The pages of Settings. Phones push them over the list; a TV shows them beside it. */
enum class SettingsPage { SERVERS, RADARR, SONARR, PROWLARR, PROWLARR_SERVER, JELLYFIN, PLAYBACK, NOTIFICATIONS, APPEARANCE, COPY, SAVE_BACKUP, UPDATES, ABOUT }

/** Settings on phones: the list with the theme and accent under it, and the pages it opens. */
@Composable
fun SettingsScreen(store: CredentialStore, configs: Map<ArrService, ServerConfig>, jellyfin: JellyfinConfig?, onBack: () -> Unit, onLoggedOut: () -> Unit, sample: dev.arrhub.api.MediaItem? = null) {
    var stack by rememberSaveable { mutableStateOf(listOf<SettingsPage>()) }
    val updates = dev.arrhub.update.rememberUpdates()
    val scroll = rememberScrollState()
    var confirmLogout by remember { mutableStateOf(false) }
    val open = { p: SettingsPage -> stack = stack + p }
    val back = { stack = stack.dropLast(1) }
    androidx.activity.compose.BackHandler(enabled = stack.isNotEmpty()) { back() }
    val signIn by PendingSettings.jellyfin.collectAsState()
    androidx.compose.runtime.LaunchedEffect(signIn) { if (signIn) { PendingSettings.jellyfin.value = false; stack = listOf(SettingsPage.SERVERS, SettingsPage.JELLYFIN) } }
    stack.lastOrNull()?.let { page ->
        androidx.compose.runtime.key(page) { SettingsPageView(page, store, jellyfin, updates, open, back) }
        return
    }
    val all by store.allConfigs.collectAsState(initial = configs)
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val look by ThemePrefs.appearance.collectAsState()
    val manage = rememberManageShown()
    var pickManage by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize()) {
        ScreenHeader("Settings", null)
        Column(
            Modifier.weight(1f).fillMaxWidth().readableWidth().verticalScroll(scroll)
                .padding(start = 20.dp, end = 20.dp, top = 14.dp, bottom = 16.dp + LocalNavSpace.current),
        ) {
            TextSizeCard(sample)
            androidx.compose.foundation.layout.Spacer(Modifier.height(12.dp))
            val signedOut = rememberSignedOut(jellyfin)
            @Composable fun row(title: String, glyph: androidx.compose.ui.graphics.vector.ImageVector, value: String?, page: SettingsPage) =
                SlimRow(title, { open(page) }, glyph = glyph, value = value, height = 44.dp, chevron = true)
            SlimRow(
                "Servers", { open(SettingsPage.SERVERS) }, glyph = Glyph.Servers, height = 44.dp, chevron = true,
                // A 401 never deletes the saved sign-in; it only shows here until the user signs in again.
                sub = if (signedOut) "Jellyfin signed you out" else null, subColor = MaterialTheme.colorScheme.error,
                value = if (signedOut) null else "${serverNames(all, jellyfin).size} connected",
            )
            row("Playback", Glyph.Play, dev.arrhub.jellyfin.playbackSummary(jellyfin), SettingsPage.PLAYBACK)
            row("Notifications", Glyph.Bell, notificationSummary(jellyfin?.isReady == true), SettingsPage.NOTIFICATIONS)
            row("Appearance", Glyph.Appearance, look.mode.label, SettingsPage.APPEARANCE)
            SlimRow("Manage buttons", { pickManage = true }, glyph = Glyph.Folder, value = if (manage) "Shown" else "Hidden", height = 44.dp, chevron = true)
            row("Copy and back up", Glyph.Devices, null, SettingsPage.COPY)
            row("Updates", Glyph.Update, updates.short, SettingsPage.UPDATES)
            row("About", Glyph.Info, null, SettingsPage.ABOUT)
            SlimRow("Log out", { confirmLogout = true }, glyph = Glyph.LogOut, height = 44.dp)
        }
    }
    if (pickManage) PickSheet(
        "Manage buttons", listOf("Shown", "Hidden"), if (manage) 0 else 1, { pickManage = false },
        note = "Upgrade, Files, Remove and the others under Manage on a movie's or show's page. Hide them where people only watch.",
    ) { ManageButtons.set(ctx, it == 0) }
    if (confirmLogout) LogoutDialog(store = store, onDismiss = { confirmLogout = false }, onLoggedOut = { confirmLogout = false; onLoggedOut() })
}

/** The text size, shown on a picture from the library, with a title in it to see what changes. */
@Composable
private fun TextSizeCard(sample: dev.arrhub.api.MediaItem?) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val now = remember { TextSize.load(ctx) }
    val art = remember(sample) { sample?.facts()?.fanartUrl }
    val shape = RoundedCornerShape(20.dp)
    val dark = art != null || MaterialTheme.colorScheme.background.luminance() < 0.5f
    val ink = if (dark) Color.White else MaterialTheme.colorScheme.onSurface
    Box(Modifier.fillMaxWidth().clip(shape).background(MaterialTheme.colorScheme.surfaceContainer)) {
        if (art != null) {
            coil3.compose.AsyncImage(art, null, Modifier.matchParentSize(), contentScale = androidx.compose.ui.layout.ContentScale.Crop)
            Box(Modifier.matchParentSize().background(androidx.compose.ui.graphics.Brush.verticalGradient(0f to Color(0x55000000), 0.4f to Color(0x22000000), 1f to Color(0x99000000))))
        }
        Column(Modifier.padding(10.dp)) {
            SlimText("Text size", 16.sp, androidx.compose.ui.text.font.FontWeight.Medium, ink, Modifier.padding(start = 6.dp, top = 6.dp))
            SlimText(sample?.title ?: "Plundarr", 26.sp, androidx.compose.ui.text.font.FontWeight.Normal, ink, Modifier.padding(start = 6.dp, end = 6.dp, top = 11.dp, bottom = 20.dp), fit = true)
            androidx.compose.foundation.layout.Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(17.dp)).background(if (dark) Color(0x8C3A3A3C) else MaterialTheme.colorScheme.surfaceContainerHigh).padding(5.dp),
            ) {
                TextSize.entries.forEachIndexed { i, t ->
                    val on = t == now
                    Box(
                        Modifier.weight(if (i == 2) 1.15f else 1f).height(52.dp).clip(RoundedCornerShape(13.dp)).background(if (on) LocalAccent.current else Color.Transparent)
                            .clickable(role = androidx.compose.ui.semantics.Role.Tab) { if (!on) ctx.activity()?.let { TextSize.set(it, t) } }.semantics { selected = on },
                        contentAlignment = Alignment.Center,
                    ) {
                        ButtonLabel(
                            t.label, Modifier.padding(horizontal = 4.dp), color = if (on) onColorFor(LocalAccent.current) else ink,
                            style = MaterialTheme.typography.labelLarge.copy(fontSize = listOf(15.sp, 16.5.sp, 17.5.sp)[i], fontWeight = if (on) androidx.compose.ui.text.font.FontWeight.SemiBold else androidx.compose.ui.text.font.FontWeight.Medium),
                        )
                    }
                }
            }
        }
    }
}

private tailrec fun android.content.Context.activity(): android.app.Activity? = when (this) {
    is android.app.Activity -> this
    is android.content.ContextWrapper -> baseContext.activity()
    else -> null
}

/** One page of Settings. [back] is null for a page beside the TV's list, which needs no title or arrow. */
@Composable
fun SettingsPageView(
    page: SettingsPage, store: CredentialStore, jellyfin: JellyfinConfig?, updates: dev.arrhub.update.Updates,
    open: (SettingsPage) -> Unit, back: (() -> Unit)?, sample: dev.arrhub.api.MediaItem? = null,
) {
    val leave = back ?: {}
    when (page) {
        SettingsPage.SERVERS -> ServersPage(store, jellyfin, open, back)
        SettingsPage.RADARR -> dev.arrhub.auth.ServerPage(store, ArrService.RADARR, onDone = leave, onBack = leave)
        SettingsPage.SONARR -> dev.arrhub.auth.ServerPage(store, ArrService.SONARR, onDone = leave, onBack = leave)
        SettingsPage.PROWLARR_SERVER -> {
            val known by store.prowlarr.collectAsState(initial = null)
            dev.arrhub.auth.ServerPage(store, ArrService.PROWLARR, onDone = leave, onBack = leave, back = if (known == null) "Servers" else "Indexers")
        }
        SettingsPage.PROWLARR -> {
            val prowlarr by store.prowlarr.collectAsState(initial = null)
            prowlarr?.let { ProwlarrScreen(it, onBack = leave, onServer = { open(SettingsPage.PROWLARR_SERVER) }) }
        }
        SettingsPage.JELLYFIN -> dev.arrhub.jellyfin.JellyfinSetupScreen(
            dev.arrhub.AppGraph.jellyfinStore, onDone = leave, onBack = leave, onPlayback = { open(SettingsPage.PLAYBACK) },
        )
        SettingsPage.PLAYBACK -> dev.arrhub.jellyfin.PlaybackPage(jellyfin, back, onSignIn = { open(SettingsPage.JELLYFIN) })
        SettingsPage.NOTIFICATIONS -> NotificationSettingsScreen(jellyfinReady = jellyfin?.isReady == true, onBack = back)
        SettingsPage.APPEARANCE -> SettingsFrame("Appearance", back) {
            if (dev.arrhub.tv.LocalIsTv.current) TvAppearance(sample) else AppearancePage()
        }
        SettingsPage.COPY -> dev.arrhub.auth.CopyBackupPage(store, back, onServers = { open(SettingsPage.SERVERS) }, onSaveBackup = { open(SettingsPage.SAVE_BACKUP) })
        SettingsPage.SAVE_BACKUP -> dev.arrhub.auth.BackupScreen(store, onBack = leave)
        SettingsPage.UPDATES -> dev.arrhub.update.UpdatesPage(updates, back)
        SettingsPage.ABOUT -> SettingsFrame("About", back) { AboutText() }
    }
}

/**
 * A settings page: Back, the title, then the scrolling body and [foot]'s buttons, which stay at the bottom. On a TV it is
 * the page beside the list, without a title; a page opened from that one ([onBack]) is a panel over it.
 */
@Composable
fun SettingsFrame(
    title: String, onBack: (() -> Unit)?, actions: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit = {}, sub: String? = null, backTo: String = "Settings",
    foot: (@Composable () -> Unit)? = null, content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit,
) {
    if (onBack != null) SlimPage(
        title, onBack, backTo, sub.takeIf { !dev.arrhub.tv.LocalIsTv.current }, foot = foot, content = content,
        action = { androidx.compose.foundation.layout.Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically, content = actions) },
    ) else TvMargin { Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
        content()
        if (foot != null) androidx.compose.foundation.layout.Row(Modifier.padding(start = 14.dp, top = 18.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) { foot() }
    } }
}

/** TV: what the remote moves to never stops right at the edge of the screen. */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
internal fun TvMargin(content: @Composable () -> Unit) {
    val edge = with(androidx.compose.ui.platform.LocalDensity.current) { 32.dp.toPx() }
    val spec = remember(edge) {
        object : androidx.compose.foundation.gestures.BringIntoViewSpec {
            override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float = when {
                size + edge * 2 > containerSize -> if (offset < 0) offset else (offset + size - containerSize).coerceAtLeast(0f)
                offset < edge -> offset - edge
                offset + size > containerSize - edge -> offset + size - containerSize + edge
                else -> 0f
            }
        }
    }
    androidx.compose.runtime.CompositionLocalProvider(androidx.compose.foundation.gestures.LocalBringIntoViewSpec provides spec, content = content)
}

/** The servers that are set up, in the order the Servers page lists them. */
fun serverNames(all: Map<ArrService, ServerConfig>, jellyfin: JellyfinConfig?): List<String> =
    listOfNotNull("Radarr".takeIf { ArrService.RADARR in all }, "Sonarr".takeIf { ArrService.SONARR in all }, "Jellyfin".takeIf { jellyfin?.isReady == true }, "Prowlarr".takeIf { ArrService.PROWLARR in all })

@Composable
internal fun rememberSignedOut(jellyfin: JellyfinConfig?): Boolean {
    val rejected by dev.arrhub.jellyfin.JellyfinAuthState.rejectedToken.collectAsState()
    return dev.arrhub.jellyfin.JellyfinAuthState.needsSignIn(jellyfin, rejected)
}

/** Settings > Servers: one row for each, with how it is doing. */
@Composable
private fun ServersPage(store: CredentialStore, jellyfin: JellyfinConfig?, open: (SettingsPage) -> Unit, back: (() -> Unit)?) {
    val all by store.allConfigs.collectAsState(initial = emptyMap())
    val red = MaterialTheme.colorScheme.error
    var round by remember { mutableStateOf(0) }
    var copying by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    val phone = !dev.arrhub.tv.LocalIsTv.current
    val foot: @Composable () -> Unit = {
        SideButton("Test all", { round++ }, if (phone) Modifier else Modifier.width(150.dp), icon = Glyph.Restart)
        SideButton(if (phone) "Copy from a device" else "Copy from my phone", { copying = true }, if (phone) Modifier else Modifier.width(230.dp), icon = Glyph.Devices)
    }
    SettingsFrame("Servers", back, foot = foot) {
        @Composable fun line(title: String, glyph: androidx.compose.ui.graphics.vector.ImageVector, sub: String, bad: Boolean, page: SettingsPage) = SlimRow(
            title, { open(page) }, glyph = glyph, chevron = true, height = if (phone) 76.dp else 72.dp, size = 19.sp, subSize = 15.5.sp, sub = sub, subColor = if (bad) red else Color.Unspecified,
        )
        @Composable fun library(service: ArrService, page: SettingsPage, glyph: androidx.compose.ui.graphics.vector.ImageVector) {
            val config = all[service]
            // null while it is being asked.
            val ok by androidx.compose.runtime.produceState<Boolean?>(null, config, round) { value = null; value = config?.let { dev.arrhub.auth.ArrStatusClient().check(it).isSuccess } }
            line(service.label(), glyph, service.displayName + " · " + when { config == null -> "Not set up"; ok == null -> "Checking…"; ok == true -> "Connected"; else -> "Can't reach it" }, config != null && ok == false, page)
        }
        library(ArrService.RADARR, SettingsPage.RADARR, Glyph.Film)
        library(ArrService.SONARR, SettingsPage.SONARR, Glyph.Tv)
        val signedOut = rememberSignedOut(jellyfin)
        val watching by androidx.compose.runtime.produceState<Boolean?>(null, jellyfin, round) {
            value = null
            value = jellyfin?.takeIf { it.isReady }?.let { runCatching { dev.arrhub.jellyfin.JellyfinClient.checkToken(it) }.isSuccess }
        }
        line(
            "Watching", Glyph.Play,
            "Jellyfin · " + when {
                jellyfin == null -> "Not set up"
                !jellyfin.isReady -> "Sign in to turn it on"
                signedOut -> "Signed out"
                watching == false -> "Can't reach it"
                else -> jellyfin.userName?.let { "Signed in as $it" } ?: "Signed in"
            },
            signedOut || jellyfin?.isReady == true && watching == false, SettingsPage.JELLYFIN,
        )
        val prowlarr = all[ArrService.PROWLARR]
        val (words, failing) = if (prowlarr == null) "Optional" to false else prowlarrSummary(prowlarr, round)
        line("Indexers", Glyph.Servers, "Prowlarr · $words", failing, if (prowlarr == null) SettingsPage.PROWLARR_SERVER else SettingsPage.PROWLARR)
        message?.let { Prose(it, Modifier.padding(top = 10.dp), 15.sp) }
    }
    if (copying) dev.arrhub.auth.CopyHere(store, { copying = false }) { message = it }
}

/** Glyph colours for the Jellyfin and Prowlarr rows, darker on the light theme so they keep contrast. */
internal object SettingsGlyph {
    @Composable fun light() = MaterialTheme.colorScheme.background.luminance() > 0.5f
    @Composable fun jellyfin() = if (light()) Color(0xFF8A3DB0) else Color(0xFFC08BE6)
    @Composable fun prowlarr() = if (light()) Color(0xFFC2521A) else Color(0xFFFF8A4C)
}

/** "14 indexers" or "1 is failing" (and whether that is bad news). */
@Composable
private fun prowlarrSummary(config: ServerConfig, round: Int): Pair<String, Boolean> {
    val text by androidx.compose.runtime.produceState("Checking…" to false, config, round) {
        value = runCatching {
            val list = dev.arrhub.api.ProwlarrClient(config).indexers()
            val failing = list.count { it.disabledTill != null }
            if (failing > 0) "$failing ${if (failing == 1) "is" else "are"} failing" to true else "${list.size} indexer${if (list.size == 1) "" else "s"}" to false
        }.getOrDefault("Can't reach it" to true)
    }
    return text
}

/** Settings > Appearance on a phone: the theme, the accent colours with their names, and how the library is laid out. */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun AppearancePage() {
    val a by ThemePrefs.appearance.collectAsState()
    val cs = MaterialTheme.colorScheme
    val prefs = rememberLibraryLayoutPrefs()
    var layout by remember { mutableStateOf(prefs.load()) }
    var picking by remember { mutableStateOf(false) }
    val modes = listOf(ThemeMode.SYSTEM, ThemeMode.AMOLED, ThemeMode.DARK, ThemeMode.LIGHT)
    SlimHeading("Theme", top = 0.dp)
    SegmentedSwitch(modes.map { it.label }, modes.indexOf(a.mode), { ThemePrefs.set(a.copy(mode = modes[it])) }, fontSize = 15.5.sp)
    SlimHeading("Accent colour", bottom = 12.dp)
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val wall = remember(ctx) { if (android.os.Build.VERSION.SDK_INT >= 31) androidx.compose.material3.dynamicDarkColorScheme(ctx).primary else null }
    val accents = Accent.entries.filter { it != Accent.DYNAMIC || wall != null }
    accents.chunked(5).forEachIndexed { line, five ->
        androidx.compose.foundation.layout.Row(Modifier.fillMaxWidth().padding(top = if (line > 0) 12.dp else 0.dp)) {
            five.forEach { ac ->
                val on = a.accent == ac
                val fill = when (ac) { Accent.DYNAMIC -> wall!!; Accent.CUSTOM -> customAccent(a.customHue, a.customShade); else -> ac.seed }
                Column(
                    Modifier.weight(1f).softTap(Modifier.clickable { if (ac == Accent.CUSTOM) picking = true else ThemePrefs.set(a.copy(accent = ac)) }).semantics(mergeDescendants = true) { selected = on },
                    horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Box(Modifier.size(44.dp).background(fill, CircleShape), contentAlignment = Alignment.Center) { if (on) Icon(Glyph.Check, null, Modifier.size(22.dp), tint = onColorFor(fill)) }
                    SlimText(
                        ac.label, if (ac.ordinal > 7) 12.5.sp else 13.5.sp, if (on) androidx.compose.ui.text.font.FontWeight.SemiBold else androidx.compose.ui.text.font.FontWeight.Normal,
                        if (on) cs.onSurface else cs.onSurfaceVariant, fit = true,
                    )
                }
            }
            repeat(5 - five.size) { androidx.compose.foundation.layout.Spacer(Modifier.weight(1f)) }
        }
    }
    SlimHeading("Library")
    fun keep(l: LibraryLayout) { layout = l; prefs.save(l) }
    SegmentedSwitch(listOf("Posters", "List"), if (layout.view == LibraryView.GRID) 0 else 1, { i -> (if (i == 0) LibraryView.GRID else LibraryView.LIST).let { keep(LibraryLayout(it, prefs.sizeFor(it))) } })
    androidx.compose.foundation.layout.Spacer(Modifier.height(8.dp))
    SegmentedSwitch(listOf("Small", "Medium", "Large"), layout.size.ordinal, { keep(layout.copy(size = ItemSize.entries[it])) })
    if (picking) YourChoiceSheet(a, onDismiss = { picking = false })
}

/** Settings > Appearance on a TV: the text size on a picture from the library, the Manage buttons, theme, accent and posters. */
@Composable
private fun TvAppearance(sample: dev.arrhub.api.MediaItem?) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val cs = MaterialTheme.colorScheme
    val a by ThemePrefs.appearance.collectAsState()
    val manage = rememberManageShown()
    val prefs = rememberLibraryLayoutPrefs()
    var layout by remember { mutableStateOf(prefs.load()) }
    var picking by remember { mutableStateOf(false) }
    val medium = androidx.compose.ui.text.font.FontWeight.Medium
    val now = remember { TextSize.load(ctx) }
    val art = remember(sample) { sample?.facts()?.fanartUrl }
    Column(Modifier.padding(start = 14.dp, top = 6.dp)) {
        Box(Modifier.fillMaxWidth().height(300.dp).clip(RoundedCornerShape(20.dp)).background(cs.surfaceContainer)) {
            if (art != null) {
                coil3.compose.AsyncImage(art, null, Modifier.matchParentSize(), contentScale = androidx.compose.ui.layout.ContentScale.Crop)
                Box(Modifier.matchParentSize().background(androidx.compose.ui.graphics.Brush.verticalGradient(0f to Color(0x33000000), 0.4f to Color.Transparent, 1f to Color(0x99000000))))
            }
            val ink = if (art != null) Color.White else cs.onSurface
            SlimText("Text size", 18.sp, medium, ink, Modifier.padding(start = 22.dp, top = 20.dp))
            Column(Modifier.align(Alignment.BottomStart).padding(horizontal = 14.dp, vertical = 14.dp)) {
                SlimText(sample?.title ?: "Plundarr", 32.sp, androidx.compose.ui.text.font.FontWeight.Normal, ink, Modifier.padding(start = 8.dp, end = 8.dp, bottom = 22.dp), fit = true)
                androidx.compose.foundation.layout.Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(19.dp)).background(if (art != null) Color(0x8C3A3A3C) else cs.surfaceContainerHigh).padding(6.dp)) {
                    TextSize.entries.forEachIndexed { i, t ->
                        val on = t == now
                        var focused by remember { mutableStateOf(false) }
                        androidx.compose.foundation.layout.Row(
                            Modifier.weight(1f).height(58.dp).semantics { selected = on }.then(if (on) Modifier.background(ink.copy(alpha = 0.18f), RoundedCornerShape(14.dp)) else Modifier)
                                .onFocusChanged { focused = it.isFocused }
                                .tvRowTap { if (!on) ctx.activity()?.let { PendingSettings.page = SettingsPage.APPEARANCE; PendingSettings.open.value = true; TextSize.set(it, t) } },
                            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally), verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (on) Icon(Glyph.Check, null, Modifier.size(17.dp), tint = ink)
                            dev.arrhub.tv.ui.SteadyLabel(t.label, listOf(17.sp, 20.sp, 23.sp)[i], on || focused, ink)
                        }
                    }
                }
            }
        }
        androidx.compose.foundation.layout.Row(
            Modifier.padding(top = 18.dp).fillMaxWidth().heightIn(min = 76.dp).glass(RoundedCornerShape(20.dp)).tvRowTap(20.dp) { ManageButtons.set(ctx, !manage) }.padding(horizontal = 20.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                SlimText("Manage buttons", 18.sp, medium, fit = true)
                SlimText("Turn off to leave only the watching buttons", 15.sp, androidx.compose.ui.text.font.FontWeight.Normal, cs.subText, fit = true)
            }
            SlimText(if (manage) "Shown" else "Hidden", 16.5.sp, medium)
        }
    }
    val modes = listOf(ThemeMode.SYSTEM, ThemeMode.AMOLED, ThemeMode.DARK, ThemeMode.LIGHT)
    SlimHeading("Theme", top = 26.dp, bottom = 8.dp)
    SegmentedSwitch(modes.map { it.label }, modes.indexOf(a.mode), { ThemePrefs.set(a.copy(mode = modes[it])) })
    SlimHeading("Accent colour", top = 20.dp, bottom = 6.dp)
    androidx.compose.foundation.layout.Row(Modifier.fillMaxWidth()) {
        Accent.entries.filter { it != Accent.DYNAMIC }.forEach { ac ->
            val on = a.accent == ac
            val fill = if (ac == Accent.CUSTOM) customAccent(a.customHue, a.customShade) else ac.seed
            Column(
                Modifier.weight(1f).tvRowTap { if (ac == Accent.CUSTOM) picking = true else ThemePrefs.set(a.copy(accent = ac)) }.semantics(mergeDescendants = true) { selected = on }.padding(vertical = 6.dp),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(7.dp),
            ) {
                // White on the white of the remote still needs an edge to be seen.
                Box(Modifier.size(44.dp).tvPicture(22.dp).background(fill, CircleShape), contentAlignment = Alignment.Center) { if (on) Icon(Glyph.Check, null, Modifier.size(22.dp), tint = onColorFor(fill)) }
                SlimText(ac.label, 14.sp, if (on) androidx.compose.ui.text.font.FontWeight.SemiBold else androidx.compose.ui.text.font.FontWeight.Normal, if (on) cs.onSurface else cs.onSurfaceVariant, fit = true)
            }
        }
    }
    SlimHeading("Posters", top = 16.dp, bottom = 8.dp)
    SegmentedSwitch(listOf("Small", "Medium", "Large"), layout.size.ordinal, { layout = layout.copy(size = ItemSize.entries[it]); prefs.save(layout) })
    AboutText(Modifier.padding(top = 18.dp))
    if (picking) YourChoiceSheet(a, onDismiss = { picking = false })
}

/**
 * "Your choice": a sheet with a hue bar and a shade bar (pale .. full .. deep) and a live preview. The colour
 * is applied on "Use this colour", so dragging doesn't redraw the whole app. On Android 12+ phones a switch
 * swaps the bars for the wallpaper's colour (what the old rainbow swatch did on its own).
 */
@Composable
private fun YourChoiceSheet(a: Appearance, onDismiss: () -> Unit) {
    val tv = dev.arrhub.tv.LocalIsTv.current
    val canWallpaper = !tv && android.os.Build.VERSION.SDK_INT >= 31
    var hue by remember { mutableStateOf(a.customHue) }
    var shade by remember { mutableStateOf(a.customShade) }
    var wallpaper by remember { mutableStateOf(canWallpaper && a.accent == Accent.DYNAMIC) }
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val wallColour = remember(ctx) {
        if (android.os.Build.VERSION.SDK_INT >= 31) androidx.compose.material3.dynamicDarkColorScheme(ctx).primary else Accent.GOLD.seed
    }
    val picked = if (wallpaper) wallColour else customAccent(hue, shade)
    val use = {
        ThemePrefs.set(a.copy(accent = if (wallpaper) Accent.DYNAMIC else Accent.CUSTOM, customHue = hue, customShade = shade))
    }
    AppSheet(
        onDismiss, "Your own colour",
        foot = { sheet ->
            MainButton("Use it", { sheet.close(use) }, icon = Glyph.Check)
            SideButton("Cancel", { sheet.close {} })
        },
    ) {
        androidx.compose.foundation.layout.Row(Modifier.padding(bottom = 16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Box(Modifier.size(84.dp).background(picked, RoundedCornerShape(20.dp)))
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                SlimText("Dune: Part Two", 22.sp, androidx.compose.ui.text.font.FontWeight.Normal, fit = true)
                SlimText("On disk", 15.5.sp, androidx.compose.ui.text.font.FontWeight.Medium, picked)
            }
        }
        if (!wallpaper) {
            SlimHeading("Colour", top = 0.dp)
            ColourBar(
                brush = androidx.compose.ui.graphics.Brush.horizontalGradient((0..12).map { customAccent(it * 30f, 0.5f) }),
                value = hue / 360f, step = 1f / 72f, label = "Colour", onChange = { hue = (it * 360f).coerceIn(0f, 359.9f) },
            )
            SlimHeading("Shade")
            ColourBar(
                brush = androidx.compose.ui.graphics.Brush.horizontalGradient(listOf(customAccent(hue, 1f), customAccent(hue, 0.5f), customAccent(hue, 0f))),
                value = 1f - shade, step = 0.05f, label = "Shade", onChange = { shade = (1f - it).coerceIn(0f, 1f) },
            )
        }
        if (canWallpaper) SlimSwitchRow("Match my wallpaper", wallpaper, { wallpaper = it }, Modifier.padding(top = 8.dp), divider = false)
    }
}

/**
 * A pill-shaped colour bar with a round handle. Drag or tap to pick; on TV it takes focus and Left/Right
 * move the handle by [step] (on a white block while focused).
 */
@Composable
private fun ColourBar(
    brush: androidx.compose.ui.graphics.Brush,
    value: Float,
    step: Float,
    label: String,
    onChange: (Float) -> Unit,
) {
    val source = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    val focused by source.collectIsFocusedAsState()
    val ring = MaterialTheme.colorScheme.onSurface
    val latest = androidx.compose.runtime.rememberUpdatedState(onChange)
    val current = androidx.compose.runtime.rememberUpdatedState(value)
    Box(
        Modifier.fillMaxWidth().height(40.dp)
            .then(Modifier.tvOwnRing())
            .semantics { contentDescription = label }
            .onPreviewKeyEvent { e ->
                if (e.type != androidx.compose.ui.input.key.KeyEventType.KeyDown) return@onPreviewKeyEvent false
                when (e.key) {
                    androidx.compose.ui.input.key.Key.DirectionLeft -> { latest.value((current.value - step).coerceIn(0f, 1f)); true }
                    androidx.compose.ui.input.key.Key.DirectionRight -> { latest.value((current.value + step).coerceIn(0f, 1f)); true }
                    else -> false
                }
            }
            .focusable(interactionSource = source)
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    latest.value((down.position.x / size.width).coerceIn(0f, 1f))
                    drag(down.id) { ch -> ch.consume(); latest.value((ch.position.x / size.width).coerceIn(0f, 1f)) }
                }
            }
            .drawBehind {
                val h = size.height
                val barH = 26.dp.toPx()
                val top = (h - barH) / 2
                // Under the remote: a flat white block behind the bar.
                if (focused) drawRoundRect(ring, topLeft = androidx.compose.ui.geometry.Offset(-6.dp.toPx(), 0f), size = androidx.compose.ui.geometry.Size(size.width + 12.dp.toPx(), h), cornerRadius = androidx.compose.ui.geometry.CornerRadius(10.dp.toPx()))
                drawRoundRect(brush, topLeft = androidx.compose.ui.geometry.Offset(0f, top), size = androidx.compose.ui.geometry.Size(size.width, barH), cornerRadius = androidx.compose.ui.geometry.CornerRadius(barH / 2))
                val r = 16.dp.toPx()
                val x = (value.coerceIn(0f, 1f) * (size.width - 2 * r)) + r
                drawCircle(Color.White, r, androidx.compose.ui.geometry.Offset(x, h / 2))
            },
    )
}

@Composable
private fun AboutText(modifier: Modifier = Modifier) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val version = remember {
        runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName }.getOrNull() ?: ""
    }
    val words = "Plundarr shows and plays what is on your own Radarr, Sonarr and Jellyfin servers. It has no servers or media of its own, and talks only to the servers you add."
    if (!dev.arrhub.tv.LocalIsTv.current) {
        Column(modifier) {
            SlimText("Plundarr", 34.sp, androidx.compose.ui.text.font.FontWeight.Normal)
            if (version.isNotBlank()) SlimText("Version $version", 16.5.sp, androidx.compose.ui.text.font.FontWeight.Normal, MaterialTheme.colorScheme.onSurfaceVariant, Modifier.padding(top = 4.dp, bottom = 18.dp))
            Prose(words, size = 17.sp)
            SlimHeading("Credits", top = 26.dp, bottom = 8.dp)
            Credits(16.sp)
        }
        return
    }
    // Focusable on TV so the remote can scroll down to it (nothing else below it takes focus).
    Column(modifier.fillMaxWidth().tvFocusable().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(words, style = MaterialTheme.typography.bodyMedium.copy(fontSize = 15.sp, lineHeight = 22.sp), color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (version.isNotBlank()) SlimText("Version $version", 14.sp, androidx.compose.ui.text.font.FontWeight.SemiBold, MaterialTheme.colorScheme.onSurfaceVariant)
        Credits(14.sp)
    }
}

/** Where movie and show details come from. TMDB's terms ask for its logo and this exact sentence, smaller than our own name. */
@Composable
private fun Credits(size: androidx.compose.ui.unit.TextUnit) {
    val grey = MaterialTheme.colorScheme.onSurfaceVariant
    androidx.compose.foundation.layout.Row(Modifier.padding(vertical = 4.dp), Arrangement.spacedBy(16.dp), Alignment.CenterVertically) {
        androidx.compose.foundation.Image(androidx.compose.ui.res.painterResource(dev.arrhub.R.drawable.tmdb), "TMDB", Modifier.size(52.dp, 37.5.dp).tvPicture())
        Prose("This product uses the TMDB API but is not endorsed or certified by TMDB.", Modifier.weight(1f), size, grey)
    }
    Prose("Some show details and episode lists come from TVmaze.com, under CC BY-SA.", Modifier.padding(top = 6.dp), size, grey)
}
