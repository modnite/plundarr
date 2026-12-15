package dev.arrhub.ui


import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.consumeWindowInsets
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
    SETTINGS("Settings", dev.arrhub.ui.Glyph.Settings),
}

private enum class Overlay { NONE, EDIT_SERVERS, BACKUP, JELLYFIN_SETUP, JELLYFIN_REMOTE, NOTIFICATIONS, PROWLARR, COPY_HERE, DOWNLOADS }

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
    var jellyfinSetupReturn by rememberSaveable { mutableStateOf(Overlay.NONE) }
    // Optional Prowlarr: no button unless it's set up.
    val prowlarr by store.prowlarr.collectAsState(initial = null)
    // Details pages open over everything (tabs and nav bar included), whichever screen asked.
    val details = remember { DetailsHost() }
    // Offline downloads (phone, Jellyfin user): a header button once something is downloaded, also with no network.
    val offlineUser = dev.arrhub.jellyfin.rememberOfflineUser()
    val downloads = dev.arrhub.jellyfin.rememberOfflineEntries(offlineUser)
    val openDownloads by PendingSettings.downloads.collectAsState()
    androidx.compose.runtime.LaunchedEffect(openDownloads, offlineUser) {
        if (openDownloads && offlineUser != null) { PendingSettings.downloads.value = false; overlay = Overlay.DOWNLOADS }
    }
    // Signed in as another Jellyfin user: the previous user's downloads are theirs, so they are deleted.
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val all by dev.arrhub.jellyfin.Offline.entries.collectAsState()
    androidx.compose.runtime.LaunchedEffect(offlineUser, all.size) {
        val uid = offlineUser ?: return@LaunchedEffect
        all.values.filter { it.info.userId != uid }.forEach { dev.arrhub.jellyfin.Offline.remove(ctx, it.info.itemId) }
    }

    val current = configs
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
        overlay == Overlay.EDIT_SERVERS -> {
            BackHandler { overlay = Overlay.NONE }
            SetupScreen(store = store, onDone = { overlay = Overlay.NONE }, onBack = { overlay = Overlay.NONE })
        }
        overlay == Overlay.COPY_HERE -> {
            BackHandler { overlay = Overlay.NONE }
            SetupScreen(store = store, onDone = { overlay = Overlay.NONE }, onBack = { overlay = Overlay.NONE }, startCopy = true)
        }
        overlay == Overlay.BACKUP -> {
            BackHandler { overlay = Overlay.NONE }
            BackupScreen(store = store, onBack = { overlay = Overlay.NONE })
        }
        overlay == Overlay.JELLYFIN_SETUP -> {
            BackHandler { overlay = jellyfinSetupReturn }
            JellyfinSetupScreen(
                store = AppGraph.jellyfinStore,
                onDone = { overlay = jellyfinSetupReturn },
                onBack = { overlay = jellyfinSetupReturn },
            )
        }
        overlay == Overlay.JELLYFIN_REMOTE && jellyfin?.isReady == true -> {
            BackHandler { overlay = Overlay.NONE }
            JellyfinRemoteScreen(
                config = jellyfin!!,
                onBack = { overlay = Overlay.NONE },
                onEditSetup = { jellyfinSetupReturn = Overlay.JELLYFIN_REMOTE; overlay = Overlay.JELLYFIN_SETUP },
            )
        }
        overlay == Overlay.PROWLARR && prowlarr != null -> {
            BackHandler { overlay = Overlay.NONE }
            ProwlarrScreen(config = prowlarr!!, onBack = { overlay = Overlay.NONE })
        }
        overlay == Overlay.DOWNLOADS && offlineUser != null -> {
            BackHandler { overlay = Overlay.NONE }
            Box(Modifier.fillMaxSize().readableWidth(960.dp)) { dev.arrhub.jellyfin.DownloadsScreen(onBack = { overlay = Overlay.NONE }) }
        }
        overlay == Overlay.NOTIFICATIONS -> {
            BackHandler { overlay = Overlay.NONE }
            NotificationSettingsScreen(jellyfinReady = jellyfin?.isReady == true, onBack = { overlay = Overlay.NONE })
        }
        else -> Box(Modifier.fillMaxSize()) {
            Home(
                configs = current,
                tab = tab,
                onTab = { tab = it },
                onOpenRemote = if (jellyfin?.isReady == true) ({ overlay = Overlay.JELLYFIN_REMOTE }) else null,
                onOpenDownloads = if (downloads.isNotEmpty()) ({ overlay = Overlay.DOWNLOADS }) else null,
                settings = {
                    SettingsScreen(
                        store = store,
                        configs = current,
                        onBack = { tab = Tab.LIBRARY },
                        onEditServers = { overlay = Overlay.EDIT_SERVERS },
                        onBackup = { overlay = Overlay.BACKUP },
                        onCopyHere = { overlay = Overlay.COPY_HERE },
                        onNotifications = { overlay = Overlay.NOTIFICATIONS },
                        onProwlarr = { overlay = Overlay.PROWLARR },
                        jellyfin = jellyfin,
                        onJellyfin = { jellyfinSetupReturn = Overlay.NONE; overlay = Overlay.JELLYFIN_SETUP },
                        onLoggedOut = { overlay = Overlay.NONE; tab = Tab.LIBRARY },
                        showBack = true,
                    )
                },
            )
            DetailsHostOverlay(details)
        }
    }
    }
    }
    }
}

@Composable
private fun Home(
    configs: Map<ArrService, dev.arrhub.auth.ServerConfig>,
    tab: Tab,
    onTab: (Tab) -> Unit,
    onOpenRemote: (() -> Unit)? = null,
    onOpenDownloads: (() -> Unit)? = null,
    settings: @Composable () -> Unit,
) {
    val available = ArrService.entries.filter { it in configs && it != ArrService.PROWLARR }
    var selected by rememberSaveable { mutableStateOf(available.first()) }
    if (selected !in configs) selected = available.first()
    val tabStates = androidx.compose.runtime.saveable.rememberSaveableStateHolder()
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
    // Activity = Queue + Calendar on one screen; which half is open.
    val activityTab = if (tab == Tab.CALENDAR) Tab.CALENDAR else Tab.QUEUE
    val selectedSummary = if (selected == ArrService.RADARR) radarrSummary else sonarrSummary
    val queueCount = queueBadges.sumOf { it.second.downloading + it.second.attention }
    val activityIcon: @Composable () -> Unit = { Icon(ActivityIcon, null) }
    val activityBadge: @Composable () -> Unit = { QueueBadges(queueBadges) }
    val activityLabel = "Queue and calendar" + if (queueCount > 0) ", $queueCount in queue" else ""
    // Voice search from the bar's mic: open Search and add and listen there.
    val startVoice = { dev.arrhub.tv.PendingSearch.request.value = dev.arrhub.tv.SearchRequest.Listen; searching = true }

    if (searching) {
        BackHandler { searching = false }
        androidx.compose.foundation.layout.Column(Modifier.fillMaxSize()) {
            ScreenHeader("Search and add", { searching = false })
            if (available.size > 1) SegmentedSwitch(
                available.map { it.label() }, available.indexOf(selected), { selected = available[it] },
                Modifier.padding(start = 20.dp, end = 20.dp, top = 16.dp).readableWidth(560.dp),
            )
            Box(Modifier.weight(1f).readableWidth(960.dp)) {
                tabStates.SaveableStateProvider("search" + selected.name) {
                    SearchScreen(client, bottomBar = { field ->
                        PhoneBottomBar(
                            field = field, activityIcon = activityIcon, activityDescription = activityLabel, activityBadge = activityBadge,
                            onActivity = { searching = false; onTab(Tab.QUEUE) },
                            onSettings = { searching = false; onTab(Tab.SETTINGS) },
                        )
                    })
                }
            }
        }
        return
    }
    // Back from Activity or Settings goes to the library first, then leaves the app.
    BackHandler(enabled = tab != Tab.LIBRARY) { onTab(Tab.LIBRARY) }

    when (tab) {
        Tab.SETTINGS -> Box(Modifier.fillMaxSize()) { tabStates.SaveableStateProvider("settings") { settings() } }
        Tab.QUEUE, Tab.CALENDAR -> androidx.compose.foundation.layout.Column(Modifier.fillMaxSize()) {
            ScreenHeader("Activity", { onTab(Tab.LIBRARY) }) {
                // Which server's queue and calendar: the same Movies / Shows words, smaller.
                if (available.size > 1) TitleSwitch(available, selected, { selected = it }, size = 17.sp, gap = 12.dp, modifier = Modifier.padding(end = 8.dp))
            }
            val ownCount = selectedSummary?.let { it.downloading + it.attention } ?: 0
            SegmentedSwitch(
                listOf(if (ownCount > 0) "Queue $ownCount" else "Queue", "Calendar"),
                if (activityTab == Tab.QUEUE) 0 else 1,
                { onTab(if (it == 0) Tab.QUEUE else Tab.CALENDAR) },
                Modifier.padding(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 8.dp).readableWidth(560.dp),
            )
            Box(Modifier.weight(1f).fillMaxSize().readableWidth(960.dp)) {
                tabStates.SaveableStateProvider(activityTab.name + selected.name) {
                    if (activityTab == Tab.QUEUE) QueueScreen(
                        client,
                        // The badge counts both servers; say so here when the other one raised it.
                        elsewhere = listOfNotNull(
                            radarrSummary?.takeIf { selected != ArrService.RADARR && it.attention > 0 }
                                ?.let { QueueElsewhere("Movies", it) { selected = ArrService.RADARR } },
                            sonarrSummary?.takeIf { selected != ArrService.SONARR && it.attention > 0 }
                                ?.let { QueueElsewhere("Shows", it) { selected = ArrService.SONARR } },
                        ),
                    ) else CalendarScreen(client)
                }
            }
        }
        Tab.LIBRARY -> androidx.compose.foundation.layout.Column(Modifier.fillMaxSize()) {
            LibraryHeader(
                title = { TitleSwitch(available, selected, { selected = it }) },
                actions = {
                    if (onOpenRemote != null) PlainIconButton(dev.arrhub.ui.Glyph.Remote, "Jellyfin remote", onOpenRemote)
                    if (onOpenDownloads != null) PlainIconButton(dev.arrhub.ui.Glyph.Downloads, "Downloads", onOpenDownloads)
                },
            )
            Box(Modifier.weight(1f).fillMaxSize()) {
                // Keeps each server's saved state (filter, scroll position) while you visit other screens.
                tabStates.SaveableStateProvider(Tab.LIBRARY.name + selected.name) { LibraryScreen(client, library) }
            }
            PhoneBottomBar(
                field = { m -> BarSearchField("", {}, m, onOpen = { searching = true }, onMic = startVoice) },
                activityIcon = activityIcon, activityDescription = activityLabel, activityBadge = activityBadge,
                onActivity = { onTab(Tab.QUEUE) },
                onSettings = { onTab(Tab.SETTINGS) },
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
    /** Set by a download notification tap: open the Downloads page. */
    val downloads = kotlinx.coroutines.flow.MutableStateFlow(false)
}
