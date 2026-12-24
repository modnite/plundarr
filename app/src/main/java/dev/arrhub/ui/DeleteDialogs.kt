package dev.arrhub.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.WarningAmber
import dev.arrhub.ui.AlertDialog
import dev.arrhub.ui.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import dev.arrhub.ui.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.arrhub.api.long
import dev.arrhub.api.obj
import androidx.compose.foundation.layout.heightIn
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

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text(if (n == 1) "Remove ${items[0].title}?" else "Remove $n $what?") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (n > 1) {
                    Text(
                        items.take(4).joinToString("\n") { "• " + it.title } + if (n > 4) "\n• and ${n - 4} more" else "",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
                // The mockup: one grey line saying what happens, then two switch lines.
                Text(
                    if (deleteFiles) "Video files and folders are permanently deleted."
                    else "${if (n == 1) "It" else "They"}'ll be removed from ${client.service.displayName}. Files stay on disk, and Jellyfin keeps them.",
                    style = MaterialTheme.typography.bodyMedium.copy(fontSize = 15.sp),
                    color = MaterialTheme.colorScheme.subText,
                    modifier = Modifier.padding(bottom = 8.dp),
                )
                val size = items.sumOf { it.raw.long("sizeOnDisk") ?: it.raw.obj("statistics")?.long("sizeOnDisk") ?: 0L }
                OptionRow(
                    checked = deleteFiles, onChange = { deleteFiles = it }, enabled = !busy,
                    title = "Delete files from disk",
                    detail = if (size > 0) formatBytesPublic(size) else null,
                    divider = true,
                )
                OptionRow(
                    checked = exclude, onChange = { exclude = it }, enabled = !busy,
                    title = "Don't add again from lists",
                )
                if (busy && n > 1) Text("Removing $done of $n…", style = MaterialTheme.typography.labelMedium)
                error?.let { Text(it, color = err, style = MaterialTheme.typography.bodySmall) }
            }
        },
        confirmButton = {
            Button(
                enabled = !busy,
                colors = ButtonDefaults.buttonColors(containerColor = err, contentColor = MaterialTheme.colorScheme.onError),
                contentPadding = ButtonPadding,
                onClick = {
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
                },
            ) { ButtonLabel(if (busy) "Removing…" else if (deleteFiles) "Delete with files" else "Remove") }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = onDismiss, contentPadding = TextButtonPadding) { ButtonLabel("Cancel") } },
    )
}

@Composable
private fun OptionRow(
    checked: Boolean, onChange: (Boolean) -> Unit, enabled: Boolean, title: String, detail: String? = null, divider: Boolean = false,
) {
    Column {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 64.dp).softTap(Modifier.clickable(enabled = enabled) { onChange(!checked) }),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(title, style = MaterialTheme.typography.bodyLarge.copy(fontSize = 16.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Medium))
                if (detail != null) Text(detail, style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            AppSwitch(checked = checked, onCheckedChange = onChange, enabled = enabled)
        }
        if (divider) androidx.compose.material3.HorizontalDivider(thickness = 1.dp, color = MaterialTheme.colorScheme.outlineVariant)
    }
}

/**
 * Lists a movie's or show's files on disk. Single episode files, whole seasons, or the movie file
 * can be deleted; the item stays in the library (and will show as missing).
 */
@Composable
fun MediaFilesDialog(client: ArrClient, item: MediaItem, onDismiss: () -> Unit) {
    val loader = rememberLoader(client, item.id) { client.mediaFiles(item) }
    var confirm by remember { mutableStateOf<Pair<String, List<MediaFile>>?>(null) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    val err = MaterialTheme.colorScheme.error

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Files · ${item.title}", maxLines = 1, overflow = TextOverflow.Ellipsis) },
        text = {
            Column(Modifier.heightIn(max = 460.dp)) {
                message?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary) }
                LoadContent(loader) { files ->
                    if (files.isEmpty()) Text("No files on disk.", style = MaterialTheme.typography.bodyMedium)
                    else LazyColumn {
                        val seasons = files.groupBy { it.season }
                        seasons.forEach { (season, list) ->
                            if (season != null) item(key = "s$season") {
                                Row(Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        (if (season == 0) "Specials" else "Season $season") + " · ${list.size} file" + (if (list.size == 1) "" else "s") +
                                            " · " + formatBytesPublic(list.sumOf { it.size }),
                                        style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f),
                                    )
                                    TextButton(
                                        enabled = !busy, contentPadding = TextButtonPadding,
                                        onClick = { confirm = (if (season == 0) "all specials" else "all of season $season") to list },
                                    ) { ButtonLabel("Delete season", color = err) }
                                }
                                HorizontalDivider()
                            }
                            items(list, key = { "f" + it.id }) { f ->
                                Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Column(Modifier.weight(1f)) {
                                        Text(f.label, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                        Text(
                                            listOfNotNull(f.quality, formatBytesPublic(f.size)).joinToString(" · "),
                                            style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                    IconButton(enabled = !busy, onClick = { confirm = f.label to listOf(f) }) {
                                        Icon(dev.arrhub.ui.Glyph.Trash, "Delete file", tint = err)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss, contentPadding = TextButtonPadding) { ButtonLabel("Done") } },
    )

    confirm?.let { (what, files) ->
        AlertDialog(
            onDismissRequest = { if (!busy) confirm = null },
            icon = { Icon(dev.arrhub.ui.Glyph.Warning, null, tint = err) },
            title = { Text(if (files.size == 1) "Delete this file?" else "Delete ${files.size} files?") },
            text = {
                Text(
                    "$what will be permanently deleted from disk (${formatBytesPublic(files.sumOf { it.size })}). " +
                        "${item.title} stays in ${client.service.displayName} and will show as missing, so it may be downloaded again if monitored.",
                )
            },
            confirmButton = {
                Button(
                    enabled = !busy, contentPadding = ButtonPadding,
                    colors = ButtonDefaults.buttonColors(containerColor = err, contentColor = MaterialTheme.colorScheme.onError),
                    onClick = {
                        busy = true
                        dev.arrhub.jellyfin.AppScope.launch {
                            val failed = client.deleteMediaFiles(files.map { it.id })
                            busy = false; confirm = null
                            message = if (failed.isEmpty()) "Deleted ${files.size} file" + (if (files.size == 1) "." else "s.")
                            else "Couldn't delete ${failed.size} of ${files.size}: ${failed.values.first()}"
                            if (failed.size < files.size) LibraryRefresh.request(client.service)
                            loader.reload()
                        }
                    },
                ) { ButtonLabel(if (busy) "Deleting…" else "Delete") }
            },
            dismissButton = { TextButton(enabled = !busy, onClick = { confirm = null }, contentPadding = TextButtonPadding) { ButtonLabel("Cancel") } },
        )
    }
}
