package dev.arrhub.ui


import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.DownloadForOffline
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.VideoLibrary
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SettingsRemote
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.repeatOnLifecycle
import androidx.compose.ui.graphics.vector.ImageVector
import dev.arrhub.api.facts
import dev.arrhub.api.ArrClient
import dev.arrhub.auth.ArrService
import dev.arrhub.auth.CredentialStore
import dev.arrhub.auth.BackupScreen
import dev.arrhub.auth.SetupScreen
import dev.arrhub.AppGraph
import dev.arrhub.jellyfin.JellyfinRemoteScreen
import dev.arrhub.jellyfin.JellyfinSetupScreen

enum class Tab(val title: String, val icon: ImageVector) {
    LIBRARY("Library", dev.arrhub.ui.Glyph.Jellyfin),
    QUEUE("Queue", dev.arrhub.ui.Glyph.Downloads),
    CALENDAR("Calendar", dev.arrhub.ui.Glyph.Calendar),
    DOWNLOADS("Downloads", dev.arrhub.ui.Glyph.Downloads),
    SETTINGS("Settings", dev.arrhub.ui.Glyph.Settings),
}

private enum class Overlay { NONE, JELLYFIN_SETUP, JELLYFIN_REMOTE }

/** Decides between first-run setup and the main app, based on what's saved in the credential store. */
@Composable
fun AppRoot(store: CredentialStore) {
    val configs by store.configs.collectAsState(initial = null)
    var overlay by rememberSaveable { mutableStateOf(Overlay.NONE) }
    var tab by rememberSaveable { mutableStateOf(Tab.LIBRARY) }
    val openSettings by PendingSettings.open.collectAsState()
    androidx.compose.runtime.LaunchedEffect(openSettings) { if (openSettings) { PendingSettings.open.value = false; overlay = Overlay.NONE; tab = Tab.SETTINGS } }
    // Optional Jellyfin remote: null (or no token) means the feature is off and hidden.
    val jellyfin by AppGraph.jellyfinStore.config.collectAsState(initial = null)
    // Details pages open over everything (tabs and nav bar included), whichever screen asked.
    val details = remember { DetailsHost() }
    // Offline downloads (phone, Jellyfin user): a tab in Activity, which also works with no network.
    val offlineUser = dev.arrhub.jellyfin.rememberOfflineUser()
    val openDownloads by PendingSettings.downloads.collectAsState()
    androidx.compose.runtime.LaunchedEffect(openDownloads, offlineUser) {
        if (openDownloads && offlineUser != null) { PendingSettings.downloads.value = false; overlay = Overlay.NONE; tab = Tab.DOWNLOADS }
    }
    // Signed in as another Jellyfin user: the previous user's downloads are theirs, so they are deleted.
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val all by dev.arrhub.jellyfin.Offline.entries.collectAsState()
    androidx.compose.runtime.LaunchedEffect(offlineUser, all.size) {
        val uid = offlineUser ?: return@LaunchedEffect
        all.values.filter { it.info.userId != uid }.forEach { dev.arrhub.jellyfin.Offline.remove(ctx, it.info.itemId) }
    }

    val current = configs
    val homeState = androidx.compose.runtime.saveable.rememberSaveableStateHolder()
    // Same accent tint as the TV app (tvTinted): backgrounds about 9%, panels about 13%, so the accent colours
    // the whole screen. Flat colours only, no extra drawing work. Light themes are left as they are.
    val base = androidx.compose.material3.MaterialTheme.colorScheme
    val tinted = remember(base) { dev.arrhub.tv.ui.tvTinted(base) }
    androidx.compose.material3.MaterialTheme(colorScheme = tinted) {
    // The one full-screen background fill (the window's own is off, see MainActivity); screens on top keep theirs
    // transparent where they can.
    androidx.compose.material3.Surface(Modifier.fillMaxSize(), color = tinted.background, contentColor = tinted.onBackground) {
    androidx.compose.runtime.CompositionLocalProvider(LocalDetailsHost provides details) {
    when {
        current == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        current.isEmpty() -> SetupScreen(store = store, onDone = { overlay = Overlay.NONE })
        // From the remote. Everything else about servers is inside Settings.
        overlay == Overlay.JELLYFIN_SETUP -> {
            val back = { overlay = Overlay.JELLYFIN_REMOTE }
            BackHandler { back() }
            JellyfinSetupScreen(store = AppGraph.jellyfinStore, onDone = back, onBack = back)
        }
        overlay == Overlay.JELLYFIN_REMOTE && jellyfin?.isReady == true -> {
            BackHandler { overlay = Overlay.NONE }
            JellyfinRemoteScreen(
                config = jellyfin!!,
                onBack = { overlay = Overlay.NONE },
                onEditSetup = { overlay = Overlay.JELLYFIN_SETUP },
            )
        }
        // Coming back from the remote lands on the same tab, View and scroll position.
        else -> homeState.SaveableStateProvider("home") { Box(Modifier.fillMaxSize()) {
            Home(
                configs = current,
                tab = tab,
                onTab = { tab = it },
                onOpenRemote = if (jellyfin?.isReady == true) ({ overlay = Overlay.JELLYFIN_REMOTE }) else null,
                offline = offlineUser != null,
                settings = { sample ->
                    SettingsScreen(
                        sample = sample,
                        store = store, configs = current, jellyfin = jellyfin,
                        onBack = { tab = Tab.LIBRARY }, onLoggedOut = { homeState.removeState("home"); overlay = Overlay.NONE; tab = Tab.LIBRARY },
                    )
                },
                details = details,
            )
        } }
    }
    // Once for each sign-in the server turned away; after that it stays under Settings, Servers.
    val rejected = rememberSignedOut(jellyfin)
    var told by rememberSaveable { mutableStateOf<Int?>(null) }
    if (rejected && current?.isNotEmpty() == true && overlay == Overlay.NONE && told != jellyfin?.token.hashCode()) AppSheet(
        { told = jellyfin?.token.hashCode() }, "Jellyfin signed you out",
        foot = { sheet ->
            MainButton("Sign in", { sheet.close { PendingSettings.jellyfin.value = true; tab = Tab.SETTINGS } }, icon = Glyph.People)
            SideButton("Later", { sheet.close {} })
        },
    ) { Prose("Sign in again to keep watching. Everything else still works.") }
    }
    }
    }
}

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun Home(
    configs: Map<ArrService, dev.arrhub.auth.ServerConfig>,
    tab: Tab,
    onTab: (Tab) -> Unit,
    onOpenRemote: (() -> Unit)? = null,
    /** This device can keep downloads (a phone signed in to Jellyfin as a user): Activity gets its Downloads tab. */
    offline: Boolean = false,
    settings: @Composable (sample: dev.arrhub.api.MediaItem?) -> Unit,
    details: DetailsHost,
) {
    val available = ArrService.entries.filter { it in configs && it != ArrService.PROWLARR }
    var selected by rememberSaveable { mutableStateOf(available.first()) }
    if (selected !in configs) selected = available.first()
    val tabStates = androidx.compose.runtime.saveable.rememberSaveableStateHolder()
    val openQueue by PendingSettings.queue.collectAsState()
    androidx.compose.runtime.LaunchedEffect(openQueue) { if (openQueue) { PendingSettings.queue.value = false; onTab(Tab.QUEUE) } }
    // Search and add opens over the tabs; the TV remote's search button or a voice "search Plundarr for …" opens it too.
    var searching by rememberSaveable { mutableStateOf(false) }
    val pendingSearch by dev.arrhub.tv.PendingSearch.request.collectAsState()
    androidx.compose.runtime.LaunchedEffect(pendingSearch) { if (pendingSearch != null) searching = true }

    // One client and library per server, loaded once and shared by Home and Library.
    val clients = remember(configs) { available.associateWith { ArrClient.forConfig(configs.getValue(it)) } }
    val radarrClient = clients[ArrService.RADARR]
    val sonarrClient = clients[ArrService.SONARR]
    val radarrLib = radarrClient?.let { c -> rememberLoader(c) { c.library() } }
    val sonarrLib = sonarrClient?.let { c -> rememberLoader(c) { c.library() } }
    val client = clients.getValue(selected)
    val library = (if (selected == ArrService.RADARR) radarrLib else sonarrLib)!!
    // One background summary per configured server, so both counts show whichever is selected.
    val radarrSummary = radarrClient?.let { rememberQueueSummary(it) }
    val sonarrSummary = sonarrClient?.let { rememberQueueSummary(it) }
    // Libraries follow the queue: a grab, an import or an add shows without pulling to refresh.
    RefreshOnQueueChange(ArrService.RADARR, radarrLib)
    RefreshOnQueueChange(ArrService.SONARR, sonarrLib)
    NotificationsWhileOpen()
    val queueBadges = listOfNotNull(
        radarrSummary?.let { ArrService.RADARR.accent() to it },
        sonarrSummary?.let { ArrService.SONARR.accent() to it },
    )
    // Activity = the queue, the calendar and the downloads on one screen; which one is open.
    val activityTabs = listOfNotNull(Tab.QUEUE, Tab.CALENDAR, Tab.DOWNLOADS.takeIf { offline })
    val activityTab = tab.takeIf { it in activityTabs } ?: Tab.QUEUE
    val clientList = remember(clients) { clients.values.toList() }
    val queueCount = queueBadges.sumOf { it.second.downloading + it.second.attention }
    val activityLabel = "Activity" + if (queueCount > 0) ", $queueCount in queue" else ""
    // Back from Search, Activity or Settings goes to the library first, then leaves the app.
    BackHandler(enabled = searching || tab != Tab.LIBRARY) { searching = false; onTab(Tab.LIBRARY) }
    fun go(t: Tab) { details.current?.onDismiss?.invoke(); searching = false; onTab(t) }
    // The bar makes way for the keyboard.
    val typing = androidx.compose.foundation.layout.WindowInsets.isImeVisible
    // And for the bar with what can be done to the picked things (BulkBar), on whichever page that is.
    val bulkBars = remember { androidx.compose.runtime.mutableIntStateOf(0) }
    val pages = remember { androidx.compose.runtime.mutableIntStateOf(0) }
    // A movie's page has the screen to itself; a show's keeps the bar.
    val barShown = !typing && bulkBars.intValue == 0 && pages.intValue == 0 && details.current.let { it == null || it.client.service == ArrService.SONARR && it.item.inLibrary }

    val under = androidx.compose.foundation.layout.WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val navSpace = if (barShown) PhoneBarHeight - 6.dp + under else if (bulkBars.intValue > 0) 176.dp + under else if (typing) 0.dp else under
    // Pages opened inside Settings and Activity hide what is above them; a tap on their place in the bar goes back to its start.
    var again by remember { androidx.compose.runtime.mutableIntStateOf(0) }

    androidx.compose.runtime.CompositionLocalProvider(LocalBulkBars provides bulkBars, LocalNavSpace provides navSpace, LocalPages provides pages) {
    Box(Modifier.fillMaxSize()) {
    Box(Modifier.fillMaxSize().consumeWindowInsets(androidx.compose.foundation.layout.WindowInsets.navigationBars)) {
    if (searching) tabStates.SaveableStateProvider("search") { SearchScreen(clientList) { c -> ((if (c === radarrClient) radarrLib else sonarrLib)?.state as? Load.Ok)?.value } }
    else when (tab) {
        Tab.SETTINGS -> androidx.compose.runtime.key(again) { tabStates.SaveableStateProvider("settings$again") { settings(remember(library.state) { (library.state as? Load.Ok)?.value?.firstOrNull { it.facts().fanartUrl != null } }) } }
        Tab.QUEUE, Tab.CALENDAR, Tab.DOWNLOADS -> androidx.compose.foundation.layout.Column(Modifier.fillMaxSize()) {
            // While picking, the page's own header says how many instead.
            if (bulkBars.intValue == 0) ScreenHeader("Activity", null) {
                if (onOpenRemote != null) ActionButton("TV remote", Glyph.Remote, onOpenRemote)
            }
            if (bulkBars.intValue == 0) TextTabs(
                activityTabs.map { if (it == Tab.QUEUE && queueCount > 0) "Queue $queueCount" else it.title },
                activityTabs.indexOf(activityTab), { onTab(activityTabs[it]) },
                Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 8.dp),
            )
            Box(Modifier.weight(1f).fillMaxSize().readableWidth(960.dp)) {
                tabStates.SaveableStateProvider(activityTab.name) {
                    when (activityTab) {
                        Tab.CALENDAR -> CalendarScreen(clientList)
                        Tab.DOWNLOADS -> dev.arrhub.jellyfin.DownloadsScreen()
                        else -> QueueScreen(clientList)
                    }
                }
            }
        }
        // Keeps each server's saved state (what is shown, scroll position) while you visit other screens.
        Tab.LIBRARY -> tabStates.SaveableStateProvider(Tab.LIBRARY.name + selected.name) {
            LibraryScreen(
                client, library,
                onOpenRemote = onOpenRemote,
                onOpenDownloads = if (offline) ({ onTab(Tab.DOWNLOADS) }) else null,
                onSearch = { searching = true },
                downloading = (if (selected == ArrService.RADARR) radarrSummary else sonarrSummary)?.percent.orEmpty(),
            )
        }
    }
    }
    DetailsHostOverlay(details)
    if (barShown) PhoneBottomBar(
        available.map { s -> BarItem(s.label(), if (s == ArrService.RADARR) Glyph.Film else Glyph.Tv) { selected = s; go(Tab.LIBRARY) } } + listOf(
            BarItem("Activity", ActivityIcon, activityLabel, { QueueBadges(queueBadges) }) { go(Tab.QUEUE) },
            BarItem("Search", Glyph.Search, "Search and add") { details.current?.onDismiss?.invoke(); searching = true },
            BarItem("Settings", Glyph.Settings) { if (tab == Tab.SETTINGS && !searching) again++; go(Tab.SETTINGS) },
        ),
        selected = if (searching) available.size + 1 else when (tab) { Tab.LIBRARY -> available.indexOf(selected); Tab.SETTINGS -> available.size + 2; else -> available.size },
        modifier = Modifier.align(Alignment.BottomCenter),
    )
    }
    }
}

@Composable
fun BackTopBar(title: String, onBack: () -> Unit) = BackHeader(title, onBack)

/** Asks once for Android 13's notification permission, and checks for new alerts every minute while the app is open. */
@Composable
private fun NotificationsWhileOpen() {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    val prefs = remember { dev.arrhub.notify.NotifyPrefs(ctx) }
    val permission = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission(),
    ) { }
    androidx.compose.runtime.LaunchedEffect(Unit) {
        if (android.os.Build.VERSION.SDK_INT >= 33 && prefs.masterEnabled && !prefs.askedPermission &&
            !dev.arrhub.notify.Notifier.canPost(ctx)
        ) {
            prefs.askedPermission = true
            permission.launch(android.Manifest.permission.POST_NOTIFICATIONS)
        }
        lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.RESUMED) {
            while (true) {
                runCatching { dev.arrhub.notify.Notifier.runCheck(ctx) }
                kotlinx.coroutines.delay(60_000)
            }
        }
    }
}

/** Set by a notification tap that should land in Settings (e.g. "Plundarr X is out"). */
object PendingSettings {
    val open = kotlinx.coroutines.flow.MutableStateFlow(false)
    /** Which page [open] goes to on a TV. */
    var page = SettingsPage.UPDATES
    /** Set by a download notification tap: open the Downloads page. */
    val downloads = kotlinx.coroutines.flow.MutableStateFlow(false)
    /** Set by "See the download" on a title's page: open the queue. */
    val queue = kotlinx.coroutines.flow.MutableStateFlow(false)
    /** Set by "Jellyfin signed you out": open its page in Settings. */
    val jellyfin = kotlinx.coroutines.flow.MutableStateFlow(false)
}
