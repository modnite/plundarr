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
import dev.arrhub.auth.CredentialStore
import dev.arrhub.auth.ServerConfig
import dev.arrhub.auth.SetupScreen
import dev.arrhub.jellyfin.rememberJellyfinMatches
import dev.arrhub.tv.PendingSearch
import dev.arrhub.ui.ButtonLabel
import dev.arrhub.ui.CalendarScreen
import dev.arrhub.ui.Glyph
import dev.arrhub.ui.Load
import dev.arrhub.ui.QueueScreen
import dev.arrhub.ui.SettingsPage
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
    val settings = remember { TvSettingsPlace() }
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
    // Search results survive opening a title and switching sections.
    val searchState = remember { TvSearchState() }
    var refreshActivity by remember { mutableStateOf(0) }

    // Remote search button / "search Plundarr for …" lands on Search.
    val pending by PendingSearch.request.collectAsState()
    val openSettings by dev.arrhub.ui.PendingSettings.open.collectAsState()
    LaunchedEffect(openSettings) {
        if (openSettings) { dev.arrhub.ui.PendingSettings.open.value = false; open = null; settings.show(SettingsPage.UPDATES); section = TvSection.SETTINGS }
    }
    LaunchedEffect(pending) { if (pending != null) { open = null; libraryFocus = true; section = TvSection.SEARCH } }

    open?.let { (client, item) ->
        BackHandler { open = null }
        Box(Modifier.fillMaxSize()) {
            TvDetails(
                client, item, matches,
                // The library reloads by itself after an add (LibraryRefresh).
                onSetupJellyfin = { open = null; section = TvSection.SETTINGS; settings.show(SettingsPage.SERVERS, SettingsPage.JELLYFIN) },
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
    // first closes a page opened from another (TvSettings handles that).
    BackHandler(enabled = section != home) { section = home; libraryFocus = true }

    val queue = listOfNotNull(
        radarrQueue?.let { ArrService.RADARR.accent() to it },
        sonarrQueue?.let { ArrService.SONARR.accent() to it },
    )
    // No background fill here: the Surface behind already paints it, and every full-screen layer costs a
    // slow TV's GPU time.
    Column(Modifier.fillMaxSize()) {
        TvTopRow(
            sections, section, queue,
            onSelect = { s -> libraryFocus = false; if (s == TvSection.SETTINGS && section != s) settings.show(SettingsPage.SERVERS); section = s },
            // "Search or say a title": opens Search and listens (Search falls back to typing without a microphone).
            onVoice = { PendingSearch.post(SearchRequest.Listen) },
            beside = {
                when (section) {
                    TvSection.MOVIES -> TvViewButton(moviePlace, (movies?.state as? Load.Ok)?.value.orEmpty(), true, matches != null)
                    TvSection.SHOWS -> TvViewButton(showPlace, (shows?.state as? Load.Ok)?.value.orEmpty(), false, matches != null)
                    TvSection.ACTIVITY -> FocusBox({ refreshActivity++ }, shape = CircleShape) {
                        Box(Modifier.size(36.dp).border(1.dp, MaterialTheme.colorScheme.outlineVariant, CircleShape), contentAlignment = Alignment.Center) {
                            Icon(Glyph.Refresh, "Refresh now", Modifier.size(16.5.dp))
                        }
                    }
                    else -> {}
                }
            },
        )
        // Without Jellyfin's answer the "Continue watching" row can't be there: say so instead of dropping it silently.
        val problem = dev.arrhub.jellyfin.jellyfinProblem(matches)
        if (problem != null && (section == TvSection.MOVIES || section == TvSection.SHOWS)) {
            Text(problem, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = TvDims.edge, vertical = 6.dp))
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            // Both libraries stay composed once shown (and the other one is built in the background a few
            // seconds after start), so switching Movies/Shows doesn't stall for the quarter second it takes
            // a slow TV to build a library page. The hidden one is neither drawn nor focusable.
            for (lib in listOf(TvSection.MOVIES, TvSection.SHOWS)) {
                if (lib !in sections || (lib != section && lib !in warm)) continue
                val active = lib == section
                androidx.compose.runtime.key(lib) {
                    Box(if (active) Modifier.fillMaxSize() else HiddenPage) {
                        if (lib == TvSection.MOVIES && radarr != null && movies != null) TvLibrary(ArrService.RADARR, movies, matches, moviePlace, libraryFocus && active, radarr = radarr as? dev.arrhub.api.RadarrClient, active = active, downloading = radarrQueue?.percent.orEmpty()) { libraryFocus = true; open = radarr to it }
                        if (lib == TvSection.SHOWS && sonarr != null && shows != null) TvLibrary(ArrService.SONARR, shows, matches, showPlace, libraryFocus && active, active = active, downloading = sonarrQueue?.percent.orEmpty()) { libraryFocus = true; open = sonarr to it }
                    }
                }
            }
            when (section) {
                TvSection.MOVIES, TvSection.SHOWS -> {}
                TvSection.SEARCH -> TvSearch(clients, searchState, libraryFocus) { c, item -> libraryFocus = true; open = c to item }
                TvSection.ACTIVITY -> TvActivity(clients.values.toList(), refreshActivity)
                TvSection.SETTINGS -> TvSettings(store, jellyfin, settings, onLoggedOut = { section = home })
            }
        }
    }
}

/**
 * The row across the top of every TV page: Movies / Shows as the page title (or the page's own title) with
 * [beside] next to it (View, or Refresh), then the search pill, Activity with the queue badge, and Settings.
 * Same sizes as the 1280 x 720 mockup scaled to the TV's 960 x 540 dp.
 */
@Composable
private fun TvTopRow(
    sections: List<TvSection>,
    section: TvSection,
    queue: List<Pair<Color, dev.arrhub.ui.QueueSummary>>,
    onSelect: (TvSection) -> Unit,
    onVoice: () -> Unit,
    beside: @Composable () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val big = MaterialTheme.typography.headlineLarge.copy(
        fontSize = 30.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.02).em,
    )
    val pillText = MaterialTheme.typography.titleSmall.copy(fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
    Row(
        // The titles carry 6dp of their own on each side, for the focus ring.
        Modifier.fillMaxWidth().padding(start = TvDims.edge - 6.dp, end = TvDims.edge, top = 23.5.dp, bottom = 6.5.dp).height(52.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (section == TvSection.MOVIES || section == TvSection.SHOWS) {
            sections.filter { it == TvSection.MOVIES || it == TvSection.SHOWS }.forEachIndexed { i, s ->
                if (i > 0) Spacer(Modifier.width(9.dp))
                FocusBox({ onSelect(s) }, shape = RoundedCornerShape(10.dp)) {
                    Text(
                        s.label, Modifier.padding(horizontal = 6.dp), style = big, maxLines = 1, softWrap = false,
                        color = if (s == section) cs.onSurface else cs.onSurfaceVariant.copy(alpha = 0.75f),
                    )
                }
            }
        } else {
            Text(section.label, Modifier.padding(horizontal = 6.dp), style = big, maxLines = 1, softWrap = false)
        }
        Spacer(Modifier.width(15.dp))
        beside()
        Spacer(Modifier.weight(1f))
        FocusBox(onVoice, shape = CircleShape) {
            Row(
                Modifier.width(232.5.dp).height(42.dp).background(cs.surfaceContainer)
                    .border(1.5.dp, dev.arrhub.ui.LocalAccent.current, CircleShape).padding(horizontal = 18.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Glyph.Mic, null, Modifier.size(16.5.dp), tint = cs.primary)
                Spacer(Modifier.width(9.dp))
                ButtonLabel("Search or say a title", color = cs.onSurface, style = pillText.copy(fontWeight = FontWeight.Medium))
            }
        }
        Spacer(Modifier.width(21.dp))
        FocusBox({ onSelect(TvSection.ACTIVITY) }, shape = CircleShape) {
            Row(
                Modifier.height(42.dp).border(1.dp, cs.outlineVariant, CircleShape).padding(horizontal = 16.5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(7.5.dp),
            ) {
                ButtonLabel("Activity", color = cs.onSurface, style = pillText)
                QueueBadges(queue)
            }
        }
        Spacer(Modifier.width(21.dp))
        FocusBox({ onSelect(TvSection.SETTINGS) }, shape = CircleShape) {
            Box(Modifier.size(42.dp).border(1.dp, cs.outlineVariant, CircleShape), contentAlignment = Alignment.Center) {
                Icon(Glyph.Settings, "Settings", Modifier.size(18.dp), tint = cs.onSurface)
            }
        }
    }
}

/** Activity on TV: the queue of every server on the left, the calendar on the right. */
@Composable
private fun TvActivity(clients: List<ArrClient>, refresh: Int) {
    // The rows reach 9dp past the text on both sides, for the focus ring. tvFocusRing: the buttons inside get it too.
    val first = remember { dev.arrhub.ui.TvFirstRow() }
    @OptIn(ExperimentalComposeUiApi::class)
    Row(
        Modifier.fillMaxSize().padding(start = TvDims.edge - 9.dp, end = TvDims.edge - 9.dp, top = 5.dp).tvFocusRing()
            .focusProperties { enter = { if (it == androidx.compose.ui.focus.FocusDirection.Down && first.there) first.focus else androidx.compose.ui.focus.FocusRequester.Default } }
            .focusGroup(),
    ) {
        Box(Modifier.width(423.dp).fillMaxHeight()) { androidx.compose.runtime.CompositionLocalProvider(dev.arrhub.ui.LocalTvFirstRow provides first) { QueueScreen(clients, refresh) } }
        Spacer(Modifier.width(36.dp))
        Box(Modifier.weight(1f).fillMaxHeight()) { CalendarScreen(clients, refresh) }
    }
}

/** Keeps a page composed but not drawn, not placed and not reachable with the remote. */
@OptIn(ExperimentalComposeUiApi::class)
private val HiddenPage = Modifier
    .focusProperties { enter = { androidx.compose.ui.focus.FocusRequester.Cancel }; canFocus = false }
    .focusGroup()
    .layout { m, c -> m.measure(c); layout(0, 0) {} }
