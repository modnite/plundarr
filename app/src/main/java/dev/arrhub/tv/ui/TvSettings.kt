package dev.arrhub.tv.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.arrhub.api.MediaItem
import dev.arrhub.auth.CredentialStore
import dev.arrhub.auth.LogoutDialog
import dev.arrhub.jellyfin.JellyfinConfig
import dev.arrhub.tv.tvFocusRing
import dev.arrhub.ui.SettingsPage
import dev.arrhub.ui.SettingsPageView
import dev.arrhub.ui.SlimText
import dev.arrhub.ui.glass
import dev.arrhub.ui.tvRowTap

private val LIST = listOf(
    SettingsPage.SERVERS to "Servers", SettingsPage.PLAYBACK to "Playback", SettingsPage.NOTIFICATIONS to "Notifications",
    SettingsPage.APPEARANCE to "Appearance", SettingsPage.COPY to "Copy and back up", SettingsPage.UPDATES to "Updates",
)

private val ROOTS = LIST.map { it.first }

/** Where you are in Settings: the row chosen in the list, and the panels opened from its page. */
class TvSettingsPlace {
    var root by mutableStateOf(SettingsPage.SERVERS)
    var stack by mutableStateOf(emptyList<SettingsPage>())
    /** The remote starts on the page itself instead of the list. */
    internal var onPage by mutableStateOf(false)
    /** Straight to a page, e.g. the Jellyfin sign-in from a title. */
    fun show(root: SettingsPage, page: SettingsPage? = null, onPage: Boolean = false) { this.root = root; stack = listOfNotNull(page); this.onPage = onPage }
}

/** Settings on a TV: the list on the left, the chosen page beside it. What a page opens is a panel over it; Back closes that. */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun TvSettings(store: CredentialStore, jellyfin: JellyfinConfig?, place: TvSettingsPlace, sample: MediaItem?, onLoggedOut: () -> Unit) {
    val updates = dev.arrhub.update.rememberUpdates()
    var confirmLogout by remember { mutableStateOf(false) }
    val selectedRow = remember { FocusRequester() }
    val pane = remember { FocusRequester() }
    // tvFocusRing: Material buttons and fields on the pages get the TV highlight too.
    Row(Modifier.fillMaxSize().padding(start = 36.dp, end = TvDims.edge).tvFocusRing()
        // Down from the menu always lands on the list, never on the page beside it.
        .focusProperties { enter = { if (it == androidx.compose.ui.focus.FocusDirection.Down) selectedRow else FocusRequester.Default } }.focusGroup()) {
        Column(
            Modifier.width(270.dp).fillMaxHeight().focusProperties { enter = { selectedRow } }.focusGroup()
                .verticalScroll(rememberScrollState()).padding(top = 31.dp, bottom = 24.dp),
        ) {
            LIST.forEach { (page, label) ->
                val on = place.root == page
                ListRow(
                    label, on, if (on) Modifier.focusRequester(selectedRow) else Modifier,
                    // The page follows the remote down the list; OK steps into it.
                    onFocused = { if (place.root != page) { kotlinx.coroutines.delay(140); place.show(page) } },
                ) { place.show(page); runCatching { pane.requestFocus() } }
            }
            ListRow("Log out", false) { confirmLogout = true }
        }
        Spacer(Modifier.width(40.dp))
        val close = { place.stack = place.stack.dropLast(1) }
        val open = { p: SettingsPage -> if (p in ROOTS) place.show(p, onPage = true) else place.stack = place.stack + p }
        Box(Modifier.weight(1f).fillMaxHeight().padding(top = 25.dp).focusRequester(pane).focusGroup()) {
            androidx.compose.runtime.key(place.root) { SettingsPageView(place.root, store, jellyfin, updates, open, null, sample) }
        }
        place.stack.lastOrNull()?.let { page -> androidx.compose.runtime.key(page) { SettingsPageView(page, store, jellyfin, updates, open, close) } }
    }
    LaunchedEffect(place.onPage) {
        if (place.onPage) repeat(8) { kotlinx.coroutines.delay(80); if (runCatching { pane.requestFocus() }.isSuccess) { place.onPage = false; return@LaunchedEffect } }
    }
    if (confirmLogout) LogoutDialog(store = store, onDismiss = { confirmLogout = false }, onLoggedOut = { confirmLogout = false; onLoggedOut() })
}

@Composable
private fun ListRow(label: String, selected: Boolean, modifier: Modifier = Modifier, onFocused: (suspend () -> Unit)? = null, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    LaunchedEffect(focused) { if (focused) onFocused?.invoke() }
    Box(
        modifier.fillMaxWidth().height(50.dp).then(if (selected) Modifier.glass(RoundedCornerShape(dev.arrhub.tv.TvCorner)) else Modifier)
            .onFocusChanged { focused = it.isFocused }.tvRowTap(onClick = onClick).padding(horizontal = 12.dp),
        contentAlignment = Alignment.CenterStart,
    ) { SlimText(label, 18.sp, if (selected) FontWeight.SemiBold else FontWeight.Normal, fit = true) }
}
