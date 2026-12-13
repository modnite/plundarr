package dev.arrhub.tv.ui

import dev.arrhub.tv.tvFocusRing

import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Tv
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.foundation.border
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import androidx.compose.ui.layout.layout
import dev.arrhub.AppGraph
import dev.arrhub.api.ArrClient
import dev.arrhub.api.MediaItem
import dev.arrhub.auth.ArrService
import dev.arrhub.auth.BackupScreen
import dev.arrhub.auth.CredentialStore
import dev.arrhub.auth.ServerConfig
import dev.arrhub.auth.SetupScreen
import dev.arrhub.jellyfin.JellyfinSetupScreen
import dev.arrhub.jellyfin.rememberJellyfinMatches
import dev.arrhub.tv.PendingSearch
import dev.arrhub.ui.ButtonLabel
import dev.arrhub.ui.CalendarScreen
import dev.arrhub.ui.NotificationSettingsScreen
import dev.arrhub.ui.QueueScreen
import dev.arrhub.ui.SettingsScreen
import dev.arrhub.ui.rememberLoader

/** Same icons as the phone's tabs. */
private enum class TvSection(val label: String, val icon: ImageVector) {
    SEARCH("Search", Icons.Filled.Search),
    MOVIES("Movies", Icons.Filled.Movie),
    SHOWS("Shows", Icons.Filled.Tv),
    QUEUE("Queue", Icons.Filled.Download),
    CALENDAR("Calendar", Icons.Filled.CalendarMonth),
    SETTINGS("Settings", Icons.Filled.Settings),
}

private const val MENU_SETTLE_MS = 180L

private enum class TvOverlay { NONE, EDIT_SERVERS, COPY_FROM_PHONE, BACKUP, JELLYFIN_SETUP, NOTIFICATIONS, PROWLARR }

/**
 * The TV interface: a side menu, poster rows and full-screen details. Shares the servers, login,
 * Jellyfin setup and backups with the phone interface; MainActivity picks this one on a TV.
 */
@Composable
fun TvApp(store: CredentialStore) {
    val configs by store.configs.collectAsState(initial = null)
    val current = configs
    // The TV leans harder on the chosen accent than the phone: backgrounds and panels take a visible tint of it.
    val base = MaterialTheme.colorScheme
    val tinted = remember(base) { tvTinted(base) }
    MaterialTheme(colorScheme = tinted) {
    // A Surface sets the default text colour (onBackground); without it Compose text falls back to black.
    androidx.compose.material3.Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background, contentColor = MaterialTheme.colorScheme.onBackground) {
    when {
        current == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        current.isEmpty() -> SetupScreen(store = store, onDone = {})
        else -> TvHome(store, current)
    }
    }
    }
}

@Composable
private fun TvHome(store: CredentialStore, configs: Map<ArrService, ServerConfig>) {
    val clients = remember(configs) { configs.mapValues { ArrClient.forConfig(it.value) } }
    val prowlarr by store.prowlarr.collectAsState(initial = null)
    val sections = TvSection.entries.filter {
        when (it) {
            TvSection.MOVIES -> ArrService.RADARR in clients
            TvSection.SHOWS -> ArrService.SONARR in clients
            else -> true
        }
    }
    // No home page: open to the movie library, or shows if there is no Radarr.
    val home = if (TvSection.MOVIES in sections) TvSection.MOVIES else TvSection.SHOWS
    var section by rememberSaveable { mutableStateOf(home) }
    if (section !in sections) section = home
    var open by remember { mutableStateOf<Pair<ArrClient, MediaItem>?>(null) }
    // The library takes focus at start-up and when you come back from a title, never while you browse the menu.
    var libraryFocus by remember { mutableStateOf(true) }
    var overlay by rememberSaveable { mutableStateOf(TvOverlay.NONE) }
    val matches = rememberJellyfinMatches()
    val jellyfin by AppGraph.jellyfinStore.config.collectAsState(initial = null)

    // Libraries load once and stay loaded while you move around; places remember scroll and focus.
    val radarr = clients[ArrService.RADARR]
    val sonarr = clients[ArrService.SONARR]
    val movies = radarr?.let { c -> rememberLoader(c) { c.library() } }
    val shows = sonarr?.let { c -> rememberLoader(c) { c.library() } }
    // Libraries follow the queue (a grab, an import or an add), like the phone. The light queue poll
    // behind the phone's Queue badge reports what changed.
    radarr?.let { dev.arrhub.ui.rememberQueueSummary(it) }
    sonarr?.let { dev.arrhub.ui.rememberQueueSummary(it) }
    dev.arrhub.ui.RefreshOnQueueChange(ArrService.RADARR, movies)
    dev.arrhub.ui.RefreshOnQueueChange(ArrService.SONARR, shows)
    val moviePlace = remember(radarr) { LibraryPlace() }
    val showPlace = remember(sonarr) { LibraryPlace() }
    // Search results and the Queue/Calendar server choice survive opening a title and switching sections.
    val searchState = remember { TvSearchState() }
    var perServer by rememberSaveable { mutableStateOf<String?>(null) }

    // Remote search button / "search Plundarr for …" lands on Search.
    val pending by PendingSearch.request.collectAsState()
    val openSettings by dev.arrhub.ui.PendingSettings.open.collectAsState()
    LaunchedEffect(openSettings) {
        if (openSettings) { dev.arrhub.ui.PendingSettings.open.value = false; open = null; overlay = TvOverlay.NONE; section = TvSection.SETTINGS }
    }
    LaunchedEffect(pending) { if (pending != null) { open = null; overlay = TvOverlay.NONE; libraryFocus = true; section = TvSection.SEARCH } }

    // Settings sub-screens reuse the phone ones.
    when (overlay) {
        TvOverlay.EDIT_SERVERS -> { BackHandler { overlay = TvOverlay.NONE }; TvPhoneFrame(fullScreen = true) { SetupScreen(store, onDone = { overlay = TvOverlay.NONE }, onBack = { overlay = TvOverlay.NONE }) }; return }
        TvOverlay.COPY_FROM_PHONE -> { BackHandler { overlay = TvOverlay.NONE }; TvPhoneFrame(fullScreen = true) { SetupScreen(store, onDone = { overlay = TvOverlay.NONE }, onBack = { overlay = TvOverlay.NONE }, startCopy = true) }; return }
        TvOverlay.BACKUP -> { BackHandler { overlay = TvOverlay.NONE }; TvPhoneFrame(fullScreen = true) { BackupScreen(store, onBack = { overlay = TvOverlay.NONE }) }; return }
        TvOverlay.JELLYFIN_SETUP -> {
            BackHandler { overlay = TvOverlay.NONE }
            TvPhoneFrame(fullScreen = true) { JellyfinSetupScreen(AppGraph.jellyfinStore, onDone = { overlay = TvOverlay.NONE }, onBack = { overlay = TvOverlay.NONE }) }; return
        }
        TvOverlay.NOTIFICATIONS -> {
            BackHandler { overlay = TvOverlay.NONE }
            TvPhoneFrame(fullScreen = true) { NotificationSettingsScreen(jellyfinReady = jellyfin?.isReady == true, onBack = { overlay = TvOverlay.NONE }) }; return
        }
        TvOverlay.PROWLARR -> {
            val p = prowlarr
            if (p != null) {
                BackHandler { overlay = TvOverlay.NONE }
                TvPhoneFrame(fullScreen = true) { dev.arrhub.ui.ProwlarrScreen(p, onBack = { overlay = TvOverlay.NONE }) }; return
            }
        }
        TvOverlay.NONE -> {}
    }

    open?.let { (client, item) ->
        BackHandler { open = null }
        Box(Modifier.fillMaxSize()) {
            TvDetails(
                client, item, matches,
                // The library reloads by itself after an add (LibraryRefresh).
                onSetupJellyfin = { open = null; overlay = TvOverlay.JELLYFIN_SETUP },
                jellyfinSignedIn = jellyfin?.isReady == true,
            )
        }
        return
    }

    var warm by remember { mutableStateOf(emptySet<TvSection>()) }
    LaunchedEffect(section) {
        if (section == TvSection.MOVIES || section == TvSection.SHOWS) warm = warm + section
        kotlinx.coroutines.delay(4000)
        warm = warm + TvSection.MOVIES + TvSection.SHOWS
    }

    // Back from another section goes to the home library first, then leaves the app.
    BackHandler(enabled = section != home) { section = home }

    // The menu floats over the page (like the Samsung TV app) instead of sitting beside it: when it widened,
    // the whole library was laid out again on every frame of that animation. No background fill here: the
    // Surface behind already paints it, and every full-screen layer costs a slow TV's GPU time.
    Box(Modifier.fillMaxSize()) {
        Box(Modifier.padding(start = SideMenuRail).fillMaxSize()) {
            // Both libraries stay composed once shown (and the other one is built in the background a few
            // seconds after start), so switching Movies/Shows in the menu doesn't stall for the quarter second
            // it takes a slow TV to build a library page. The hidden one is neither drawn nor focusable.
            for (lib in listOf(TvSection.MOVIES, TvSection.SHOWS)) {
                if (lib !in sections || (lib != section && lib !in warm)) continue
                val active = lib == section
                androidx.compose.runtime.key(lib) {
                    Box(if (active) Modifier.fillMaxSize() else HiddenPage) {
                        if (lib == TvSection.MOVIES && radarr != null && movies != null) TvLibrary(ArrService.RADARR, movies, matches, moviePlace, libraryFocus && active, radarr = radarr as? dev.arrhub.api.RadarrClient, active = active) { libraryFocus = true; open = radarr to it }
                        if (lib == TvSection.SHOWS && sonarr != null && shows != null) TvLibrary(ArrService.SONARR, shows, matches, showPlace, libraryFocus && active) { libraryFocus = true; open = sonarr to it }
                    }
                }
            }
            when (section) {
                TvSection.MOVIES, TvSection.SHOWS -> {}
                TvSection.SEARCH -> TvSearch(clients, searchState, libraryFocus) { c, item -> libraryFocus = true; open = c to item }
                TvSection.QUEUE -> PerServer(clients, perServer, { perServer = it }) { QueueScreen(it) }
                TvSection.CALENDAR -> PerServer(clients, perServer, { perServer = it }) { CalendarScreen(it) }
                TvSection.SETTINGS -> TvPhoneFrame { SettingsScreen(
                    store = store, configs = configs,
                    onBack = { section = home },
                    onEditServers = { overlay = TvOverlay.EDIT_SERVERS },
                    onBackup = { overlay = TvOverlay.BACKUP },
                    onNotifications = { overlay = TvOverlay.NOTIFICATIONS },
                    onProwlarr = { overlay = TvOverlay.PROWLARR },
                    onCopyHere = { overlay = TvOverlay.COPY_FROM_PHONE },
                    onLoggedOut = { section = home },
                    jellyfin = jellyfin,
                    onJellyfin = { overlay = TvOverlay.JELLYFIN_SETUP },
                ) }
            }
        }
        SideMenu(
            sections, section,
            onSelect = { libraryFocus = false; section = it },
            onEnter = { libraryFocus = true; section = it },
        )
    }
}

/** Queue and Calendar are per server: a Movies/Shows switch on top, then the phone screen. */
@Composable
private fun PerServer(
    clients: Map<ArrService, ArrClient>,
    chosen: String?,
    onChoose: (String) -> Unit,
    content: @Composable (ArrClient) -> Unit,
) {
    val service = chosen?.let { runCatching { ArrService.valueOf(it) }.getOrNull() }?.takeIf { it in clients } ?: clients.keys.first()
    TvPhoneFrame {
        Column(Modifier.fillMaxSize()) {
            if (clients.size > 1) {
                // Lines up with the phone screen's own 16dp edge underneath.
                Row(Modifier.padding(start = 16.dp, top = 4.dp, bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    clients.keys.forEach { s ->
                        TvButton(
                            if (s == ArrService.RADARR) "Movies" else "Shows", { onChoose(s.name) },
                            icon = if (s == service) Icons.Filled.Check else if (s == ArrService.RADARR) Icons.Filled.Movie else Icons.Filled.Tv,
                        )
                    }
                }
            }
            Box(Modifier.weight(1f)) { content(clients.getValue(service)) }
        }
    }
}

/**
 * Phone screens shown on a TV (Queue, Calendar, Settings and its sub-screens): kept inside the TV-safe
 * area (48dp sides, 27dp top and bottom, counting the screens' own 16dp edge), at a readable width
 * instead of stretched across the set, with text one step larger for viewing from the sofa.
 */
@Composable
private fun TvPhoneFrame(fullScreen: Boolean = false, content: @Composable () -> Unit) {
    val d = androidx.compose.ui.platform.LocalDensity.current
    val bigger = remember(d) { androidx.compose.ui.unit.Density(d.density, d.fontScale * 1.12f) }
    androidx.compose.runtime.CompositionLocalProvider(androidx.compose.ui.platform.LocalDensity provides bigger) {
        Box(
            Modifier.fillMaxSize()
                .padding(start = if (fullScreen) TvDims.edge - 16.dp else 8.dp, end = TvDims.edge - 16.dp, top = 17.dp, bottom = 27.dp),
            // Next to the side menu the page starts at the left; full-screen forms sit in the middle.
            contentAlignment = if (fullScreen) Alignment.TopCenter else Alignment.TopStart,
        ) {
            // tvFocusRing: Material buttons and chips on these phone screens get the TV focus ring too.
            Box(Modifier.fillMaxHeight().widthIn(max = 900.dp).tvFocusRing()) { content() }
        }
    }
}

/** Width of the closed menu: 48dp entries with 14dp either side. Pages start right of it. */
private val SideMenuRail = 76.dp

/**
 * Icon rail that widens to show labels while the remote is in it, drawn over the page.
 * [onSelect] opens a section as the remote rests on its entry; [onEnter] opens it and moves into it
 * (Right pressed before the short pause ran out).
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun SideMenu(sections: List<TvSection>, selected: TvSection, onSelect: (TvSection) -> Unit, onEnter: (TvSection) -> Unit) {
    var inside by remember { mutableStateOf(false) }
    val cs = MaterialTheme.colorScheme
    val requesters = remember { TvSection.entries.associateWith { FocusRequester() } }
    Column(
        Modifier.fillMaxHeight().background(if (inside) cs.surfaceContainerLowest.copy(alpha = 0.94f) else Color.Transparent)
            // Coming back with Left always lands on the open section, so it doesn't switch by accident.
            .focusProperties { enter = { requesters[selected] ?: FocusRequester.Default } }
            .onFocusChanged { inside = it.hasFocus }.focusGroup()
            .animateContentSize()
            .padding(horizontal = 14.dp, vertical = 28.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
    ) {
        sections.forEach { s ->
            val source = remember { MutableInteractionSource() }
            val focused by source.collectIsFocusedAsState()
            val on = s == selected
            // Like the TV home screen: moving onto a menu entry opens it, Right goes into it. The short pause
            // means running down the menu doesn't build every page on the way (each one is a lot of work
            // for a slow TV); Right during the pause opens this entry at once and goes into it.
            LaunchedEffect(focused) { if (focused && !on) { kotlinx.coroutines.delay(MENU_SETTLE_MS); onSelect(s) } }
            // The open section keeps its tint; the remote's position is the app-wide ring (text colour, no fill).
            // The open section wears the theme's accent (a tinted pill, accent icon), so the colour
            // chosen in Settings shows on the main screens; the remote's position stays the white ring.
            val bg = if (on) cs.primaryContainer else Color.Transparent
            val fg = when {
                on -> cs.primary
                focused -> cs.onSurface
                else -> cs.onSurfaceVariant
            }
            Row(
                Modifier.focusRequester(requesters.getValue(s)).height(48.dp).let { if (inside) it.width(170.dp) else it.width(48.dp) }
                    .background(bg, CircleShape)
                    .then(if (focused) Modifier.border(3.dp, cs.onSurface, CircleShape) else Modifier)
                    .onPreviewKeyEvent { e ->
                        val right = e.key == androidx.compose.ui.input.key.Key.DirectionRight
                        if (right && focused && s != selected) {
                            if (e.type == androidx.compose.ui.input.key.KeyEventType.KeyDown) onEnter(s)
                            true
                        } else false
                    }
                    .clickable(source, indication = null) { onSelect(s) }
                    .padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(s.icon, s.label, Modifier.size(24.dp), tint = fg)
                if (inside) { Spacer(Modifier.width(14.dp)); ButtonLabel(s.label, color = fg, style = MaterialTheme.typography.titleSmall) }
            }
        }
    }
}

/** Keeps a page composed but not drawn, not placed and not reachable with the remote. */
@OptIn(ExperimentalComposeUiApi::class)
private val HiddenPage = Modifier
    .focusProperties { enter = { androidx.compose.ui.focus.FocusRequester.Cancel }; canFocus = false }
    .focusGroup()
    .layout { m, c -> m.measure(c); layout(0, 0) {} }
