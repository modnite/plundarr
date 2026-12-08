package dev.arrhub.update

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import dev.arrhub.ui.ButtonLabel
import dev.arrhub.ui.ButtonPadding
import kotlinx.coroutines.launch

private sealed interface UpdateState {
    data object Idle : UpdateState
    data object Checking : UpdateState
    data object UpToDate : UpdateState
    data class Available(val release: Release) : UpdateState
    data class Downloading(val release: Release, val progress: Float) : UpdateState
    data class Failed(val message: String) : UpdateState
}

/** Settings > Updates: checks GitHub when opened, and installs a newer release with one tap. */
@Composable
fun UpdateRow() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var state by remember { mutableStateOf<UpdateState>(UpdateState.Idle) }

    fun check() {
        state = UpdateState.Checking
        scope.launch {
            state = runCatching { Updater.check(context) }
                .fold({ it?.let(UpdateState::Available) ?: UpdateState.UpToDate }, { UpdateState.Failed("Couldn't reach GitHub.") })
        }
    }

    fun install(release: Release) {
        if (!Updater.canInstall(context)) {
            // Android asks once per app: "Allow from this source".
            runCatching { context.startActivity(Updater.installPermissionIntent(context)) }
            state = UpdateState.Failed("Allow Plundarr to install updates, then come back and tap Check again.")
            return
        }
        state = UpdateState.Downloading(release, 0f)
        scope.launch {
            runCatching { Updater.downloadAndInstall(context, release) { p -> state = UpdateState.Downloading(release, p) } }
                .onSuccess { state = UpdateState.Available(release) }
                .onFailure { state = UpdateState.Failed(it.message ?: "The update failed.") }
        }
    }

    LaunchedEffect(Unit) { check() }

    val s = state
    ListItem(
        leadingContent = { Icon(Icons.Filled.SystemUpdate, null) },
        headlineContent = {
            Text(
                when (s) {
                    is UpdateState.Available -> "Version ${s.release.version} is available"
                    is UpdateState.Downloading -> "Downloading ${s.release.version}… ${(s.progress * 100).toInt()}%"
                    else -> "Updates"
                },
            )
        },
        supportingContent = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    when (s) {
                        UpdateState.Idle, UpdateState.Checking -> "Checking GitHub…"
                        UpdateState.UpToDate -> "You're on the latest version (${Updater.installedVersion(context)})."
                        is UpdateState.Available -> s.release.notes.lineSequence().firstOrNull { it.isNotBlank() }
                            ?: "Android will ask you to confirm the update."
                        is UpdateState.Downloading -> "Android will ask you to confirm when it's ready."
                        is UpdateState.Failed -> s.message
                    },
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    when (s) {
                        is UpdateState.Available -> FilledTonalButton(onClick = { install(s.release) }, contentPadding = ButtonPadding) { ButtonLabel("Update") }
                        UpdateState.UpToDate, is UpdateState.Failed ->
                            OutlinedButton(onClick = ::check, contentPadding = ButtonPadding) { ButtonLabel("Check again") }
                        else -> Unit
                    }
                }
            }
        },
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
    )
}
