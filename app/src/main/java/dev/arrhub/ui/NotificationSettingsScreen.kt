package dev.arrhub.ui

import android.Manifest
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.arrhub.notify.NotifyKind
import dev.arrhub.notify.NotifyPrefs
import dev.arrhub.notify.Notifier
import dev.arrhub.tv.LocalIsTv
import kotlinx.coroutines.launch

/** The three groups of alerts. Every kind keeps its own switch inside its group. */
private val GROUPS = listOf(
    "Downloads" to NotifyKind.entries.filter { it.ordinal <= NotifyKind.NEEDS_ATTENTION.ordinal },
    "New things" to NotifyKind.entries.filter { it.ordinal > NotifyKind.NEEDS_ATTENTION.ordinal && it.ordinal < NotifyKind.UNREACHABLE.ordinal },
    "Servers" to NotifyKind.entries.filter { it.ordinal >= NotifyKind.UNREACHABLE.ordinal },
)

private fun NotifyPrefs.counts(kind: NotifyKind, jellyfinReady: Boolean) = rawOn(kind) && (kind != NotifyKind.READY_JELLYFIN || jellyfinReady)

private fun NotifyPrefs.summary(kinds: List<NotifyKind>, jellyfinReady: Boolean) =
    if (!masterEnabled) "Off" else "${kinds.count { counts(it, jellyfinReady) }} of ${kinds.size} on"

/** Counts the changes made on the page, so the summary beside it on a TV follows. */
private var changes by mutableIntStateOf(0)

/** "9 of 13 on" for the Settings list. */
@Composable
fun notificationSummary(jellyfinReady: Boolean): String {
    val ctx = LocalContext.current
    return remember(jellyfinReady, changes) { NotifyPrefs(ctx).summary(NotifyKind.entries, jellyfinReady) }
}

/** The master switch, then one switch per kind of alert in three groups that open, and Android's permission. */
@Composable
fun NotificationSettingsScreen(jellyfinReady: Boolean, onBack: (() -> Unit)?) {
    val ctx = LocalContext.current
    val prefs = remember { NotifyPrefs(ctx) }
    var tick by remember { mutableIntStateOf(0) }          // bump to re-read prefs after a change
    var allowed by remember { mutableStateOf(Notifier.canPost(ctx)) }
    var open by rememberSaveable { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        allowed = granted && Notifier.canPost(ctx)
    }
    val sendTest: () -> Unit = { scope.launch { Notifier.postTest(ctx); Notifier.runCheck(ctx) } }

    val tv = LocalIsTv.current
    SettingsFrame("Notifications", onBack, actions = { ActionButton("Send test", Glyph.Bell, sendTest) }) {
        @Suppress("UNUSED_EXPRESSION") tick
        if (!allowed) SlimRow(
            "Notifications are blocked", sub = "Tap to allow them for Plundarr", subColor = MaterialTheme.colorScheme.error,
            glyph = Glyph.Warning, glyphColor = MaterialTheme.colorScheme.error, chevron = true,
            onClick = {
                if (Build.VERSION.SDK_INT >= 33 && !prefs.askedPermission) {
                    prefs.askedPermission = true
                    permission.launch(Manifest.permission.POST_NOTIFICATIONS)
                } else {
                    ctx.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, ctx.packageName))
                }
            },
        )
        SlimSwitchRow(
            "All notifications", prefs.masterEnabled, glyph = if (tv) Glyph.Bell else null, height = if (tv) 0.dp else 64.dp, size = 18.sp, sub = prefs.summary(NotifyKind.entries, jellyfinReady),
            onChange = { on ->
                prefs.masterEnabled = on; tick++; changes++
                Notifier.schedule(ctx)
                if (on && !allowed && Build.VERSION.SDK_INT >= 33) {
                    prefs.askedPermission = true
                    permission.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
            },
        )
        // A phone shows every switch; beside the TV's list the groups open one at a time.
        if (!tv) GROUPS.forEach { (name, kinds) ->
            SlimHeading(name, top = 10.dp)
            kinds.forEach { k ->
                val needsJellyfin = k == NotifyKind.READY_JELLYFIN && !jellyfinReady
                SlimSwitchRow(
                    k.title, prefs.rawOn(k) && !needsJellyfin, { prefs.set(k, it); tick++; changes++ }, height = 44.dp, size = 16.5.sp,
                    sub = if (needsJellyfin) "Set up Jellyfin to use this" else null, enabled = prefs.masterEnabled && !needsJellyfin,
                )
            }
        } else GROUPS.forEachIndexed { g, (name, kinds) ->
            val expanded = open == g
            if (g > 0) HorizontalDivider(thickness = 1.dp, color = MaterialTheme.colorScheme.outlineVariant)
            SlimRow(
                name, { open = if (expanded) -1 else g }, sub = prefs.summary(kinds, jellyfinReady), divider = false,
                trailing = { Icon(if (expanded) Glyph.ChevronUp else Glyph.ChevronDown, if (expanded) "Close" else "Open", Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant) },
            )
            if (expanded) Column(Modifier.padding(start = 16.dp, bottom = 8.dp)) {
                kinds.forEach { k ->
                    val needsJellyfin = k == NotifyKind.READY_JELLYFIN && !jellyfinReady
                    SlimSwitchRow(
                        k.title, prefs.rawOn(k) && !needsJellyfin, { prefs.set(k, it); tick++; changes++ }, height = 48.dp,
                        sub = if (needsJellyfin) "Set up Jellyfin to use this" else null,
                        enabled = prefs.masterEnabled && !needsJellyfin, divider = k != kinds.last(),
                    )
                }
            }
        }
        // Beside the TV's list there is no title bar to hold it.
        if (tv) {
            HorizontalDivider(thickness = 1.dp, color = MaterialTheme.colorScheme.outlineVariant)
            SlimRow("Send test", sendTest, divider = false)
        }
    }
}
