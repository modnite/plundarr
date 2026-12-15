package dev.arrhub.ui

import android.Manifest
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import dev.arrhub.ui.OutlinedButton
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

    // The mockup's list: one line per kind with its switch, hairlines between, "Server health" as a label.
    Column(Modifier.fillMaxSize()) {
        BackTopBar("Notifications", onBack)
        @Suppress("UNUSED_EXPRESSION") tick
        Column(Modifier.weight(1f).readableWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(top = 8.dp, bottom = 24.dp)) {
            if (!allowed) {
                SwitchRow(
                    "Notifications are blocked", "Tap to allow them for Plundarr", titleColor = MaterialTheme.colorScheme.error,
                    onClick = {
                        if (Build.VERSION.SDK_INT >= 33 && !prefs.askedPermission) {
                            prefs.askedPermission = true
                            permission.launch(Manifest.permission.POST_NOTIFICATIONS)
                        } else {
                            ctx.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, ctx.packageName))
                        }
                    },
                )
            }
            SwitchRow("All notifications", "Checked every 15 minutes, and every minute while Plundarr is open", checked = prefs.masterEnabled, onChange = { on ->
                prefs.masterEnabled = on; tick++
                Notifier.schedule(ctx)
                if (on && !allowed && Build.VERSION.SDK_INT >= 33) {
                    prefs.askedPermission = true
                    permission.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
            })
            NotifyKind.entries.forEach { k ->
                if (k == NotifyKind.UNREACHABLE) SectionLabel("Server health", Modifier.padding(top = 20.dp, bottom = 2.dp))
                val needsJellyfin = k == NotifyKind.READY_JELLYFIN && !jellyfinReady
                SwitchRow(
                    k.title, if (needsJellyfin) "Set up Jellyfin in Settings to use this" else null,
                    checked = prefs.rawOn(k) && !needsJellyfin,
                    enabled = prefs.masterEnabled && !needsJellyfin,
                    onChange = { prefs.set(k, it); tick++ },
                    divider = k != NotifyKind.entries.last() && NotifyKind.entries.getOrNull(NotifyKind.entries.indexOf(k) + 1) != NotifyKind.UNREACHABLE,
                )
            }
            OutlinedButton(
                onClick = {
                    Notifier.post(ctx, NotifyKind.IMPORTED, "test", "Plundarr test notification", "If you can read this, notifications work.")
                    scope.launch { Notifier.runCheck(ctx) }
                },
                modifier = Modifier.fillMaxWidth().padding(top = 32.dp).height(48.dp), contentPadding = ButtonPadding,
            ) { ButtonLabel("Send test") }
        }
    }
}

/** One line with a switch at the end (or a tap action), and a hairline under it. */
@Composable
private fun SwitchRow(
    title: String,
    detail: String? = null,
    checked: Boolean? = null,
    enabled: Boolean = true,
    onChange: (Boolean) -> Unit = {},
    onClick: (() -> Unit)? = null,
    titleColor: androidx.compose.ui.graphics.Color = androidx.compose.ui.graphics.Color.Unspecified,
    divider: Boolean = true,
) {
    Column {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 47.dp)
                .let { m -> if (onClick != null) m.clickable(onClick = onClick) else if (checked != null && enabled) m.clickable { onChange(!checked) } else m }
                .padding(vertical = if (detail != null) 8.dp else 0.dp),
            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(title, style = MaterialTheme.typography.bodyLarge.copy(fontSize = 16.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Medium), color = if (enabled) titleColor else MaterialTheme.colorScheme.onSurfaceVariant)
                if (detail != null) Text(detail, style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (checked != null) dev.arrhub.ui.AppSwitch(checked = checked, enabled = enabled, onCheckedChange = onChange)
        }
        if (divider) HorizontalDivider(thickness = 1.dp, color = MaterialTheme.colorScheme.outlineVariant)
    }
}
