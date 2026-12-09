package dev.arrhub.ui

import androidx.compose.material.icons.filled.EventAvailable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.arrhub.api.ArrClient
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

private val dayFormat = DateTimeFormatter.ofPattern("EEEE, MMM d")
private val timeFormat = DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT)
private val rangeFormat = DateTimeFormatter.ofPattern("MMM d")

/** Two-week agenda starting today, with arrows to move a week at a time. */
@Composable
fun CalendarScreen(client: ArrClient) {
    var startEpochDay by rememberSaveable { mutableLongStateOf(LocalDate.now().toEpochDay()) }
    val start = LocalDate.ofEpochDay(startEpochDay)
    val end = start.plusDays(13)
    val loader = rememberLoader(client, startEpochDay) { client.calendar(start, end) }

    Column {
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { startEpochDay -= 7 }) { Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, "Previous week") }
            Text(
                "${start.format(rangeFormat)} – ${end.format(rangeFormat)}",
                style = MaterialTheme.typography.titleMedium,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                maxLines = 1,
                modifier = Modifier.weight(1f),
            )
            IconButton(onClick = { startEpochDay += 7 }) { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, "Next week") }
        }
        LoadContent(loader) { entries ->
            if (entries.isEmpty()) EmptyBox("Nothing monitored is due in these two weeks.", androidx.compose.material.icons.Icons.Filled.EventAvailable)
            else LazyColumn(contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 16.dp)) {
                entries.groupBy { it.date }.forEach { (date, day) ->
                    item(key = "h$date") {
                        Text(
                            if (date == LocalDate.now()) "Today" else date.format(dayFormat),
                            style = MaterialTheme.typography.labelLarge,
                            color = client.service.accent(),
                            modifier = Modifier.padding(start = 16.dp, top = 12.dp, bottom = 4.dp),
                        )
                    }
                    items(day) { e ->
                        Row(Modifier.fillMaxWidth().tvFocusable().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(e.title, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                                val time = e.time?.atZone(ZoneId.systemDefault())?.format(timeFormat)
                                Text(
                                    listOfNotNull(time, e.detail).joinToString(" · "),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                                )
                            }
                            if (e.hasFile) Icon(Icons.Filled.CheckCircle, "Downloaded", Modifier.padding(start = 12.dp), tint = MaterialTheme.colorScheme.primary)
                        }
                    }
                }
            }
        }
    }
}
