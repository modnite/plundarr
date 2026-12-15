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
import dev.arrhub.ui.SettingsAppearance
import dev.arrhub.ui.QueueBadges
import dev.arrhub.ui.accent
import dev.arrhub.tv.SearchRequest
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material3.Text
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.em
import dev.arrhub.ui.rememberLoader

/** The pages of the TV app: the two libraries, then what the top row's pill buttons open. */
private enum class TvSection(val label: String) {
    SEARCH("Search"),
    MOVIES("Movies"),
    SHOWS("Shows"),
    ACTIVITY("Activity"),
    SETTINGS("Settings"),
}

private enum class TvOverlay { NONE, EDIT_SERVERS, COPY_FROM_PHONE, BACKUP, JELLYFIN_SETUP, NOTIFICATIONS, PROWLARR }

/**
 * The TV interface: a top row (Movies / Shows, search, Activity, Settings), the library grid and full-screen details. Shares the servers, login,
 * Jellyfin setup and backups with the phone interface; MainActivity picks this one on a TV.
 */
@Composable
fun TvApp(store: CredentialStore) {
    val configs by store.configs.collectAsState(initial = null)
    val current = configs
    // The TV leans harder on the chosen accent than the phone: backgrounds and panels take a visible tint of it.
    val base = MaterialTheme.colorScheme
    val tinted = remember(base) { tvTinted(base) }
    // MaterialTheme puts its ripple back as the default indication, which fills a focused row grey. Keep the
    // TV's ring (no fill) from TvProviders instead.
    val tvIndication = androidx.compose.foundation.LocalIndication.current
    MaterialTheme(colorScheme = tinted) {
    androidx.compose.runtime.CompositionLocalProvider(androidx.compose.foundation.LocalIndication provides tvIndication) {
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
    val radarrQueue = radarr?.let { dev.arrhub.ui.rememberQueueSummary(it) }
    val sonarrQueue = sonarr?.let { dev.arrhub.ui.rememberQueueSummary(it) }
    dev.arrhub.ui.RefreshOnQueueChange(ArrService.RADARR, movies)
    dev.arrhub.ui.RefreshOnQueueChange(ArrService.SONARR, shows)
    val moviePlace = remember(radarr) { LibraryPlace() }
    val showPlace = remember(sonarr) { LibraryPlace() }
    // Search results and the Activity server choice survive opening a title and switching sections.
    val searchState = remember { TvSearchState() }
    var perServer by rememberSaveable { mutableStateOf<String?>(null) }

    // Remote search button / "search Plundarr for …" lands on Search.
    val pending by PendingSearch.request.collectAsState()
    val openSettings by dev.arrhub.ui.PendingSettings.open.collectAsState()
    LaunchedEffect(openSettings) {
        if (openSettings) { dev.arrhub.ui.PendingSettings.open.value = false; open = null; overlay = TvOverlay.NONE; section = TvSection.SETTINGS }
    }
    LaunchedEffect(pending) { if (pending != null) { open = null; overlay = TvOverlay.NONE; libraryFocus = true; section = TvSection.SEARCH } }

    // Settings sub-screens (the phone ones) open beside the Settings list; a title's "Set up Jellyfin" goes there too.

    open?.let { (client, item) ->
        BackHandler { open = null }
        Box(Modifier.fillMaxSize()) {
            TvDetails(
                client, item, matches,
                // The library reloads by itself after an add (LibraryRefresh).
                onSetupJellyfin = { open = null; section = TvSection.SETTINGS; overlay = TvOverlay.JELLYFIN_SETUP },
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

    // Back from another section goes to the home library first, then leaves the app. In Settings, Back
    // first closes the sub-screen beside the list.
    BackHandler(enabled = section != home) { section = home; overlay = TvOverlay.NONE }
    BackHandler(enabled = section == TvSection.SETTINGS && overlay != TvOverlay.NONE) { overlay = TvOverlay.NONE }

    val queue = listOfNotNull(
        radarrQueue?.let { ArrService.RADARR.accent() to it },
        sonarrQueue?.let { ArrService.SONARR.accent() to it },
    )
    // No background fill here: the Surface behind already paints it, and every full-screen layer costs a
    // slow TV's GPU time.
    Column(Modifier.fillMaxSize()) {
        TvTopRow(
            sections, section, queue,
            onSelect = { s -> libraryFocus = false; if (s != TvSection.SETTINGS) overlay = TvOverlay.NONE; section = s },
            // "Search or say a title": opens Search and listens (Search falls back to typing without a microphone).
            onVoice = { PendingSearch.post(SearchRequest.Listen) },
        )
        Box(Modifier.weight(1f).fillMaxWidth()) {
            // Both libraries stay composed once shown (and the other one is built in the background a few
            // seconds after start), so switching Movies/Shows doesn't stall for the quarter second it takes
            // a slow TV to build a library page. The hidden one is neither drawn nor focusable.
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
                TvSection.ACTIVITY -> TvActivity(clients, perServer) { perServer = it }
                TvSection.SETTINGS -> TvScreens {
                    Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(28.dp)) {
                        Box(Modifier.width(340.dp).fillMaxHeight()) {
                            SettingsScreen(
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
                                tvList = true,
                                onAppearance = { overlay = TvOverlay.NONE },
                            )
                        }
                        // The chosen part of Settings, beside the list.
                        Box(Modifier.weight(1f).fillMaxHeight()) {
                            val close = { overlay = TvOverlay.NONE }
                            androidx.compose.runtime.key(overlay) {
                                when (overlay) {
                                    TvOverlay.NONE -> SettingsAppearance()
                                    TvOverlay.EDIT_SERVERS -> SetupScreen(store, onDone = close, onBack = close)
                                    TvOverlay.COPY_FROM_PHONE -> SetupScreen(store, onDone = close, onBack = close, startCopy = true)
                                    TvOverlay.BACKUP -> BackupScreen(store, onBack = close)
                                    TvOverlay.JELLYFIN_SETUP -> JellyfinSetupScreen(AppGraph.jellyfinStore, onDone = close, onBack = close)
                                    TvOverlay.NOTIFICATIONS -> NotificationSettingsScreen(jellyfinReady = jellyfin?.isReady == true, onBack = close)
                                    TvOverlay.PROWLARR -> prowlarr?.let { dev.arrhub.ui.ProwlarrScreen(it, onBack = close) } ?: SettingsAppearance()
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * The row across the top of every TV page: Movies / Shows as the page title (or the page's own title),
 * then the search pill, Activity with the queue badge, and Settings. Same sizes as the 1280 x 720 mockup
 * scaled to the TV's 960 x 540 dp.
 */
@Composable
private fun TvTopRow(
    sections: List<TvSection>,
    section: TvSection,
    queue: List<Pair<Color, dev.arrhub.ui.QueueSummary>>,
    onSelect: (TvSection) -> Unit,
    onVoice: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val big = MaterialTheme.typography.headlineLarge.copy(
        fontSize = 30.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.02).em,
    )
    val pillText = MaterialTheme.typography.titleSmall.copy(fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
    Row(
        Modifier.fillMaxWidth().padding(start = TvDims.edge, end = TvDims.edge, top = 24.dp, bottom = 6.dp).height(52.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        if (section == TvSection.MOVIES || section == TvSection.SHOWS) {
            sections.filter { it == TvSection.MOVIES || it == TvSection.SHOWS }.forEach { s ->
                FocusBox({ onSelect(s) }, shape = RoundedCornerShape(10.dp), focusedScale = 1f) {
                    Text(
                        s.label, Modifier.padding(horizontal = 6.dp), style = big, maxLines = 1, softWrap = false,
                        color = if (s == section) cs.onSurface else cs.onSurfaceVariant.copy(alpha = 0.75f),
                    )
                }
            }
        } else {
            Text(section.label, Modifier.padding(horizontal = 6.dp), style = big, maxLines = 1, softWrap = false)
        }
        Spacer(Modifier.weight(1f))
        FocusBox(onVoice, shape = CircleShape, focusedScale = 1.04f) {
            Row(
                Modifier.width(255.dp).height(42.dp).background(cs.surfaceContainer)
                    .border(2.dp, dev.arrhub.ui.LocalAccent.current, CircleShape).padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Filled.Mic, null, Modifier.size(20.dp), tint = cs.primary)
                Spacer(Modifier.width(10.dp))
                ButtonLabel("Search or say a title", color = cs.onSurface, style = pillText.copy(fontWeight = FontWeight.Medium))
            }
        }
        FocusBox({ onSelect(TvSection.ACTIVITY) }, shape = CircleShape, focusedScale = 1.04f) {
            Row(
                Modifier.height(42.dp).border(1.dp, cs.outlineVariant, CircleShape).padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ButtonLabel("Activity", color = cs.onSurface, style = pillText)
                QueueBadges(queue)
            }
        }
        FocusBox({ onSelect(TvSection.SETTINGS) }, shape = CircleShape, focusedScale = 1.04f) {
            Box(Modifier.size(42.dp).border(1.dp, cs.outlineVariant, CircleShape), contentAlignment = Alignment.Center) {
                Icon(Icons.Filled.Settings, "Settings", Modifier.size(22.dp), tint = cs.onSurface)
            }
        }
    }
}

/** Activity on TV: the queue on the left, the calendar on the right, for one server at a time. */
@Composable
private fun TvActivity(clients: Map<ArrService, ArrClient>, chosen: String?, onChoose: (String) -> Unit) {
    val service = chosen?.let { runCatching { ArrService.valueOf(it) }.getOrNull() }?.takeIf { it in clients } ?: clients.keys.first()
    val client = clients.getValue(service)
    TvScreens {
        Column(Modifier.fillMaxSize()) {
            if (clients.size > 1) {
                // Lines up with the phone screens' own 20dp edge underneath.
                Row(Modifier.padding(start = 20.dp, top = 4.dp, bottom = 4.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    clients.keys.forEach { s -> TvChip(if (s == ArrService.RADARR) "Movies" else "Shows", s == service, { onChoose(s.name) }) }
                }
            }
            Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(28.dp)) {
                Column(Modifier.weight(1f).fillMaxHeight()) {
                    TvLabel("Queue", Modifier.padding(start = 20.dp, top = 8.dp))
                    Box(Modifier.weight(1f)) { androidx.compose.runtime.key(service) { QueueScreen(client) } }
                }
                Column(Modifier.weight(1f).fillMaxHeight()) {
                    TvLabel("Calendar", Modifier.padding(start = 20.dp, top = 8.dp))
                    Box(Modifier.weight(1f)) { androidx.compose.runtime.key(service) { CalendarScreen(client) } }
                }
            }
        }
    }
}

/**
 * Phone screens shown on a TV (Queue, Calendar, Settings and its sub-screens): inside the TV-safe area
 * (48dp sides counting the screens' own 20dp edge, 27dp bottom), with text one step larger for viewing
 * from the sofa.
 */
@Composable
private fun TvScreens(content: @Composable () -> Unit) {
    val d = androidx.compose.ui.platform.LocalDensity.current
    val bigger = remember(d) { androidx.compose.ui.unit.Density(d.density, d.fontScale * 1.12f) }
    androidx.compose.runtime.CompositionLocalProvider(androidx.compose.ui.platform.LocalDensity provides bigger) {
        // tvFocusRing: Material buttons and chips on these phone screens get the TV focus ring too.
        Box(Modifier.fillMaxSize().padding(start = TvDims.edge - 20.dp, end = TvDims.edge - 20.dp, top = 4.dp, bottom = 27.dp).tvFocusRing()) { content() }
    }
}

/** Keeps a page composed but not drawn, not placed and not reachable with the remote. */
@OptIn(ExperimentalComposeUiApi::class)
private val HiddenPage = Modifier
    .focusProperties { enter = { androidx.compose.ui.focus.FocusRequester.Cancel }; canFocus = false }
    .focusGroup()
    .layout { m, c -> m.measure(c); layout(0, 0) {} }
