package dev.arrhub.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SettingsRemote
import androidx.compose.material.icons.filled.Tv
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
    LIBRARY("Library", Icons.Filled.Movie),
    SEARCH("Add", Icons.Filled.Search),
    QUEUE("Queue", Icons.Filled.Download),
    CALENDAR("Calendar", Icons.Filled.CalendarMonth),
}

private enum class Overlay { NONE, SETTINGS, EDIT_SERVERS, BACKUP, JELLYFIN_SETUP, JELLYFIN_REMOTE, NOTIFICATIONS, PROWLARR }

/** Decides between first-run setup and the main app, based on what's saved in the credential store. */
@Composable
fun AppRoot(store: CredentialStore) {
    val configs by store.configs.collectAsState(initial = null)
    var overlay by rememberSaveable { mutableStateOf(Overlay.NONE) }
    val openSettings by PendingSettings.open.collectAsState()
    androidx.compose.runtime.LaunchedEffect(openSettings) { if (openSettings) { PendingSettings.open.value = false; overlay = Overlay.SETTINGS } }
    // Optional Jellyfin remote: null (or no token) means the feature is off and hidden.
    val jellyfin by AppGraph.jellyfinStore.config.collectAsState(initial = null)
    var jellyfinSetupReturn by rememberSaveable { mutableStateOf(Overlay.SETTINGS) }
    // Optional Prowlarr: no button unless it's set up.
    val prowlarr by store.prowlarr.collectAsState(initial = null)

    val current = configs
    when {
        current == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        current.isEmpty() -> SetupScreen(store = store, onDone = { overlay = Overlay.NONE })
        overlay == Overlay.EDIT_SERVERS -> {
            BackHandler { overlay = Overlay.SETTINGS }
            SetupScreen(store = store, onDone = { overlay = Overlay.NONE }, onBack = { overlay = Overlay.SETTINGS })
        }
        overlay == Overlay.BACKUP -> {
            BackHandler { overlay = Overlay.SETTINGS }
            BackupScreen(store = store, onBack = { overlay = Overlay.SETTINGS })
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
            BackHandler { overlay = Overlay.SETTINGS }
            ProwlarrScreen(config = prowlarr!!, onBack = { overlay = Overlay.SETTINGS })
        }
        overlay == Overlay.NOTIFICATIONS -> {
            BackHandler { overlay = Overlay.SETTINGS }
            NotificationSettingsScreen(jellyfinReady = jellyfin?.isReady == true, onBack = { overlay = Overlay.SETTINGS })
        }
        overlay == Overlay.SETTINGS -> {
            BackHandler { overlay = Overlay.NONE }
            SettingsScreen(
                store = store,
                configs = current,
                onBack = { overlay = Overlay.NONE },
                onEditServers = { overlay = Overlay.EDIT_SERVERS },
                onBackup = { overlay = Overlay.BACKUP },
                onNotifications = { overlay = Overlay.NOTIFICATIONS },
                onProwlarr = { overlay = Overlay.PROWLARR },
                jellyfin = jellyfin,
                onJellyfin = { jellyfinSetupReturn = Overlay.SETTINGS; overlay = Overlay.JELLYFIN_SETUP },
                onLoggedOut = { overlay = Overlay.NONE },
            )
        }
        else -> Home(
            configs = current,
            onOpenSettings = { overlay = Overlay.SETTINGS },
            onOpenRemote = if (jellyfin?.isReady == true) ({ overlay = Overlay.JELLYFIN_REMOTE }) else null,
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Home(
    configs: Map<ArrService, dev.arrhub.auth.ServerConfig>,
    onOpenSettings: () -> Unit,
    onOpenRemote: (() -> Unit)? = null,
) {
    val available = ArrService.entries.filter { it in configs }
    var selected by rememberSaveable { mutableStateOf(available.first()) }
    if (selected !in configs) selected = available.first()
    var tab by rememberSaveable { mutableStateOf(Tab.LIBRARY) }
    val tabStates = androidx.compose.runtime.saveable.rememberSaveableStateHolder()
    // TV remote search button or a voice "search Plundarr for …" opens the Add tab, which then handles it.
    val pendingSearch by dev.arrhub.tv.PendingSearch.request.collectAsState()
    androidx.compose.runtime.LaunchedEffect(pendingSearch) { if (pendingSearch != null) tab = Tab.SEARCH }

    val config = configs.getValue(selected)
    val client = remember(config) { ArrClient.forConfig(config) }
    // One background summary per configured server, so both counts show whichever is selected.
    val radarrCfg = configs[ArrService.RADARR]
    val sonarrCfg = configs[ArrService.SONARR]
    val radarrSummary = radarrCfg?.let { c -> rememberQueueSummary(remember(c) { ArrClient.forConfig(c) }) }
    val sonarrSummary = sonarrCfg?.let { c -> rememberQueueSummary(remember(c) { ArrClient.forConfig(c) }) }
    NotificationsWhileOpen()
    val queueBadges = listOfNotNull(
        radarrSummary?.let { ArrService.RADARR.accent() to it },
        sonarrSummary?.let { ArrService.SONARR.accent() to it },
    )

    Scaffold(
        topBar = {
            AppHeader(
                leading = {
                    if (available.size > 1) {
                        ServiceSwitcher(available, selected, { selected = it })
                    } else {
                        Text(
                            selected.displayName,
                            style = androidx.compose.material3.MaterialTheme.typography.titleLarge,
                            modifier = Modifier.padding(start = 4.dp),
                        )
                    }
                },
                actions = {
                    if (onOpenRemote != null) HeaderIconButton(Icons.Filled.SettingsRemote, "Jellyfin remote", onOpenRemote)
                    HeaderIconButton(Icons.Filled.Settings, "Settings", onOpenSettings)
                },
            )
        },
        bottomBar = {
            FloatingNavBar(
                items = Tab.entries.map { t ->
                    val icon = if (t == Tab.LIBRARY && selected == ArrService.SONARR) Icons.Filled.Tv else t.icon
                    NavItem(t.title) { _ ->
                        if (t == Tab.QUEUE) QueueTabIcon(icon, queueBadges)
                        else Icon(icon, contentDescription = null)
                    }
                },
                selected = tab.ordinal,
                onSelect = { tab = Tab.entries[it] },
            )
        },
    ) { padding ->
        Box(Modifier.padding(padding).fillMaxSize()) {
            // Keeps each tab's saved state (search text, scroll position) while you visit other tabs.
            tabStates.SaveableStateProvider(tab.name + selected.name) {
                // The poster grid uses the whole width; lists keep a readable width on DeX and tablets.
                Box(if (tab == Tab.LIBRARY) Modifier.fillMaxSize() else Modifier.fillMaxSize().readableWidth(960.dp)) {
                when (tab) {
                    Tab.LIBRARY -> LibraryScreen(client)
                    Tab.SEARCH -> SearchScreen(client)
                    Tab.QUEUE -> QueueScreen(client)
                    Tab.CALENDAR -> CalendarScreen(client)
                }
                }
            }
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
}
