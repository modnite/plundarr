package dev.arrhub.auth

import dev.arrhub.ui.ButtonLabel
import dev.arrhub.ui.ButtonPadding
import dev.arrhub.ui.TextButtonPadding
import dev.arrhub.ui.AlertDialog
import androidx.compose.material3.Text
import dev.arrhub.ui.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import dev.arrhub.AppGraph
import dev.arrhub.jellyfin.JellyfinClient
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Confirm, then wipe all servers and the key. Caller routes to SetupScreen (configs becomes empty). */
@Composable
fun LogoutDialog(store: CredentialStore, onDismiss: () -> Unit, onLoggedOut: () -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    // The question is gone before the work is done, so the work doesn't belong to it.
    val scope = androidx.compose.runtime.remember { kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Main) }
    val tv = dev.arrhub.tv.LocalIsTv.current
    dev.arrhub.ui.Ask(
        "Log out?",
        if (tv) "This TV forgets every server, key and sign-in. Nothing changes on the servers."
        else "This phone forgets your servers, and downloaded videos are deleted from it. Nothing changes on the servers.",
        "Log out", danger = true, icon = dev.arrhub.ui.Glyph.LogOut, no = "Stay signed in", onDismiss = onDismiss,
    ) {
        scope.launch {
            // Jellyfin is optional: end its sign-in on the server (best effort), then forget it too.
            // Capped so an unreachable Jellyfin server can't stall logout; local data is wiped regardless.
            runCatching { withTimeoutOrNull(3_000) { AppGraph.jellyfinStore.current()?.let { JellyfinClient(it).signOut() } } }
            // Downloads for offline viewing belong to that sign-in, so they go too.
            dev.arrhub.jellyfin.Offline.removeAll(context)
            AppGraph.jellyfinStore.clear()
            store.clearAll()
            OwnKey.forget()
            onLoggedOut()
        }
    }
}
