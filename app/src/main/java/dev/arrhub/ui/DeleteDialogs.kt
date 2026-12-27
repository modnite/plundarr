package dev.arrhub.ui

import androidx.compose.foundation.layout.size
import androidx.compose.ui.focus.focusRequester
import androidx.compose.material3.Icon
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.arrhub.api.long
import dev.arrhub.api.obj
import dev.arrhub.api.ArrClient
import dev.arrhub.api.DeleteOptions
import dev.arrhub.api.MediaFile
import dev.arrhub.api.MediaItem
import dev.arrhub.api.deleteItems
import dev.arrhub.api.deleteMediaFiles
import dev.arrhub.api.formatBytesPublic
import dev.arrhub.api.mediaFiles
import dev.arrhub.auth.ArrService
import kotlinx.coroutines.launch

private fun noun(service: ArrService, n: Int) = when (service) {
    ArrService.RADARR -> if (n == 1) "movie" else "movies"
    ArrService.SONARR -> if (n == 1) "show" else "shows"
    ArrService.PROWLARR -> if (n == 1) "item" else "items"
}

/**
 * Confirms removing one or more movies or shows from the library.
 * Files stay on disk unless "Delete files" is ticked; the confirm button says exactly what will happen.
 */
@Composable
fun DeleteMediaDialog(client: ArrClient, items: List<MediaItem>, onDismiss: () -> Unit, onDeleted: (deleted: Int, failed: Int) -> Unit) {
    var deleteFiles by remember { mutableStateOf(false) }
    var exclude by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var done by remember { mutableIntStateOf(0) }
    var error by remember { mutableStateOf<String?>(null) }
    val n = items.size
    val what = noun(client.service, n)
    val err = MaterialTheme.colorScheme.error

    val remove = {
        busy = true; error = null
        // Not tied to the dialog: turning the phone doesn't stop it halfway.
        dev.arrhub.jellyfin.AppScope.launch {
            val ids = items.mapNotNull { it.id }
            val failed = client.deleteItems(ids, DeleteOptions(deleteFiles, exclude)) { done = it }
            busy = false
            if (failed.size < ids.size) LibraryRefresh.request(client.service)
            if (failed.isEmpty()) onDeleted(ids.size, 0)
            else if (failed.size == ids.size) error = failed.values.first()
            else onDeleted(ids.size - failed.size, failed.size)
        }
        Unit
    }
    val size = items.sumOf { it.raw.long("sizeOnDisk") ?: it.raw.obj("statistics")?.long("sizeOnDisk") ?: 0L }
    val many = n > 1 || client.service == ArrService.SONARR
    val tv = dev.arrhub.tv.LocalIsTv.current
    AppSheet(onDismiss, if (n == 1) (if (tv) "Remove this $what?" else "Remove ${items[0].title}?") else "Remove $n $what?", foot = { sheet ->
        AskButtons(if (busy) (if (n > 1) "$done of $n" else "Removing…") else if (deleteFiles) "Delete" else "Remove", danger = true, no = if (n == 1) "Keep it" else "Keep them", onNo = { sheet.close {} }, enabled = !busy, onYes = remove)
    }) {
        Prose((if (n == 1) (if (tv) items[0].title else "It") + " leaves your library. " else "They leave your library. ") + when {
            deleteFiles -> "What is on the disk is deleted for good."
            many -> "The files stay on the disk unless you turn this on."
            else -> "The file stays on the disk unless you turn this on."
        })
        if (n > 1) Prose(items.take(4).joinToString(", ") { it.title } + if (n > 4) " and ${n - 4} more" else "", Modifier.padding(top = 6.dp), 14.5.sp, MaterialTheme.colorScheme.onSurfaceVariant)
        SlimSwitchRow(if (many) "Delete the files too" else "Delete the file too", deleteFiles, { deleteFiles = it }, sub = if (size > 0) "${formatBytesPublic(size)}, gone for good" else "Gone for good", height = 68.dp, enabled = !busy)
        SlimSwitchRow(if (n == 1) "Keep it off my lists" else "Keep them off my lists", exclude, { exclude = it }, sub = "Lists won't add ${if (n == 1) "it" else "them"} again", height = 68.dp, enabled = !busy)
        error?.let { Prose(it, Modifier.padding(top = 8.dp), 15.sp, err) }
    }
}

/**
 * Lists a movie's or show's files on disk. Single episode files, whole seasons, or the movie file
 * can be deleted; the item stays in the library (and will show as missing).
 */
@Composable
fun MediaFilesDialog(client: ArrClient, item: MediaItem, /** The season on the page: its files come first. */ first: Int? = null, onDismiss: () -> Unit) {
    val loader = rememberLoader(client, item.id) { client.mediaFiles(item) }
    var confirm by remember { mutableStateOf<Pair<String, List<MediaFile>>?>(null) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    val err = MaterialTheme.colorScheme.error

    val delete = { files: List<MediaFile> ->
        busy = true
        dev.arrhub.jellyfin.AppScope.launch {
            val failed = client.deleteMediaFiles(files.map { it.id })
            busy = false; confirm = null
            message = if (failed.isEmpty()) "Deleted ${files.size} file" + (if (files.size == 1) "." else "s.")
            else "Couldn't delete ${failed.size} of ${files.size}: ${failed.values.first()}"
            if (failed.size < files.size) LibraryRefresh.request(client.service)
            loader.reload()
        }
        Unit
    }
    var asked by remember { mutableStateOf<Pair<String, List<MediaFile>>?>(null) }
    val tv = dev.arrhub.tv.LocalIsTv.current
    // One file on a TV: its Delete is beside Done, as there is nothing else to choose.
    val only = if (tv) (loader.state as? Load.Ok)?.value?.singleOrNull()?.takeIf { it.season == null } else null
    AppSheet(onDismiss, "Files", foot = { sheet ->
        if (!tv) MainButton("Close", { sheet.close {} })
        else {
            MainButton("Done", { sheet.close {} }, if (only != null) Modifier.focusRequester(sheet.start) else Modifier, icon = Glyph.Check)
            if (only != null) SideButton("Delete file", { asked = item.title to listOf(only) }, icon = Glyph.Trash, enabled = !busy)
        }
    }) {
        message?.let { Prose(it, Modifier.padding(bottom = 6.dp), 15.sp) }
        when (val st = loader.state) {
            Load.Loading -> ProgressBar(Modifier.fillMaxWidth().padding(vertical = 14.dp))
            is Load.Failed -> { Prose(st.message, Modifier.padding(bottom = 12.dp)); ActionButton("Try again", Glyph.Refresh, loader.reload) }
            is Load.Ok -> if (st.value.isEmpty()) Prose("Nothing is on the disk.") else {
                val movie = st.value.all { it.season == null }
                st.value.groupBy { it.season }.entries.sortedBy { it.key != first }.forEach { (season, list) ->
                    if (season != null && tv) SlimRow(
                        "All of " + seasonName(season).replaceFirstChar { it.lowercase() }, { asked = (if (season == 0) "The specials" else "Season $season") to list }, enabled = !busy, height = 64.dp,
                        sub = plural(list.size, "file") + " · " + formatBytesPublic(list.sumOf { it.size }), trailing = { Icon(Glyph.Trash, "Delete", Modifier.size(20.dp)) },
                    )
                    else if (season != null) SlimRow(
                        seasonName(season), null, sub = plural(list.size, "file") + " · " + formatBytesPublic(list.sumOf { it.size }), height = 64.dp,
                        trailing = { ActionButton("Delete", Glyph.Trash, { asked = (if (season == 0) "The specials" else "Season $season") to list }, enabled = !busy) },
                    )
                    list.forEach { f ->
                        val label = if (movie) (if (list.size == 1) item.title else f.label) else Regex("^S\\d+E(\\d+)\\S* · (.*)").find(f.label)?.let { "${it.groupValues[1].toInt()}. ${it.groupValues[2]}" } ?: f.label
                        val about = listOfNotNull(f.quality, formatBytesPublic(f.size)).joinToString(" · ")
                        if (tv) SlimRow(label, if (only != null) null else ({ asked = label to listOf(f) }), enabled = !busy, sub = about, height = 64.dp, trailing = if (only != null) null else ({ Icon(Glyph.Trash, "Delete", Modifier.size(20.dp)) }))
                        else SlimRow(
                            label, null, if (movie) Modifier else Modifier.padding(start = 22.dp), glyph = if (movie) Glyph.Film else null,
                            sub = about, height = 64.dp,
                            trailing = { ActionButton("Delete", Glyph.Trash, { asked = label to listOf(f) }, enabled = !busy) },
                        )
                    }
                }
                val inside = if (movie) insideFile(item) else emptyList()
                if (inside.isNotEmpty() && !tv) SlimHeading("Inside this file")
                inside.forEach { (k, v) -> SlimRow(k, null, value = v, height = if (tv) 44.dp else 42.dp, size = 16.sp) }
            }
        }
    }
    asked?.let { (what, files) ->
        val movie = client.service == ArrService.RADARR
        Ask(
            if (files.size == 1) "Delete this file?" else "Delete ${files.size} files?",
            "$what, ${formatBytesPublic(files.sumOf { it.size })}, is deleted from the disk for good. " +
                if (movie) "The movie stays in your list as missing, so it may download again." else "The show stays in your list with ${if (files.size == 1) "it" else "them"} missing, so ${if (files.size == 1) "it" else "they"} may download again.",
            "Delete", danger = true, no = if (files.size == 1) "Keep it" else "Keep them", onDismiss = { asked = null },
        ) { delete(files) }
    }
}

/** What is in a movie's file: its picture, sound and subtitles. */
private fun insideFile(item: MediaItem): List<Pair<String, String>> {
    val mi = item.raw.obj("movieFile")?.obj("mediaInfo") ?: return emptyList()
    fun word(k: String) = (mi[k] as? kotlinx.serialization.json.JsonPrimitive)?.content?.takeIf { it.isNotBlank() && it != "0" && it != "null" }
    fun names(k: String) = word(k)?.split("/", ",")?.map { it.trim() }?.filter { it.isNotEmpty() && it != "und" }?.distinct()?.map { java.util.Locale.forLanguageTag(it).getDisplayLanguage(java.util.Locale.ENGLISH).ifBlank { it } }.orEmpty()
    val hdr = word("videoDynamicRangeType")?.let { if (it.startsWith("DV")) "Dolby Vision" else it } ?: word("videoDynamicRange")
    val picture = listOfNotNull(word("resolution")?.replace("x", " × "), hdr, word("videoCodec")).joinToString(", ")
    val sound = listOfNotNull(names("audioLanguages").firstOrNull(), word("audioCodec"), word("audioChannels")).joinToString(" ")
    val subs = names("subtitles").let { it.take(3).joinToString(", ") + if (it.size > 3) " and ${it.size - 3} more" else "" }
    return listOf("Picture" to picture, "Sound" to sound, "Subtitles" to subs).filter { it.second.isNotBlank() }
}
