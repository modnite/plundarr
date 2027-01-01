package dev.arrhub.tv.ui

import dev.arrhub.api.collectionTmdbId
import dev.arrhub.api.lookupMovie

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.ui.input.key.key
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.layout.layout
import dev.arrhub.AppGraph
import dev.arrhub.api.ArrClient
import dev.arrhub.api.facts
import dev.arrhub.api.obj
import dev.arrhub.api.str
import kotlinx.coroutines.launch
import dev.arrhub.api.MediaItem
import dev.arrhub.auth.ArrService
import dev.arrhub.auth.CredentialStore
import dev.arrhub.auth.ServerConfig
import dev.arrhub.auth.SetupScreen
import dev.arrhub.jellyfin.rememberJellyfinMatches
import dev.arrhub.tv.PendingSearch
import dev.arrhub.ui.CalendarScreen
import dev.arrhub.ui.Glyph
import dev.arrhub.ui.Load
import dev.arrhub.ui.QueueScreen
import dev.arrhub.ui.SettingsPage
import dev.arrhub.ui.accent
import androidx.compose.material3.Text
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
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
    androidx.compose.runtime.SideEffect { if (current != null) dev.arrhub.Opening.done = true }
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
        current == null -> Unit // the opening screen is still up, see MainActivity.keepOpening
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
    val movies = radarr?.let { c -> rememberLoader(c, last = { c.lastLibrary() }) { c.library() } }
    val shows = sonarr?.let { c -> rememberLoader(c, last = { c.lastLibrary() }) { c.library() } }
    // Libraries follow the queue (a grab, an import or an add), like the phone. The light queue poll
    // behind the phone's Queue badge reports what changed.
    val radarrQueue = radarr?.let { dev.arrhub.ui.rememberQueueSummary(it) }
    val sonarrQueue = sonarr?.let { dev.arrhub.ui.rememberQueueSummary(it) }
    dev.arrhub.ui.RefreshOnQueueChange(ArrService.RADARR, movies)
    dev.arrhub.ui.RefreshOnQueueChange(ArrService.SONARR, shows)
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val moviePlace = remember(radarr) { LibraryPlace(ctx, ArrService.RADARR) }
    val showPlace = remember(sonarr) { LibraryPlace(ctx, ArrService.SONARR) }
    // Search results survive opening a title and switching sections.
    val searchState = remember { TvSearchState() }
    // Picking several titles or downloads: while it is on, the top row holds what can be done with them.
    val queuePicks = remember(clients) { dev.arrhub.ui.Picks() }
    val activity = remember(clients) { dev.arrhub.ui.TvActivityPlace() }
    val picks = when (section) { TvSection.MOVIES -> moviePlace.picks; TvSection.SHOWS -> showPlace.picks; TvSection.ACTIVITY -> queuePicks; TvSection.SEARCH -> searchState.picks; else -> null }
    LaunchedEffect(section) { listOf(moviePlace.picks, showPlace.picks, queuePicks, searchState.picks).forEach { if (it !== picks) { it.stop(); it.comeBack = false } } }

    // Remote search button / "search Plundarr for …" lands on Search.
    val pending by PendingSearch.request.collectAsState()
    val openSettings by dev.arrhub.ui.PendingSettings.open.collectAsState()
    LaunchedEffect(openSettings) {
        if (openSettings) { dev.arrhub.ui.PendingSettings.open.value = false; open = null; settings.show(dev.arrhub.ui.PendingSettings.page, onPage = dev.arrhub.ui.PendingSettings.page != SettingsPage.UPDATES); dev.arrhub.ui.PendingSettings.page = SettingsPage.UPDATES; section = TvSection.SETTINGS }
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
                onQueue = { open = null; section = TvSection.ACTIVITY },
            )
        }
        return
    }

    val inside = moviePlace.collection
    if (inside != null && section == TvSection.MOVIES && radarr is dev.arrhub.api.RadarrClient) {
        val all = (movies?.state as? Load.Ok)?.value.orEmpty()
        val have = remember(all, inside) { all.filter { it.collectionTmdbId == inside }.sortedWith(compareBy({ it.year ?: 9999 }, { it.title.lowercase() })) }
        val scope = androidx.compose.runtime.rememberCoroutineScope()
        val say = dev.arrhub.ui.rememberSay()
        TvCollection(
            radarr, moviePlace.collections[inside], have, have.firstOrNull()?.raw?.obj("collection")?.str("title") ?: "Collection", matches, radarrQueue?.percent.orEmpty(),
            onBack = { libraryFocus = true; moviePlace.collection = null },
            onChanged = { say(it); moviePlace.askAgain++; dev.arrhub.ui.LibraryRefresh.request(ArrService.RADARR) },
        ) { m -> if (m.inLibrary) open = radarr to m else scope.launch { open = radarr to radarr.lookupMovie(m) } }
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
    // The picture of the movie you're in the middle of lies under the menu and moves with the page.
    val lit = (if (section == TvSection.MOVIES) moviePlace else null)?.takeIf { !it.picks.on }
    val art = lit?.hero?.let { it.facts().fanartUrl }
    TvArt(art, ArtFade.LIBRARY, shift = { lit?.list?.let { if (it.firstVisibleItemIndex == 0) it.firstVisibleItemScrollOffset.toFloat() else Float.MAX_VALUE } ?: 0f }) {
    Column(Modifier.fillMaxSize()) {
        if (picks?.on == true) dev.arrhub.ui.TvBulkRow(picks, Modifier.fillMaxWidth().padding(start = TvDims.edge, end = TvDims.edge, top = 24.dp, bottom = 15.dp))
        else TvTopRow(
            sections, section, if (section == TvSection.ACTIVITY && !queuePicks.on && (activity.calendar || !activity.queueEmpty)) activity.names[if (activity.calendar) 1 else 0] else null, queue,
            onSelect = { s -> libraryFocus = false; if (s == TvSection.SETTINGS && section != s) settings.show(SettingsPage.SERVERS); section = s },
        )
        // Without Jellyfin's answer the "Continue watching" row can't be there: say so instead of dropping it silently.
        val problem = dev.arrhub.jellyfin.jellyfinProblem(matches)
        val showing = when (section) { TvSection.MOVIES -> movies; TvSection.SHOWS -> shows; else -> null }
        if (problem != null && showing != null && showing.state !is dev.arrhub.ui.Load.Failed) {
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
                        val client = if (lib == TvSection.MOVIES) radarr else sonarr
                        val list = if (lib == TvSection.MOVIES) movies else shows
                        if (client != null && list != null) TvLibrary(
                            client, list, matches, if (lib == TvSection.MOVIES) moviePlace else showPlace, libraryFocus && active,
                            downloading = (if (lib == TvSection.MOVIES) radarrQueue else sonarrQueue)?.percent.orEmpty(),
                            onSearch = { section = TvSection.SEARCH }, onServers = { settings.show(SettingsPage.SERVERS); section = TvSection.SETTINGS },
                        ) { libraryFocus = true; open = client to it }
                    }
                }
            }
            when (section) {
                TvSection.MOVIES, TvSection.SHOWS -> {}
                TvSection.SEARCH -> TvSearch(clients, searchState, libraryFocus) { c, item -> libraryFocus = true; open = c to item }
                TvSection.ACTIVITY -> TvActivity(remember(clients) { clients.values.toList() }, queuePicks, activity, queue.sumOf { it.second.downloading + it.second.attention }) { c, item -> libraryFocus = false; open = c to item }
                TvSection.SETTINGS -> TvSettings(store, jellyfin, settings, moviePlace.hero ?: (movies ?: shows)?.let { (it.state as? dev.arrhub.ui.Load.Ok)?.value?.maxByOrNull { m -> m.raw.str("added").orEmpty() } }, onLoggedOut = { section = home })
            }
        }
    }
    }
}

/** The menu across the top of every TV page: always the same words, the page you are on in white, the clock at the end. */
@Composable
private fun TvTopRow(sections: List<TvSection>, section: TvSection, /** Where Down goes, if not to what is nearest. */ below: FocusRequester?, queue: List<Pair<Color, dev.arrhub.ui.QueueSummary>>, onSelect: (TvSection) -> Unit) {
    val current = remember { FocusRequester() }
    val quiet = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.76f)
    Row(
        // Each word carries 16dp of its own on both sides, for the highlight.
        Modifier.fillMaxWidth().padding(start = TvDims.edge - 16.dp, end = TvDims.edge, top = 19.dp)
            .focusProperties { @OptIn(ExperimentalComposeUiApi::class) run { enter = { current } } }.focusGroup(),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        sections.forEach { s ->
            val n = if (s == TvSection.ACTIVITY) queue.sumOf { it.second.downloading + it.second.attention } else 0
            TvTab(
                s.label, s == section, { onSelect(s) }, (if (s == section) Modifier.focusRequester(current) else Modifier).focusProperties { if (below != null) down = below }, size = 19.sp, pad = 16.dp, quiet = quiet,
                after = if (n > 0) ({ dev.arrhub.ui.SlimText("$n", 19.sp, FontWeight.SemiBold, dev.arrhub.ui.BadgePink) }) else null,
            )
        }
        Spacer(Modifier.weight(1f))
        dev.arrhub.ui.SlimText(clockNow(), 15.5.sp, FontWeight.Normal, quiet)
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

/** Activity on TV: the queue of every server, or the calendar, under their names; at the right what each can do. */
@Composable
private fun TvActivity(clients: List<ArrClient>, picks: dev.arrhub.ui.Picks, place: dev.arrhub.ui.TvActivityPlace, count: Int, onOpen: (ArrClient, MediaItem) -> Unit) {
    val empty = !place.calendar && place.queueEmpty
    var inside by remember { mutableStateOf(false) }
    val names = place.names
    // The names go when nothing is left, and come back with the calendar: the remote stays on the page.
    LaunchedEffect(empty) { if (inside && empty) repeat(2) { kotlinx.coroutines.delay(60); runCatching { place.focus.requestFocus() } } }
    var wasEmpty by remember { mutableStateOf(false) }
    LaunchedEffect(place.calendar) { if (place.calendar && wasEmpty) repeat(2) { kotlinx.coroutines.delay(60); runCatching { names[1].requestFocus() } }; wasEmpty = false }
    LaunchedEffect(empty) { if (empty) wasEmpty = true }
    Column(Modifier.fillMaxSize().onFocusChanged { inside = it.hasFocus }) {
        if (!empty && !picks.on) Row(
            // Down from the menu lands on the part that is open.
            Modifier.fillMaxWidth().padding(start = TvDims.edge - 14.dp, end = TvDims.edge, top = 10.dp)
                .focusProperties { @OptIn(ExperimentalComposeUiApi::class) run { enter = { if (it == androidx.compose.ui.focus.FocusDirection.Down) names[if (place.calendar) 1 else 0] else FocusRequester.Default } } }.focusGroup(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            listOf(if (count > 0) "Queue $count" else "Queue", "Calendar").forEachIndexed { i, name ->
                TvTab(name, place.calendar == (i == 1), { place.calendar = i == 1 }, Modifier.focusRequester(names[i]).focusProperties { if (!place.calendar && place.queueCount > 0) down = place.focus }, size = 16.5.sp)
            }
            Spacer(Modifier.weight(1f))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (place.calendar) {
                    TvButton("Earlier", { place.start.longValue -= 7 }, icon = dev.arrhub.ui.Glyph.Back, height = 40.dp)
                    dev.arrhub.ui.SlimText(dev.arrhub.ui.weeksFrom(place.start.longValue), 16.sp, FontWeight.Medium, modifier = Modifier.padding(horizontal = 8.dp))
                    TvButton("Later", { place.start.longValue += 7 }, after = dev.arrhub.ui.Glyph.ChevronRight, height = 40.dp)
                } else {
                    TvButton("Refresh", { place.refresh() }, icon = dev.arrhub.ui.Glyph.Refresh, height = 40.dp)
                    if (place.queueCount > 0) dev.arrhub.ui.TvSelectButton(picks) { place.focus.requestFocus() }
                }
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            if (place.calendar) CalendarScreen(clients, place, onOpen) else QueueScreen(clients, place, picks, onOpen)
        }
    }
}

/** Keeps a page composed but not drawn, not placed and not reachable with the remote. */
@OptIn(ExperimentalComposeUiApi::class)
private val HiddenPage = Modifier
    .focusProperties { enter = { androidx.compose.ui.focus.FocusRequester.Cancel }; canFocus = false }
    .focusGroup()
    .layout { m, c -> m.measure(c); layout(0, 0) {} }
