package dev.arrhub.update

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.unit.sp
import dev.arrhub.ui.ButtonLabel
import dev.arrhub.ui.ButtonPadding
import dev.arrhub.ui.MainButton
import dev.arrhub.ui.OutlinedButton
import dev.arrhub.ui.SettingsFrame
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

internal sealed interface UpdateState {
    data object Checking : UpdateState
    data object UpToDate : UpdateState
    data class Available(val release: Release) : UpdateState
    data class Downloading(val release: Release, val progress: Float) : UpdateState
    data class Failed(val message: String) : UpdateState
}

/** The state of updates for Settings: the line in the list and the Updates page share it. */
class Updates internal constructor(private val context: Context, private val scope: CoroutineScope) {
    internal var state by mutableStateOf<UpdateState>(UpdateState.Checking)
    val installed: String = Updater.installedVersion(context)
    val available get() = state is UpdateState.Available

    /** "Version 1.3.12 · Up to date". */
    val summary: String get() = when (val s = state) {
        UpdateState.Checking -> "Version $installed · Checking…"
        UpdateState.UpToDate -> "Version $installed · Up to date"
        is UpdateState.Available -> "Version ${s.release.version} is out"
        is UpdateState.Downloading -> "Downloading ${s.release.version}… ${(s.progress * 100).toInt()}%"
        is UpdateState.Failed -> "Version $installed · Couldn't check"
    }

    internal fun check() {
        state = UpdateState.Checking
        scope.launch {
            state = runCatching { Updater.check(context) }
                .fold({ it?.let(UpdateState::Available) ?: UpdateState.UpToDate }, { UpdateState.Failed("Couldn't reach GitHub.") })
        }
    }

    internal fun install(release: Release) {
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
}

/** Checks GitHub once when Settings opens. */
@Composable
fun rememberUpdates(): Updates {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val updates = remember { Updates(context, scope) }
    LaunchedEffect(Unit) { updates.check() }
    return updates
}

/** What's out (or that you're current), Update, and Check again. */
@Composable
fun UpdatesPage(updates: Updates, onBack: (() -> Unit)?) = SettingsFrame("Updates", onBack) {
    val cs = MaterialTheme.colorScheme
    val s = updates.state
    val installed = updates.installed
    Column(Modifier.padding(top = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(
            when (s) {
                is UpdateState.Available -> "Plundarr ${s.release.version} is out"
                is UpdateState.Downloading -> "Downloading ${s.release.version}…"
                UpdateState.UpToDate -> "You're up to date"
                is UpdateState.Failed -> "Couldn't check"
                UpdateState.Checking -> "Checking GitHub…"
            },
            style = MaterialTheme.typography.headlineSmall.copy(fontSize = 26.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold),
        )
        Text(
            when (s) {
                is UpdateState.Available -> "You have $installed. Android will ask you to confirm the update."
                is UpdateState.Downloading -> "${(s.progress * 100).toInt()}%. Android will ask you to confirm when it's ready."
                UpdateState.UpToDate -> "Version $installed is the latest."
                is UpdateState.Failed -> s.message
                UpdateState.Checking -> "Version $installed."
            },
            style = MaterialTheme.typography.bodyLarge.copy(fontSize = 15.sp, lineHeight = 22.sp), color = cs.onSurfaceVariant,
        )
        (s as? UpdateState.Available)?.release?.notes?.lineSequence()?.map { it.trim().trimStart('-', '*', ' ') }?.filter { it.isNotBlank() }?.take(6)?.toList()?.takeIf { it.isNotEmpty() }?.let { notes ->
            Text(notes.joinToString("\n") { "· $it" }, style = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.sp, lineHeight = 21.sp), color = cs.onSurfaceVariant)
        }
        Column(Modifier.padding(top = 10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (s is UpdateState.Available) MainButton("Update", { updates.install(s.release) }, Modifier.fillMaxWidth())
            if (s is UpdateState.Downloading) dev.arrhub.ui.SlimBar(s.progress)
            OutlinedButton(
                onClick = { updates.check() }, enabled = s !is UpdateState.Checking && s !is UpdateState.Downloading,
                modifier = Modifier.fillMaxWidth().height(48.dp), contentPadding = ButtonPadding,
            ) { ButtonLabel("Check again") }
        }
    }
}
