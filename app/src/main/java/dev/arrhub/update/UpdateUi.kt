package dev.arrhub.update

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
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
import androidx.compose.foundation.layout.width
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

    /** "Up to date" or "1.3.13 is out", for the end of the row in Settings. */
    val short: String get() = when (val s = state) {
        UpdateState.Checking -> "Checking…"
        UpdateState.UpToDate -> "Up to date"
        is UpdateState.Available -> "${s.release.version} is out"
        is UpdateState.Downloading -> "${(s.progress * 100).toInt()}%"
        is UpdateState.Failed -> "Couldn't check"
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
    val tv = dev.arrhub.tv.LocalIsTv.current
    val title = when (s) {
        is UpdateState.Available -> "Plundarr ${s.release.version} is out"
        is UpdateState.Downloading -> "Downloading ${s.release.version}…"
        UpdateState.UpToDate -> "You're up to date"
        is UpdateState.Failed -> "Couldn't check"
        UpdateState.Checking -> "Checking GitHub…"
    }
    val words = when (s) {
        is UpdateState.Available -> "You have $installed. Android asks you to confirm the update."
        is UpdateState.Downloading -> "${(s.progress * 100).toInt()}%. Android asks you to confirm when it's ready."
        UpdateState.UpToDate -> "Version $installed is the latest."
        is UpdateState.Failed -> s.message
        UpdateState.Checking -> "Version $installed."
    }
    val center = androidx.compose.ui.text.style.TextAlign.Center
    val glyph = if (s is UpdateState.UpToDate) dev.arrhub.ui.Glyph.Check else dev.arrhub.ui.Glyph.Upgrade
    if (tv) Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 26.dp)) {
        if (s is UpdateState.Available) dev.arrhub.ui.Parrot(dev.arrhub.R.drawable.parrot_update) else androidx.compose.material3.Icon(glyph, null, Modifier.size(54.dp))
        dev.arrhub.ui.SlimText(title, 28.sp, androidx.compose.ui.text.font.FontWeight.Normal, modifier = Modifier.padding(top = 14.dp), fit = true)
        dev.arrhub.ui.Prose(words.replace("Android asks", "The TV asks"), Modifier.padding(top = 6.dp, bottom = 24.dp), 17.5.sp)
        if (s is UpdateState.Downloading) dev.arrhub.ui.SlimBar(s.progress)
        else androidx.compose.foundation.layout.Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (s is UpdateState.Available) MainButton("Update", { updates.install(s.release) }, Modifier.width(170.dp), icon = dev.arrhub.ui.Glyph.Upgrade)
            // Stays under the remote while it checks.
            dev.arrhub.ui.SideButton("Check again", { if (s !is UpdateState.Checking) updates.check() }, Modifier.width(180.dp), icon = dev.arrhub.ui.Glyph.Restart)
        }
        (s as? UpdateState.Available)?.release?.newLines()?.let { notes ->
            dev.arrhub.ui.SlimHeading("What's new", top = 26.dp)
            notes.forEach { dev.arrhub.ui.Prose(it, Modifier.padding(bottom = 4.dp), 16.sp) }
        }
    }
    else Column(Modifier.fillMaxWidth().padding(top = 56.dp), horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally) {
        if (s is UpdateState.Available) dev.arrhub.ui.Parrot(dev.arrhub.R.drawable.parrot_update, Modifier.padding(bottom = 16.dp)) else androidx.compose.material3.Icon(glyph, null, Modifier.padding(bottom = 16.dp).size(58.dp))
        dev.arrhub.ui.SlimText(title, 24.sp, androidx.compose.ui.text.font.FontWeight.Medium, fit = true)
        dev.arrhub.ui.Prose(words, Modifier.padding(top = 8.dp, bottom = 26.dp), align = center)
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (s is UpdateState.Available) MainButton("Update", { updates.install(s.release) }, Modifier.fillMaxWidth(), icon = dev.arrhub.ui.Glyph.Upgrade, height = 56.dp)
            if (s is UpdateState.Downloading) dev.arrhub.ui.SlimBar(s.progress)
            dev.arrhub.ui.SideButton("Check again", { updates.check() }, Modifier.fillMaxWidth(), icon = dev.arrhub.ui.Glyph.Restart, enabled = s !is UpdateState.Checking && s !is UpdateState.Downloading)
        }
        (s as? UpdateState.Available)?.release?.newLines()?.let { notes ->
            dev.arrhub.ui.SlimHeading("What's new", Modifier.fillMaxWidth(), top = 26.dp)
            notes.forEach { dev.arrhub.ui.Prose(it, Modifier.fillMaxWidth().padding(bottom = 4.dp), 15.5.sp) }
        }
    }
}

/** The first lines of what is new, or null when the release says nothing. */
private fun Release.newLines(): List<String>? =
    notes.lineSequence().map { it.trim().trimStart('-', '*', ' ') }.filter { it.isNotBlank() }.take(6).toList().takeIf { it.isNotEmpty() }
