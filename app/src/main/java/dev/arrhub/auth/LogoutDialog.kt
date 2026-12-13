package dev.arrhub.auth

import dev.arrhub.ui.ButtonLabel
import dev.arrhub.ui.ButtonPadding
import dev.arrhub.ui.TextButtonPadding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import dev.arrhub.AppGraph
import dev.arrhub.jellyfin.JellyfinClient
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Confirm, then wipe all servers and the key. Caller routes to SetupScreen (configs becomes empty). */
@Composable
fun LogoutDialog(store: CredentialStore, onDismiss: () -> Unit, onLoggedOut: () -> Unit) {
    val scope = rememberCoroutineScope()
    val context = androidx.compose.ui.platform.LocalContext.current
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Log out?") },
        text = { Text("This removes the saved addresses and keys for Radarr, Sonarr and Jellyfin from this device, and deletes downloaded videos.") },
        confirmButton = {
            TextButton(onClick = { scope.launch {
                    // Jellyfin is optional: end its sign-in on the server (best effort), then forget it too.
                    // Capped so an unreachable Jellyfin server can't stall logout; local data is wiped regardless.
                    runCatching { withTimeoutOrNull(3_000) { AppGraph.jellyfinStore.current()?.let { JellyfinClient(it).signOut() } } }
                    // Downloads for offline viewing belong to that sign-in, so they go too.
                    dev.arrhub.jellyfin.Offline.removeAll(context)
                    AppGraph.jellyfinStore.clear()
                    store.clearAll()
                    onLoggedOut()
                } }, contentPadding = TextButtonPadding) { ButtonLabel("Log out", color = androidx.compose.material3.MaterialTheme.colorScheme.error) }
        },
        dismissButton = { TextButton(onClick = onDismiss, contentPadding = TextButtonPadding) { ButtonLabel("Cancel") } },
    )
}
