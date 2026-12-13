package dev.arrhub.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import dev.arrhub.api.AddOptions
import dev.arrhub.api.ArrClient
import dev.arrhub.api.QualityProfile
import dev.arrhub.api.RootFolder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/**
 * Pick quality profile, root folder and "search now", then run [onConfirm].
 * [onConfirm] returns the message to show when it's done.
 */
@Composable
fun AddOptionsDialog(
    client: ArrClient,
    title: String,
    confirmLabel: String = "Add",
    extra: (@Composable () -> Unit)? = null,
    onDismiss: () -> Unit,
    onConfirm: suspend (AddOptions) -> String,
    onDone: (String) -> Unit,
) {
    val options = rememberLoader(client) { client.qualityProfiles() to client.rootFolders() }
    var profile by remember { mutableStateOf<QualityProfile?>(null) }
    var folder by remember { mutableStateOf<RootFolder?>(null) }
    var searchNow by remember { mutableStateOf(true) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text(title) },
        text = {
            when (val s = options.state) {
                Load.Loading -> androidx.compose.foundation.layout.Box(
                    Modifier.fillMaxWidth().padding(vertical = 24.dp), contentAlignment = Alignment.Center,
                ) { CircularProgressIndicator() }
                is Load.Failed -> Text(s.message, color = MaterialTheme.colorScheme.error)
                is Load.Ok -> {
                    val (profiles, folders) = s.value
                    if (profile == null) profile = profiles.firstOrNull()
                    if (folder == null) folder = folders.firstOrNull()
                    LazyColumn(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        item { Text("Quality profile", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                        itemsIndexed(profiles) { _, p -> Choice(p.name, profile == p) { profile = p } }
                        item { Text("Folder", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp)) }
                        if (folders.isEmpty()) item { Text("No root folders are set up on the server. Add one in its web UI first.") }
                        itemsIndexed(folders) { _, f -> Choice(f.path, folder == f) { folder = f } }
                        item { CheckRow("Start searching now", searchNow) { searchNow = it } }
                        if (extra != null) item { extra() }
                        error?.let { item { Text(it, color = MaterialTheme.colorScheme.error) } }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = !busy && profile != null && folder != null,
                onClick = {
                    busy = true; error = null
                    scope.launch {
                        try {
                            val msg = onConfirm(AddOptions(profile!!.id, folder!!.path, searchNow = searchNow))
                            // The new title shows in the library straight away, on every screen.
                            LibraryRefresh.request(client.service)
                            onDone(msg)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            error = e.message; busy = false
                        }
                    }
                }, contentPadding = TextButtonPadding) { ButtonLabel(if (busy) "Working…" else confirmLabel) }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = onDismiss, contentPadding = TextButtonPadding) { ButtonLabel("Cancel") } },
    )
}

@Composable
private fun Choice(label: String, selected: Boolean, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clip(androidx.compose.foundation.shape.RoundedCornerShape(12.dp)).clickable(onClick = onClick), verticalAlignment = Alignment.CenterVertically) {
        RadioButton(selected, onClick)
        Text(label, maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
    }
}
