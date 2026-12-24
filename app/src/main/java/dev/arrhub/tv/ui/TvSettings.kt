package dev.arrhub.tv.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.statusBars
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.arrhub.auth.ArrStatusClient
import dev.arrhub.auth.CredentialStore
import dev.arrhub.auth.LogoutDialog
import dev.arrhub.jellyfin.JellyfinConfig
import dev.arrhub.tv.tvFocusRing
import dev.arrhub.ui.LocalAccent
import dev.arrhub.ui.SettingsPage
import dev.arrhub.ui.SettingsPageView
import dev.arrhub.ui.SlimText
import dev.arrhub.ui.ThemePrefs
import dev.arrhub.ui.notificationSummary
import dev.arrhub.ui.rememberSignedOut
import dev.arrhub.ui.tvRowTap
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope

private val LIST = listOf(
    SettingsPage.SERVERS to "Servers", SettingsPage.PLAYBACK to "Playback", SettingsPage.NOTIFICATIONS to "Notifications",
    SettingsPage.APPEARANCE to "Appearance", SettingsPage.COPY to "Copy and back up", SettingsPage.UPDATES to "Updates",
)

/** Where you are in Settings: the row chosen in the list, and the pages opened from its page. */
class TvSettingsPlace {
    var root by mutableStateOf(SettingsPage.SERVERS)
    var stack by mutableStateOf(emptyList<SettingsPage>())
    /** Straight to a page, e.g. the Jellyfin sign-in from a title. */
    fun show(root: SettingsPage, page: SettingsPage? = null) { this.root = root; stack = listOfNotNull(page) }
}

/** Settings on a TV: the list on the left, the chosen page beside it. Pages opened from a page replace it; Back returns. */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun TvSettings(store: CredentialStore, jellyfin: JellyfinConfig?, place: TvSettingsPlace, onLoggedOut: () -> Unit) {
    val updates = dev.arrhub.update.rememberUpdates()
    val appearance by ThemePrefs.appearance.collectAsState()
    var confirmLogout by remember { mutableStateOf(false) }
    val selectedRow = remember { FocusRequester() }
    val pane = remember { FocusRequester() }
    var paneFocused by remember { mutableStateOf(false) }
    var swaps by remember { mutableIntStateOf(0) }
    androidx.activity.compose.BackHandler(enabled = place.stack.isNotEmpty()) { place.stack = place.stack.dropLast(1) }

    // tvFocusRing: Material buttons and fields on the pages get the TV focus ring too.
    Row(Modifier.fillMaxSize().padding(start = 34.dp, end = TvDims.edge - 4.dp).tvFocusRing()
        // Down from the menu always lands on the list, never on the page beside it.
        .focusProperties { enter = { if (it == androidx.compose.ui.focus.FocusDirection.Down) selectedRow else FocusRequester.Default } }.focusGroup()) {
        Column(
            Modifier.width(294.dp).fillMaxHeight().focusProperties { enter = { selectedRow } }.focusGroup()
                .verticalScroll(rememberScrollState()).padding(top = 22.dp, bottom = 27.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            LIST.forEach { (page, label) ->
                val on = place.root == page
                val value = when (page) {
                    SettingsPage.SERVERS -> connectedText(store, jellyfin)
                    SettingsPage.NOTIFICATIONS -> notificationSummary(jellyfin?.isReady == true)
                    SettingsPage.APPEARANCE -> appearance.mode.label
                    SettingsPage.UPDATES -> if (updates.available) "New version" else updates.installed
                    else -> null
                }
                ListRow(label, value, on, if (on) Modifier.focusRequester(selectedRow) else Modifier, accent = page == SettingsPage.UPDATES && updates.available,
                    // The page follows the remote down the list; OK steps into it.
                    onFocused = { if (place.root != page) { kotlinx.coroutines.delay(140); place.show(page) } }) { place.show(page); runCatching { pane.requestFocus() } }
            }
            ListRow("Log out", null, false) { confirmLogout = true }
        }
        Spacer(Modifier.width(40.dp))
        val page = place.stack.lastOrNull() ?: place.root
        Box(Modifier.weight(1f).fillMaxHeight().padding(top = 18.dp).consumeWindowInsets(WindowInsets.statusBars).onFocusChanged { paneFocused = it.hasFocus }.focusRequester(pane).focusGroup()) {
            androidx.compose.runtime.key(page, place.stack.size) {
                CompositionLocalProvider(dev.arrhub.tv.LocalPaneRefocus provides { swaps++ }) {
                    SettingsPageView(
                        page, store, jellyfin, updates,
                        open = { place.stack = place.stack + it },
                        back = if (place.stack.isEmpty()) null else ({ place.stack = place.stack.dropLast(1) }),
                    )
                }
            }
        }
    }
    // Opening or leaving a sub-page removes the row that had focus: put the remote on the page now showing.
    var depth by remember { mutableStateOf(place.stack.size) }
    LaunchedEffect(place.stack, swaps) {
        if (place.stack.size == depth && place.stack.isEmpty()) return@LaunchedEffect
        val moved = place.stack.size != depth
        depth = place.stack.size
        // The page may need a moment before it has something to focus, and the old row takes the focus with it as it goes.
        if (moved || place.stack.isNotEmpty()) repeat(15) {
            kotlinx.coroutines.delay(60)
            if (paneFocused && it > 1) return@LaunchedEffect
            if (!paneFocused) runCatching { pane.requestFocus() }
        }
    }
    if (confirmLogout) LogoutDialog(store = store, onDismiss = { confirmLogout = false }, onLoggedOut = { confirmLogout = false; onLoggedOut() })
}

@Composable
private fun ListRow(label: String, value: String?, selected: Boolean, modifier: Modifier = Modifier, accent: Boolean = false, onFocused: (suspend () -> Unit)? = null, onClick: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(dev.arrhub.tv.TvCorner)
    var focused by remember { mutableStateOf(false) }
    LaunchedEffect(focused) { if (focused) onFocused?.invoke() }
    Row(
        modifier.fillMaxWidth().height(48.dp).onFocusChanged { focused = it.isFocused }.tvRowTap(onClick = onClick)
            .then(if (selected) Modifier.background(cs.surfaceContainer, shape) else Modifier).padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        SlimText(label, 17.sp, FontWeight.SemiBold, modifier = Modifier.weight(1f))
        if (value != null) SlimText(value, 13.5.sp, FontWeight.Medium, if (accent) LocalAccent.current else cs.onSurfaceVariant)
    }
}

/** "4 connected", or "3 of 4 connected" when one doesn't answer. Null until they have been asked. */
@Composable
private fun connectedText(store: CredentialStore, jellyfin: JellyfinConfig?): String? {
    val all by store.allConfigs.collectAsState(initial = emptyMap())
    val signedOut = rememberSignedOut(jellyfin)
    val answered by produceState<Int?>(null, all) {
        value = coroutineScope { all.values.map { c -> async { ArrStatusClient().check(c).isSuccess } }.count { it.await() } }
    }
    if (signedOut) return "Jellyfin signed out"
    val ready = if (jellyfin?.isReady == true) 1 else 0
    val total = all.size + ready
    val ok = (answered ?: return null) + ready
    return if (ok == total) "$ok connected" else "$ok of $total connected"
}
