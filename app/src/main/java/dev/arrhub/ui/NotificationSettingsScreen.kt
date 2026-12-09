package dev.arrhub.ui

import android.Manifest
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import dev.arrhub.notify.NotifyKind
import dev.arrhub.notify.NotifyPrefs
import dev.arrhub.notify.Notifier
import kotlinx.coroutines.launch

/** One switch per kind of alert, plus the master switch and Android's permission. */
@Composable
fun NotificationSettingsScreen(jellyfinReady: Boolean, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val prefs = remember { NotifyPrefs(ctx) }
    var tick by remember { mutableIntStateOf(0) }          // bump to re-read prefs after a change
    var allowed by remember { mutableStateOf(Notifier.canPost(ctx)) }
    val scope = rememberCoroutineScope()
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        allowed = granted && Notifier.canPost(ctx)
    }

    Scaffold(topBar = { BackTopBar("Notifications", onBack) }) { padding ->
        @Suppress("UNUSED_EXPRESSION") tick
        Column(Modifier.padding(padding).readableWidth().verticalScroll(rememberScrollState())) {
            if (!allowed) {
                ListItem(
                    headlineContent = { Text("Notifications are blocked for Plundarr", color = MaterialTheme.colorScheme.error) },
                    supportingContent = { Text("Select to allow them") },
                    modifier = Modifier.clickable {
                        if (Build.VERSION.SDK_INT >= 33 && !prefs.askedPermission) {
                            prefs.askedPermission = true
                            permission.launch(Manifest.permission.POST_NOTIFICATIONS)
                        } else {
                            ctx.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, ctx.packageName))
                        }
                    },
                )
                HorizontalDivider()
            }
            ListItem(
                headlineContent = { Text("Notifications") },
                supportingContent = { Text("Checks every 15 minutes in the background, and every minute while Plundarr is open") },
                trailingContent = {
                    dev.arrhub.ui.AppSwitch(checked = prefs.masterEnabled, onCheckedChange = { on ->
                        prefs.masterEnabled = on; tick++
                        Notifier.schedule(ctx)
                        if (on && !allowed && Build.VERSION.SDK_INT >= 33) {
                            prefs.askedPermission = true
                            permission.launch(Manifest.permission.POST_NOTIFICATIONS)
                        }
                    })
                },
            )
            HorizontalDivider()
            NotifyKind.entries.forEach { k ->
                if (k == NotifyKind.UNREACHABLE) {
                    HorizontalDivider()
                    Text(
                        "Server health", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 4.dp),
                    )
                }
                val needsJellyfin = k == NotifyKind.READY_JELLYFIN && !jellyfinReady
                ListItem(
                    headlineContent = { Text(k.title) },
                    supportingContent = { Text(if (needsJellyfin) "Set up Jellyfin in Settings to use this" else k.description) },
                    trailingContent = {
                        dev.arrhub.ui.AppSwitch(
                            checked = prefs.rawOn(k) && !needsJellyfin,
                            enabled = prefs.masterEnabled && !needsJellyfin,
                            onCheckedChange = { prefs.set(k, it); tick++ },
                        )
                    },
                )
            }
            HorizontalDivider()
            Column(Modifier.padding(16.dp)) {
                OutlinedButton(onClick = {
                    Notifier.post(ctx, NotifyKind.IMPORTED, "test", "Plundarr test notification", "If you can read this, notifications work.")
                    scope.launch { Notifier.runCheck(ctx) }
                }, contentPadding = ButtonPadding) { ButtonLabel("Send test") }
                Text(
                    "Android groups these into channels, so you can also change sound and priority per kind in the phone's notification settings.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
        }
    }
}
