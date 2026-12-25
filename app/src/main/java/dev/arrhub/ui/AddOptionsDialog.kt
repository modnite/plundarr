package dev.arrhub.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import dev.arrhub.ui.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import dev.arrhub.ui.TextButton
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
import androidx.compose.ui.unit.sp
import dev.arrhub.api.AddOptions
import dev.arrhub.api.ArrClient
import dev.arrhub.api.QualityProfile
import dev.arrhub.api.RootFolder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** Which episodes of a new show to get: Sonarr's word for it, and ours. */
private val EPISODES = listOf(
    "all" to "All episodes", "future" to "New episodes only", "firstSeason" to "First season",
    "latestSeason" to "Latest season", "pilot" to "First episode", "none" to "None for now",
)

/**
 * Pick quality profile, root folder and "search now", then run [onConfirm].
 * [onConfirm] returns the message to show when it's done.
 */
@Composable
fun AddOptionsDialog(
    client: ArrClient,
    title: String,
    confirmLabel: String = "Add",
    /** Grey line under the title, e.g. "Movie · 2026". */
    subtitle: String? = null,
    picture: Any? = null,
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
    val shows = client.service == dev.arrhub.auth.ArrService.SONARR
    var episodes by remember { mutableStateOf(EPISODES[0]) }
    val say = rememberSay()
    val here = remember { booleanArrayOf(true) }
    androidx.compose.runtime.DisposableEffect(Unit) { onDispose { here[0] = false } }
    // Starts at what was picked last time.
    val ctx = androidx.compose.ui.platform.LocalContext.current.applicationContext
    val last = remember { ctx.getSharedPreferences("add_options", android.content.Context.MODE_PRIVATE) }
    val name = client.service.name

    val confirm = {
        busy = true; error = null
        val picked = AddOptions(profile!!.id, folder!!.path, searchNow = searchNow, episodes = episodes.first)
        last.edit().putInt("profile_$name", picked.qualityProfileId).putString("folder_$name", picked.rootFolderPath).apply()
        // Not tied to the dialog: turning the phone doesn't stop several titles halfway.
        dev.arrhub.jellyfin.AppScope.launch {
            try {
                val msg = onConfirm(picked)
                // The new title shows in the library straight away, on every screen.
                LibraryRefresh.request(client.service)
                if (here[0]) onDone(msg) else say(msg)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (here[0]) { error = e.message; busy = false } else say(e.message ?: "That couldn't be added.")
            }
        }
        Unit
    }
    (options.state as? Load.Ok)?.value?.let { (profiles, folders) ->
        if (profile == null) profile = last.getInt("profile_$name", -1).let { id -> profiles.firstOrNull { it.id == id } } ?: profiles.firstOrNull { "HD-1080p" in it.name } ?: profiles.firstOrNull()
        if (folder == null) folder = last.getString("folder_$name", null).let { p -> folders.firstOrNull { it.path == p } } ?: folders.firstOrNull()
    }
    if (!dev.arrhub.tv.LocalIsTv.current) {
        // Long lists open in the same sheet, with Back to the rest.
        var list by remember { mutableStateOf<String?>(null) }
        val ok = (options.state as? Load.Ok)?.value
        androidx.activity.compose.BackHandler(enabled = list != null) { list = null }
        AppSheet(
            onDismiss, when (list) { "episodes" -> "Which episodes?"; "folder" -> "Which folder?"; "quality" -> "How good should the copy be?"; else -> title },
            sub = if (list == null) subtitle else null, picture = if (list == null) picture else null,
            foot = { sheet ->
                if (list != null) SideButton("Back", { list = null })
                else {
                    MainButton(if (busy) "Working…" else confirmLabel, confirm, icon = Glyph.Download, enabled = !busy && profile != null && folder != null)
                    SideButton("Cancel", { sheet.close {} }, enabled = !busy)
                }
            },
        ) { _ ->
            val state = options.state
            if (state is Load.Failed) Prose(state.message)
            else if (ok == null) ProgressBar(Modifier.fillMaxWidth().padding(vertical = 24.dp))
            else when (list) {
                "episodes" -> PickRows(EPISODES.map { it.second }, EPISODES.indexOf(episodes), height = 52.dp) { episodes = EPISODES[it]; list = null }
                "folder" -> PickRows(ok.second.map { it.path }, ok.second.indexOf(folder), height = 52.dp) { folder = ok.second[it]; list = null }
                "quality" -> PickRows(ok.first.map { it.name }, ok.first.indexOf(profile), height = 52.dp) { profile = ok.first[it]; list = null }
                else -> {
                    SlimHeading("How good should the copy be?", top = 0.dp)
                    if (ok.first.size <= 4) PickRows(ok.first.map { it.name }, ok.first.indexOf(profile)) { profile = ok.first[it] }
                    else SlimRow(profile?.name.orEmpty(), { list = "quality" }, value = "Change", inset = 14.dp)
                    if (shows) { SlimHeading("Which episodes?"); SlimRow(episodes.second, { list = "episodes" }, value = "Change", inset = 14.dp) }
                    if (ok.second.isEmpty()) Prose("No folders are set up on the server yet. Add one on its own web page first.", Modifier.padding(top = 10.dp))
                    else if (ok.second.size > 1 || shows) { SlimHeading("Folder"); SlimRow(folder?.path.orEmpty(), if (ok.second.size > 1) ({ list = "folder" }) else null, value = if (ok.second.size > 1) "Change" else null, inset = 14.dp) }
                    SlimSwitchRow("Start searching now", searchNow, { searchNow = it }, inset = 14.dp)
                    extra?.invoke()
                }
            }
            error?.let { Prose(it, Modifier.padding(top = 10.dp), 15.sp, MaterialTheme.colorScheme.error) }
        }
        return
    }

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
                    // The mockup's three lines: profile and folder with their value on the right, then a switch.
                    LazyColumn {
                        if (subtitle != null) item { Text(subtitle, style = MaterialTheme.typography.bodyMedium.copy(fontSize = 15.sp), color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(bottom = 12.dp)) }
                        item { ChoiceRow("Quality profile", profile?.name ?: "", profiles, { it.name }, { profile = it }) }
                        if (folders.isEmpty()) item { Text("No root folders are set up on the server. Add one in its web UI first.", modifier = Modifier.padding(vertical = 12.dp)) }
                        else item { ChoiceRow("Folder", folder?.path ?: "", folders, { it.path }, { folder = it }) }
                        if (shows) item { ChoiceRow("Episodes to get", episodes.second, EPISODES, { it.second }, { episodes = it }) }
                        item { SwitchLine("Start searching now", searchNow, { searchNow = it }) }
                        if (extra != null) item { extra() }
                        error?.let { item { Text(it, color = MaterialTheme.colorScheme.error) } }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = !busy && profile != null && folder != null,
                onClick = confirm, contentPadding = TextButtonPadding) { ButtonLabel(if (busy) "Working…" else confirmLabel) }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = onDismiss, contentPadding = TextButtonPadding) { ButtonLabel("Cancel") } },
        startOnConfirm = profile != null && folder != null,
    )
}

