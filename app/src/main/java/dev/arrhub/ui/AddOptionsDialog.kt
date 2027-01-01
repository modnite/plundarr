package dev.arrhub.ui

import androidx.compose.ui.focus.focusRequester
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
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
                LibraryRefresh.request(client.service) // some of several may be in
                if (here[0]) { error = e.message; busy = false } else say(e.message ?: "That couldn't be added.")
            }
        }
        Unit
    }
    (options.state as? Load.Ok)?.value?.let { (profiles, folders) ->
        if (profile == null) profile = last.getInt("profile_$name", -1).let { id -> profiles.firstOrNull { it.id == id } } ?: profiles.firstOrNull { "HD-1080p" in it.name } ?: profiles.firstOrNull()
        if (folder == null) folder = last.getString("folder_$name", null).let { p -> folders.firstOrNull { it.path == p } } ?: folders.firstOrNull()
    }
    // Long lists open in the same sheet, with Back to the rest.
    var list by remember { mutableStateOf<String?>(null) }
    val ok = (options.state as? Load.Ok)?.value
    if (dev.arrhub.tv.LocalIsTv.current) {
        // Each list is a panel of its own there, and Back returns to this one, on the line it came from.
        var from by remember { mutableStateOf<String?>(null) }
        val close = { from = list; list = null }
        when (list) {
            "episodes" -> { PickSheet("Which episodes?", EPISODES.map { it.second }, EPISODES.indexOf(episodes), close) { episodes = EPISODES[it] }; return }
            "folder" -> { PickSheet("Which folder?", ok!!.second.map { it.path }, ok.second.indexOf(folder), close) { folder = ok.second[it] }; return }
            "quality" -> { PickSheet("How good should the copy be?", ok!!.first.map { it.name }, ok.first.indexOf(profile), close) { profile = ok.first[it] }; return }
        }
        AppSheet({ if (!busy) onDismiss() }, title, sub = subtitle, picture = picture, foot = { sheet ->
            MainButton(if (busy) "Working…" else confirmLabel, confirm, icon = Glyph.Download, enabled = !busy && profile != null && folder != null)
            SideButton("Cancel", { sheet.close {} }, enabled = !busy)
        }) { sheet ->
            val state = options.state
            // The remote waits on Cancel until there is something to choose.
            LaunchedEffect(ok == null) { if (ok != null) repeat(2) { kotlinx.coroutines.delay(60); runCatching { sheet.start.requestFocus() } } }
            fun at(name: String) = if (name == (from ?: "quality")) Modifier.focusRequester(sheet.start) else Modifier
            if (state is Load.Failed) Prose(state.message)
            else if (ok == null) ProgressBar(Modifier.fillMaxWidth().padding(vertical = 24.dp))
            else {
                SlimRow("Quality", { list = "quality" }, at("quality"), value = profile?.name, height = 58.dp, chevron = true)
                if (shows) SlimRow("Episodes to get", { list = "episodes" }, at("episodes"), value = episodes.second, height = 58.dp, chevron = true)
                if (ok.second.isEmpty()) Prose("No folders are set up on the server yet. Add one on its own web page first.", Modifier.padding(vertical = 10.dp))
                else SlimRow("Folder", if (ok.second.size > 1) ({ list = "folder" }) else null, at("folder"), value = folder?.path, height = 58.dp, chevron = ok.second.size > 1)
                SlimSwitchRow("Start searching now", searchNow, { searchNow = it }, height = 58.dp)
                extra?.invoke()
            }
            error?.let { Prose(it, Modifier.padding(top = 10.dp), 15.sp, MaterialTheme.colorScheme.error) }
        }
        return
    }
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
}
