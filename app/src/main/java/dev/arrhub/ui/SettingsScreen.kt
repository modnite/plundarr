package dev.arrhub.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Backup
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.SettingsRemote
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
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
    onLoggedOut: () -> Unit,
    jellyfin: JellyfinConfig? = null,
    onJellyfin: () -> Unit = {},
) {
    var confirmLogout by remember { mutableStateOf(false) }
    Scaffold(topBar = { BackTopBar("Settings", onBack) }) { padding ->
        Column(Modifier.padding(padding).verticalScroll(rememberScrollState())) {
            AppearanceSection()
            HorizontalDivider(Modifier.padding(vertical = 8.dp))
            ArrService.entries.forEach { s ->
                val c = configs[s]
                ListItem(
                    leadingContent = { Icon(Icons.Filled.Dns, null, tint = s.accent()) },
                    headlineContent = { Text(s.displayName) },
                    // The API key is never shown here.
                    supportingContent = { Text(c?.baseUrl ?: "Not set up") },
                )
            }
            ListItem(
                modifier = Modifier.clickable(onClick = onJellyfin),
                leadingContent = { Icon(Icons.Filled.SettingsRemote, null) },
                headlineContent = { Text("Jellyfin") },
                supportingContent = {
                    Text(
                        when {
                            jellyfin == null -> "Optional. Tap to control Jellyfin players from this phone"
                            !jellyfin.isReady -> "${jellyfin.baseUrl} · sign in to turn on"
                            else -> jellyfin.baseUrl + (jellyfin.userName?.let { " · $it" } ?: "")
                        }
                    )
                },
            )
            ListItem(
                modifier = Modifier.clickable(onClick = onNotifications),
                leadingContent = { Icon(Icons.Filled.Notifications, null) },
                headlineContent = { Text("Notifications") },
                supportingContent = { Text("Downloads, failures, import problems, server health, Jellyfin ready…") },
            )
            HorizontalDivider()
            ListItem(
                modifier = Modifier.clickable(onClick = onEditServers),
                leadingContent = { Icon(Icons.Filled.Edit, null) },
                headlineContent = { Text("Edit servers") },
                supportingContent = { Text("Change an address, port or API key, or add the other server") },
            )
            ListItem(
                modifier = Modifier.clickable(onClick = onBackup),
                leadingContent = { Icon(Icons.Filled.Backup, null) },
                headlineContent = { Text("Back up servers") },
                supportingContent = { Text("Save server logins (and Jellyfin, if set up) to a file you can restore later") },
            )
            ListItem(
                modifier = Modifier.clickable { confirmLogout = true },
                leadingContent = { Icon(Icons.AutoMirrored.Filled.Logout, null, tint = MaterialTheme.colorScheme.error) },
                headlineContent = { Text("Log out", color = MaterialTheme.colorScheme.error) },
                supportingContent = { Text("Forget all servers and their keys on this phone") },
            )
        }
    }
    if (confirmLogout) {
        LogoutDialog(store = store, onDismiss = { confirmLogout = false }, onLoggedOut = { confirmLogout = false; onLoggedOut() })
    }
}

/** Theme mode pills and accent colour swatches. Changes apply instantly. */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun AppearanceSection() {
    val a by ThemePrefs.appearance.collectAsState()
    val cs = MaterialTheme.colorScheme
    Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
        Text("Appearance", style = MaterialTheme.typography.titleMedium)
        androidx.compose.foundation.layout.Spacer(Modifier.height(12.dp))
        androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            ThemeMode.entries.forEach { m ->
                val on = a.mode == m
                androidx.compose.material3.Surface(
                    onClick = { ThemePrefs.set(a.copy(mode = m)) },
                    shape = CircleShape,
                    color = if (on) cs.primary else cs.surfaceContainerHigh,
                    contentColor = if (on) cs.onPrimary else cs.onSurface,
                ) {
                    Box(Modifier.padding(horizontal = 18.dp, vertical = 10.dp)) { ButtonLabel(m.label) }
                }
            }
        }
        androidx.compose.foundation.layout.Spacer(Modifier.height(16.dp))
        Text("Accent colour", style = MaterialTheme.typography.labelLarge, color = cs.onSurfaceVariant)
        androidx.compose.foundation.layout.Spacer(Modifier.height(10.dp))
        val accents = Accent.entries.filter { it != Accent.DYNAMIC || android.os.Build.VERSION.SDK_INT >= 31 }
        androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            accents.forEach { ac ->
                val on = a.accent == ac
                val fill = if (ac == Accent.DYNAMIC) androidx.compose.ui.graphics.Brush.sweepGradient(
                    listOf(Color(0xFFFF7A59), Color(0xFFFFC230), Color(0xFF2ECC8F), Color(0xFF35C5F4), Color(0xFF9B5CF6), Color(0xFFFF7A59)),
                ) else androidx.compose.ui.graphics.SolidColor(ac.seed)
                Box(
                    Modifier.size(44.dp).clip(CircleShape)
                        .border(if (on) 3.dp else 0.dp, if (on) cs.onSurface else Color.Transparent, CircleShape)
                        .padding(if (on) 5.dp else 0.dp).clip(CircleShape).background(fill)
                        .clickable { ThemePrefs.set(a.copy(accent = ac)) }
                        .semantics { contentDescription = ac.label },
                    contentAlignment = Alignment.Center,
                ) {
                    if (on) Icon(Icons.Filled.Check, null, Modifier.size(20.dp), tint = if (ac.seed.luminance() > 0.45f) Color(0xFF17130A) else Color.White)
                }
            }
        }
    }
}
