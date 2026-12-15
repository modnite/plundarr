package dev.arrhub.update

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.SystemUpdate
import dev.arrhub.ui.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import dev.arrhub.ui.OutlinedButton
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
    val installed = Updater.installedVersion(context)
    var open by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    if (open) dev.arrhub.ui.FullPage({ open = false }) {
        UpdatesPage(s, installed, onBack = { open = false }, onUpdate = ::install, onCheck = ::check)
    }
    // One row like the others: the state under the name; tapping it checks again or installs.
    dev.arrhub.ui.SettingsNavRow(
        dev.arrhub.ui.Glyph.Update, "Updates",
        when (s) {
            UpdateState.Idle, UpdateState.Checking -> "Version $installed · Checking…"
            UpdateState.UpToDate -> "Version $installed · Up to date"
            is UpdateState.Available -> "Version ${s.release.version} is out · Tap to update"
            is UpdateState.Downloading -> "Downloading ${s.release.version}… ${(s.progress * 100).toInt()}%"
            is UpdateState.Failed -> s.message
        },
        onClick = { open = true },
        glyphColor = if (s is UpdateState.Available) dev.arrhub.ui.LocalAccent.current else androidx.compose.ui.graphics.Color.Unspecified,
        descriptionColor = if (s is UpdateState.Available) dev.arrhub.ui.LocalAccent.current else androidx.compose.ui.graphics.Color.Unspecified,
    )
}

/** The mockup's Updates page: what's out (or that you're current), Update, and Check again. */
@Composable
private fun UpdatesPage(s: UpdateState, installed: String, onBack: () -> Unit, onUpdate: (Release) -> Unit, onCheck: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    Column(Modifier.fillMaxSize()) {
        dev.arrhub.ui.BackHeader("Updates", onBack)
        Column(Modifier.padding(horizontal = 20.dp).padding(top = 20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                when (s) {
                    is UpdateState.Available -> "Plundarr ${s.release.version} is out"
                    is UpdateState.Downloading -> "Downloading ${s.release.version}…"
                    UpdateState.UpToDate -> "You're up to date"
                    is UpdateState.Failed -> "Couldn't check"
                    else -> "Checking GitHub…"
                },
                style = MaterialTheme.typography.headlineSmall.copy(fontSize = 26.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold),
            )
            Text(
                when (s) {
                    is UpdateState.Available -> "You have $installed. Android will ask you to confirm the update."
                    is UpdateState.Downloading -> "${(s.progress * 100).toInt()}%. Android will ask you to confirm when it's ready."
                    UpdateState.UpToDate -> "Version $installed is the latest."
                    is UpdateState.Failed -> s.message
                    else -> "Version $installed."
                },
                style = MaterialTheme.typography.bodyLarge.copy(fontSize = 15.sp, lineHeight = 22.sp), color = cs.onSurfaceVariant,
            )
            (s as? UpdateState.Available)?.release?.notes?.lineSequence()?.map { it.trim().trimStart('-', '*', ' ') }?.filter { it.isNotBlank() }?.take(6)?.toList()?.takeIf { it.isNotEmpty() }?.let { notes ->
                Text(notes.joinToString("\n") { "· $it" }, style = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.sp, lineHeight = 21.sp), color = cs.onSurfaceVariant)
            }
            Column(Modifier.padding(top = 10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (s is UpdateState.Available) dev.arrhub.ui.Button(onClick = { onUpdate(s.release) }, modifier = Modifier.fillMaxWidth().height(52.dp), contentPadding = ButtonPadding) { ButtonLabel("Update") }
                if (s is UpdateState.Downloading) dev.arrhub.ui.ThinProgress(s.progress, dev.arrhub.ui.LocalAccent.current, height = 4.dp)
                OutlinedButton(
                    onClick = onCheck, enabled = s !is UpdateState.Checking && s !is UpdateState.Downloading,
                    modifier = Modifier.fillMaxWidth().height(48.dp), contentPadding = ButtonPadding,
                ) { ButtonLabel("Check again") }
            }
        }
    }
}
