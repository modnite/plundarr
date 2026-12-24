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

/** The pages of the TV app: the menu across the top, in this order. */
private enum class TvSection(val label: String) {
    MOVIES("Movies"),
    SHOWS("Shows"),
    ACTIVITY("Activity"),
    SEARCH("Search"),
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
    // Picking several titles or downloads: while it is on, the top row holds what can be done with them.
    val queuePicks = remember(clients) { dev.arrhub.ui.Picks() }
    val queueFirst = remember { dev.arrhub.ui.TvFirstRow() }
    val picks = when (section) { TvSection.MOVIES -> moviePlace.picks; TvSection.SHOWS -> showPlace.picks; TvSection.ACTIVITY -> queuePicks; TvSection.SEARCH -> searchState.picks; else -> null }
    LaunchedEffect(section) { listOf(moviePlace.picks, showPlace.picks, queuePicks, searchState.picks).forEach { if (it !== picks) { it.stop(); it.comeBack = false } } }

    // Remote search button / "search Plundarr for …" lands on Search.
    val pending by PendingSearch.request.collectAsState()
    val openSettings by dev.arrhub.ui.PendingSettings.open.collectAsState()
    LaunchedEffect(openSettings) {
        if (openSettings) { dev.arrhub.ui.PendingSettings.open.value = false; open = null; settings.show(SettingsPage.UPDATES); section = TvSection.SETTINGS }
    }
    LaunchedEffect(pending) { if (pending != null) { open = null; libraryFocus = true; section = TvSection.SEARCH } }

    open?.let { (client, asked) ->
        BackHandler { open = null }
        // The library's newest copy, so the page follows what happens while it is open.
        val list = ((if (client === radarr) movies else shows)?.state as? Load.Ok)?.value
        val item = remember(list, asked) { asked.id?.let { id -> list?.firstOrNull { it.id == id } } ?: asked }
        Box(Modifier.fillMaxSize()) {
            TvDetails(
                client, item, matches,
                // The library reloads by itself after an add (LibraryRefresh).
                onSetupJellyfin = { open = null; section = TvSection.SETTINGS; settings.show(SettingsPage.SERVERS, SettingsPage.JELLYFIN) },
                jellyfinSignedIn = jellyfin?.isReady == true,
                onAdded = { searchState.forget(client.service) },
                onRemoved = { searchState.forget(client.service); open = null },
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
        if (picks?.on == true) dev.arrhub.ui.TvBulkRow(picks, Modifier.fillMaxWidth().padding(start = TvDims.edge, end = TvDims.edge, top = 22.dp, bottom = 6.dp))
        else TvTopRow(
            sections, section, queue,
            // Search puts the remote on Speak; every other page keeps it in the menu until Down is pressed.
            onSelect = { s -> libraryFocus = s == TvSection.SEARCH; if (s == TvSection.SETTINGS && section != s) settings.show(SettingsPage.SERVERS); section = s },
        )
        if (picks?.on != true) when (section) {
            TvSection.MOVIES, TvSection.SHOWS -> {
                val movie = section == TvSection.MOVIES
                val place = if (movie) moviePlace else showPlace
                val items = ((if (movie) movies else shows)?.state as? Load.Ok)?.value.orEmpty()
                TvToolRow(
                    {
                        val r = radarr as? dev.arrhub.api.RadarrClient
                        if (place.collection == null) TvViewButton(place, items, movie, matches != null) else if (movie && r != null) TvManageButton(place, r)
                    },
                    { if (items.isNotEmpty() && (place.filter != TvFilter.COLLECTIONS || place.collection != null)) dev.arrhub.ui.TvSelectButton(place.picks) },
                )
            }
            TvSection.ACTIVITY -> TvToolRow({
                if (queuePicks.there.isNotEmpty()) dev.arrhub.ui.TvSelectButton(queuePicks) { queueFirst.focus.requestFocus() }
                TvButton("Refresh", { refreshActivity++ }, icon = Glyph.Refresh)
            })
            else -> {}
        }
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
                        if (lib == TvSection.MOVIES && radarr != null && movies != null) TvLibrary(ArrService.RADARR, movies, matches, moviePlace, libraryFocus && active, client = radarr, radarr = radarr as? dev.arrhub.api.RadarrClient, active = active, downloading = radarrQueue?.percent.orEmpty()) { libraryFocus = true; open = radarr to it }
                        if (lib == TvSection.SHOWS && sonarr != null && shows != null) TvLibrary(ArrService.SONARR, shows, matches, showPlace, libraryFocus && active, client = sonarr, active = active, downloading = sonarrQueue?.percent.orEmpty()) { libraryFocus = true; open = sonarr to it }
                    }
                }
            }
            when (section) {
                TvSection.MOVIES, TvSection.SHOWS -> {}
                TvSection.SEARCH -> TvSearch(clients, searchState, libraryFocus) { c, item -> libraryFocus = true; open = c to item }
                TvSection.ACTIVITY -> TvActivity(remember(clients) { clients.values.toList() }, refreshActivity, queuePicks, queueFirst) { c, item -> libraryFocus = false; open = c to item }
                TvSection.SETTINGS -> TvSettings(store, jellyfin, settings, onLoggedOut = { section = home })
            }
        }
    }
}

/** The menu across the top of every TV page: always the same words, the page you are on underlined, the clock at the end. */
@Composable
private fun TvTopRow(
    sections: List<TvSection>,
    section: TvSection,
    queue: List<Pair<Color, dev.arrhub.ui.QueueSummary>>,
    onSelect: (TvSection) -> Unit,
) {
    val current = remember { FocusRequester() }
    Row(
        // Each word carries 16dp of its own on both sides, for the highlight.
        Modifier.fillMaxWidth().padding(start = TvDims.edge - 16.dp, end = TvDims.edge, top = 22.dp)
            .focusProperties { @OptIn(ExperimentalComposeUiApi::class) run { enter = { current } } }.focusGroup(),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        sections.forEach { s ->
            TvTab(
                s.label, s == section, { onSelect(s) }, if (s == section) Modifier.focusRequester(current) else Modifier,
                icon = if (s == TvSection.SEARCH) Glyph.Search else null, size = 19.sp, pad = 16.dp,
                after = if (s == TvSection.ACTIVITY) ({ QueueBadges(queue) }) else null,
            )
        }
        Spacer(Modifier.weight(1f))
        Text(clockNow(), style = MaterialTheme.typography.titleSmall.copy(fontSize = 15.sp), color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
    }
}

/** The time as this TV writes it, kept up to date. */
@Composable
private fun clockNow(): String {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val now by androidx.compose.runtime.produceState(System.currentTimeMillis()) {
        while (true) { kotlinx.coroutines.delay(60_000 - System.currentTimeMillis() % 60_000 + 50); value = System.currentTimeMillis() }
    }
    return android.text.format.DateFormat.getTimeFormat(ctx).format(java.util.Date(now))
}

/** The line of buttons under the menu: what the page shows at the left, [end] (Select) at the right. */
@Composable
internal fun TvToolRow(start: @Composable () -> Unit, end: @Composable () -> Unit = {}) = Row(
    Modifier.fillMaxWidth().padding(start = TvDims.edge, end = TvDims.edge, top = 14.dp).focusGroup(),
    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
) {
    start()
    Spacer(Modifier.weight(1f))
    end()
}

/** Activity on TV: the queue of every server on the left, the calendar on the right. */
@Composable
private fun TvActivity(clients: List<ArrClient>, refresh: Int, picks: dev.arrhub.ui.Picks, first: dev.arrhub.ui.TvFirstRow, onOpen: (ArrClient, MediaItem) -> Unit) {
    // The rows reach past the text on both sides, for the highlight. tvFocusRing: the buttons inside get it too.
    @OptIn(ExperimentalComposeUiApi::class)
    Row(
        Modifier.fillMaxSize().padding(start = TvDims.edge - 18.dp, end = TvDims.edge - 9.dp, top = 10.dp).tvFocusRing()
            .focusProperties { enter = { if (it == androidx.compose.ui.focus.FocusDirection.Down && first.there) first.focus else androidx.compose.ui.focus.FocusRequester.Default } }
            .focusGroup(),
    ) {
        Box(Modifier.width(441.dp).fillMaxHeight()) { androidx.compose.runtime.CompositionLocalProvider(dev.arrhub.ui.LocalTvFirstRow provides first) { QueueScreen(clients, refresh, picks) } }
        Spacer(Modifier.width(27.dp))
        Box(Modifier.weight(1f).fillMaxHeight()) { CalendarScreen(clients, refresh, onOpen) }
    }
}

/** Keeps a page composed but not drawn, not placed and not reachable with the remote. */
@OptIn(ExperimentalComposeUiApi::class)
private val HiddenPage = Modifier
    .focusProperties { enter = { androidx.compose.ui.focus.FocusRequester.Cancel }; canFocus = false }
    .focusGroup()
    .layout { m, c -> m.measure(c); layout(0, 0) {} }
