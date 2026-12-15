package dev.arrhub.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.CircleShape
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
import dev.arrhub.auth.ArrService
import dev.arrhub.auth.CredentialStore
import dev.arrhub.auth.LogoutDialog
import dev.arrhub.auth.ServerConfig
import dev.arrhub.jellyfin.JellyfinConfig

@Composable
fun SettingsScreen(
    store: CredentialStore,
    configs: Map<ArrService, ServerConfig>,
    onBack: () -> Unit,
    onEditServers: () -> Unit,
    onBackup: () -> Unit,
    onNotifications: () -> Unit = {},
    /** Opens Prowlarr's indexer management, once Prowlarr is set up. */
    onProwlarr: () -> Unit = {},
    onLoggedOut: () -> Unit,
    jellyfin: JellyfinConfig? = null,
    onJellyfin: () -> Unit = {},
    /** Opens "Copy from another device" (this device shows a QR code). */
    onCopyHere: () -> Unit = {},
    /** False when Settings is a tab of its own (phone): a plain title, no back arrow. */
    showBack: Boolean = true,
    /** TV: only the list, no title (the top row has it), with an Appearance row that calls [onAppearance]. */
    tvList: Boolean = false,
    onAppearance: () -> Unit = {},
) {
    var confirmLogout by remember { mutableStateOf(false) }
    val all by store.allConfigs.collectAsState(initial = configs)
    Column(Modifier.fillMaxSize()) {
        if (tvList) Unit
        else if (showBack) ScreenHeader("Settings", onBack)
        else AppHeader(leading = { Text("Settings", style = MaterialTheme.typography.headlineSmall) })
        Column(Modifier.weight(1f).readableWidth().verticalScroll(rememberScrollState()).padding(top = 8.dp)) {
            // The mockup's rows: a glyph tile, the name with what it is set to under it, a chevron.
            if (tvList) {
                val look by ThemePrefs.appearance.collectAsState()
                SettingsNavRow(Glyph.Appearance, "Appearance", look.mode.label, onAppearance)
            }
            val libs = ArrService.entries.filter { it.isLibrary && all[it] != null }
            SettingsNavRow(
                Glyph.Servers, "Edit servers",
                when (libs.size) {
                    0 -> "Add Radarr or Sonarr"
                    else -> libs.joinToString(" and ") { it.displayName } + " connected"
                },
                onEditServers, glyphColor = LocalAccent.current,
            )
            // A 401 never deletes the saved sign-in; it only shows here until the user signs in again.
            val rejectedToken by dev.arrhub.jellyfin.JellyfinAuthState.rejectedToken.collectAsState()
            val jellyfinSignedOut = dev.arrhub.jellyfin.JellyfinAuthState.needsSignIn(jellyfin, rejectedToken)
            SettingsNavRow(
                Glyph.Jellyfin, "Jellyfin",
                "Playback and remote · " + when {
                    jellyfin == null -> "Not set up"
                    !jellyfin.isReady -> "Sign in to turn on"
                    jellyfinSignedOut -> "Signed out by Jellyfin"
                    else -> "Signed in"
                },
                onJellyfin, glyphColor = SettingsGlyph.jellyfin(),
                descriptionColor = if (jellyfinSignedOut) MaterialTheme.colorScheme.error else Color.Unspecified,
                trailing = if (jellyfinSignedOut) ({
                    TextButton(onClick = onJellyfin, contentPadding = dev.arrhub.ui.TextButtonPadding) { dev.arrhub.ui.ButtonLabel("Sign in") }
                }) else null,
            )
            ArrService.entries.filter { !it.isLibrary }.forEach { s ->
                val c = all[s]
                SettingsNavRow(
                    Glyph.Indexers, s.displayName,
                    if (c == null) "Optional · Manage your indexers" else prowlarrSummary(c),
                    if (c == null) onEditServers else onProwlarr, glyphColor = SettingsGlyph.prowlarr(),
                )
            }
            val ctx = androidx.compose.ui.platform.LocalContext.current
            val notifyOn = remember {
                val p = dev.arrhub.notify.NotifyPrefs(ctx)
                val kinds = dev.arrhub.notify.NotifyKind.entries
                if (!p.masterEnabled) "Off" else "${kinds.count { p.isOn(it) }} of ${kinds.size} on"
            }
            SettingsNavRow(Glyph.Bell, "Notifications", notifyOn, onNotifications)
            dev.arrhub.auth.CopyBetweenDevicesRow(onCopyHere = onCopyHere)
            SettingsNavRow(Glyph.Backup, "Back up", "Save or restore servers and settings", onBackup)
            dev.arrhub.update.UpdateRow()
            SettingsNavRow(
                Glyph.LogOut, "Log out", "Removes your servers from this " + if (dev.arrhub.tv.LocalIsTv.current) "TV" else "phone",
                { confirmLogout = true }, divider = false,
            )
            if (!tvList) { AppearanceSection(); AboutSection() }
        }
    }
    if (confirmLogout) {
        LogoutDialog(store = store, onDismiss = { confirmLogout = false }, onLoggedOut = { confirmLogout = false; onLoggedOut() })
    }
}

/** Glyph colours for the Jellyfin and Prowlarr rows, darker on the light theme so they keep contrast. */
private object SettingsGlyph {
    @Composable fun light() = MaterialTheme.colorScheme.background.luminance() > 0.5f
    @Composable fun jellyfin() = if (light()) Color(0xFF8A3DB0) else Color(0xFFC08BE6)
    @Composable fun prowlarr() = if (light()) Color(0xFFC2521A) else Color(0xFFFF8A4C)
}

/** "14 indexers · 1 failing", read once when Settings opens. */
@Composable
private fun prowlarrSummary(config: ServerConfig): String {
    val text by androidx.compose.runtime.produceState("Indexers", config) {
        value = runCatching {
            val list = dev.arrhub.api.ProwlarrClient(config).indexers()
            val failing = list.count { it.disabledTill != null }
            "${list.size} indexer${if (list.size == 1) "" else "s"}" + if (failing > 0) " · $failing failing" else ""
        }.getOrDefault("Indexers: add, edit, remove, test and sync")
    }
    return text
}

/** TV settings: the Appearance and About part, shown beside the list. */
@Composable
fun SettingsAppearance() {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) { AppearanceSection(); AboutSection() }
}

/** Theme mode pills and accent colour swatches. Changes apply instantly. */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun AppearanceSection() {
    val a by ThemePrefs.appearance.collectAsState()
    val cs = MaterialTheme.colorScheme
    Column(Modifier.padding(horizontal = 20.dp)) {
        SectionLabel("Appearance", Modifier.padding(top = 16.dp, bottom = 10.dp))
        // One segmented switch so all four modes always fit on a single line.
        SegmentedSwitch(ThemeMode.entries.map { it.label }, ThemeMode.entries.indexOf(a.mode), { ThemePrefs.set(a.copy(mode = ThemeMode.entries[it])) }, fontSize = androidx.compose.ui.unit.TextUnit(14f, androidx.compose.ui.unit.TextUnitType.Sp))
        SectionLabel("Accent colour", Modifier.padding(top = 16.dp, bottom = 4.dp))
        val accents = Accent.entries.filter { it != Accent.DYNAMIC || android.os.Build.VERSION.SDK_INT >= 31 }
        // 30dp swatches in equal columns; the chosen one gets a 2dp ring 3dp out.
        androidx.compose.foundation.layout.Row(Modifier.fillMaxWidth()) {
            accents.forEach { ac ->
                val on = a.accent == ac
                val fill = if (ac == Accent.DYNAMIC) androidx.compose.ui.graphics.Brush.sweepGradient(
                    listOf(Color(0xFFFF7A59), Color(0xFFFFC230), Color(0xFF2ECC8F), Color(0xFF35C5F4), Color(0xFF9B5CF6), Color(0xFFFF7A59)),
                ) else androidx.compose.ui.graphics.SolidColor(ac.seed)
                // The clickable part is a 48dp circle, so the TV focus ring is round like the swatch.
                Box(Modifier.weight(1f).height(48.dp), contentAlignment = Alignment.Center) {
                    Box(
                        Modifier.size(48.dp).clip(CircleShape)
                            .clickable { ThemePrefs.set(a.copy(accent = ac)) }
                            .semantics { contentDescription = ac.label; selected = on },
                        contentAlignment = Alignment.Center,
                    ) {
                        Box(
                            Modifier.size(40.dp).border(2.dp, if (on) cs.onSurface else Color.Transparent, CircleShape),
                            contentAlignment = Alignment.Center,
                        ) { Box(Modifier.size(30.dp).clip(CircleShape).background(fill)) }
                    }
                }
            }
        }
    }
}

@Composable
private fun AboutSection() {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val version = remember {
        runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName }.getOrNull() ?: ""
    }
    // Focusable on TV so the remote can scroll down to it (nothing else below it takes focus).
    Column(Modifier.fillMaxWidth().tvFocusable().padding(horizontal = 20.dp, vertical = 8.dp)) {
        SectionLabel("About", Modifier.padding(top = 16.dp))
        androidx.compose.foundation.layout.Spacer(Modifier.height(6.dp))
        Text(
            "Plundarr is a client for your own self-hosted Radarr, Sonarr and Jellyfin. " +
                "It has no servers or media of its own, and talks only to the servers you add.",
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (version.isNotBlank()) {
            androidx.compose.foundation.layout.Spacer(Modifier.height(6.dp))
            Text("Version $version", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        androidx.compose.foundation.layout.Spacer(Modifier.height(16.dp))
    }
}
