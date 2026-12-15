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
import androidx.compose.foundation.layout.width
import androidx.compose.ui.unit.sp
import dev.arrhub.api.ArrClient
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

private val dayFormat = DateTimeFormatter.ofPattern("EEEE, MMM d")
private val timeFormat = DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT)
private val rangeFormat = DateTimeFormatter.ofPattern("MMM d")
private val weekdayFormat = DateTimeFormatter.ofPattern("EEE")

/** Two-week agenda starting today, with arrows to move a week at a time. */
@Composable
fun CalendarScreen(client: ArrClient) {
    var startEpochDay by rememberSaveable { mutableLongStateOf(LocalDate.now().toEpochDay()) }
    val start = LocalDate.ofEpochDay(startEpochDay)
    val end = start.plusDays(13)
    val loader = rememberLoader(client, startEpochDay) { client.calendar(start, end) }

    Column {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { startEpochDay -= 7 }) { Icon(dev.arrhub.ui.Glyph.Back, "Previous week") }
            Text(
                "${start.format(rangeFormat)} – ${end.format(rangeFormat)}",
                style = MaterialTheme.typography.titleMedium,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                maxLines = 1,
                modifier = Modifier.weight(1f),
            )
            IconButton(onClick = { startEpochDay += 7 }) { Icon(dev.arrhub.ui.Glyph.ChevronRight, "Next week") }
        }
        LoadContent(loader) { entries ->
            if (entries.isEmpty()) EmptyBox("Nothing monitored is due in these two weeks.", dev.arrhub.ui.Glyph.Calendar)
            else LazyColumn(contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 16.dp)) {
                // Grouped by week as in the mockup ("This week", "Next week"); each row carries its own day.
                val thisWeek = LocalDate.now().with(java.time.temporal.WeekFields.of(java.util.Locale.getDefault()).dayOfWeek(), 1)
                entries.groupBy { it.date.with(java.time.temporal.WeekFields.of(java.util.Locale.getDefault()).dayOfWeek(), 1) }.forEach { (week, day) ->
                    item(key = "h$week") {
                        SectionLabel(
                            when (week) {
                                thisWeek -> "This week"
                                thisWeek.plusWeeks(1) -> "Next week"
                                else -> "Week of ${week.format(rangeFormat)}"
                            },
                            Modifier.padding(start = 20.dp, end = 20.dp, top = 20.dp, bottom = 8.dp),
                        )
                    }
                    items(day) { e ->
                        val date = e.date
                        // Day column (weekday over date), then the title and detail; a hairline under each.
                        Column(Modifier.padding(horizontal = 20.dp)) {
                            Row(Modifier.fillMaxWidth().tvFocusable().padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                                Column(Modifier.width(44.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                                    Text(date.format(weekdayFormat), style = MaterialTheme.typography.labelMedium.copy(fontSize = 12.sp), color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                                    Text("${date.dayOfMonth}", style = MaterialTheme.typography.titleLarge.copy(fontSize = 20.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold), maxLines = 1)
                                }
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text(e.title, style = MaterialTheme.typography.titleMedium.copy(fontSize = 16.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold), maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                                    val time = e.time?.atZone(ZoneId.systemDefault())?.format(timeFormat)
                                        ?.let { if (date == LocalDate.now()) "Today $it" else it }
                                    Text(
                                        listOfNotNull(e.detail.ifBlank { null }, if (e.hasFile) "Downloaded" else time).joinToString(" · "),
                                        style = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.sp),
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            androidx.compose.material3.HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        }
                    }
                }
            }
        }
    }
}
