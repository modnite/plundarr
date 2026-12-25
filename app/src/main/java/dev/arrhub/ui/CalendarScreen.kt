package dev.arrhub.ui

import androidx.compose.foundation.background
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
import androidx.compose.runtime.remember
import androidx.compose.foundation.clickable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import dev.arrhub.api.ArrClient
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

private val dayFormat = DateTimeFormatter.ofPattern("EEEE, MMM d")
private val timeFormat = DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT)
private val rangeFormat = DateTimeFormatter.ofPattern("MMM d")
private val weekdayFormat = DateTimeFormatter.ofPattern("EEE")

/** What is due, from every server, and the servers that didn't answer. */
private data class Agenda(val entries: List<dev.arrhub.api.CalendarEntry>, val unreachable: List<String>)

/** Two-week agenda starting today, movies and shows together, with arrows to move a week at a time. */
@Composable
fun CalendarScreen(clients: List<ArrClient>, refresh: Int = 0, onOpen: ((ArrClient, dev.arrhub.api.MediaItem) -> Unit)? = null) {
    // Tapping a row opens its title: here, or where [onOpen] shows it (the TV).
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val say = rememberSay()
    var title by remember(clients) { androidx.compose.runtime.mutableStateOf<Pair<ArrClient, dev.arrhub.api.MediaItem>?>(null) }
    val open: (dev.arrhub.api.CalendarEntry) -> Unit = { e ->
        val client = clients.firstOrNull { it.service == e.service }
        if (client != null && e.titleId != null) scope.launch {
            try { client.title(e.titleId).let { if (onOpen != null) onOpen(client, it) else title = client to it } }
            catch (x: kotlinx.coroutines.CancellationException) { throw x }
            catch (x: Exception) { say("Couldn't open ${e.title}: ${x.message ?: "unknown error"}") }
        }
    }
    title?.let { (client, item) -> LibraryTitlePage(client, item, { title = null }) }
    var startEpochDay by rememberSaveable { mutableLongStateOf(LocalDate.now().toEpochDay()) }
    val start = LocalDate.ofEpochDay(startEpochDay)
    val end = start.plusDays(13)
    val loader = rememberLoader(clients, startEpochDay, refresh) {
        kotlinx.coroutines.coroutineScope {
            val asked = clients.map { c -> c to async { runCatching { c.calendar(start, end) } } }.map { (c, d) -> c to d.await() }
            // Nothing answered: say so. One of two answered: show it, and name the other.
            if (asked.all { it.second.isFailure }) throw asked.first().second.exceptionOrNull()!!
            Agenda(
                asked.flatMap { it.second.getOrDefault(emptyList()) }.sortedWith(compareBy({ it.date }, { it.time ?: java.time.Instant.MAX }, { it.title.lowercase() })),
                asked.filter { it.second.isFailure }.map { it.first.service.displayName },
            )
        }
    }

    if (dev.arrhub.tv.LocalIsTv.current) {
        TvCalendar(loader, if (start == LocalDate.now()) "Coming up" else "Coming up · ${start.format(rangeFormat)} – ${end.format(rangeFormat)}", open) { startEpochDay += it }
        return
    }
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
        LoadContent(loader) { agenda ->
            val entries = agenda.entries
            agenda.unreachable.forEach { UnreachableLabel(it, 0L, Modifier.padding(horizontal = 20.dp, vertical = 4.dp)) }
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
                        Column(Modifier.softTap(Modifier.clickable { open(e) }).padding(horizontal = 20.dp)) {
                            Row(Modifier.fillMaxWidth().padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                                Column(Modifier.width(44.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                                    Text(date.format(weekdayFormat), style = MaterialTheme.typography.labelMedium.copy(fontSize = 12.sp), color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                                    Text("${date.dayOfMonth}", style = MaterialTheme.typography.titleLarge.copy(fontSize = 20.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold), maxLines = 1)
                                }
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text(e.title, Modifier.fitWidth(0.7f, orWrap = true), style = MaterialTheme.typography.titleMedium.copy(fontSize = 16.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold), maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                                    val time = e.time?.atZone(ZoneId.systemDefault())?.format(timeFormat)
                                        ?.let { if (date == LocalDate.now()) "Today $it" else it }
                                    Text(
                                        listOfNotNull(e.detail.ifBlank { null }, if (e.hasFile) "Downloaded" else time).joinToString(" · "),
                                        style = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.sp),
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.fitWidth(), maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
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

/** The calendar on a TV: its label with the two week arrows, then a row for each day something is due. */
@Composable
private fun TvCalendar(loader: Loader<Agenda>, label: String, open: (dev.arrhub.api.CalendarEntry) -> Unit, move: (Long) -> Unit) {
    val cs = MaterialTheme.colorScheme
    Column {
        Row(Modifier.fillMaxWidth().padding(horizontal = 9.dp).height(33.dp), verticalAlignment = Alignment.CenterVertically) {
            dev.arrhub.tv.ui.TvLabel(label, Modifier.weight(1f))
            listOf(Triple(dev.arrhub.ui.Glyph.Back, "Previous week", -7L), Triple(dev.arrhub.ui.Glyph.ChevronRight, "Next week", 7L)).forEach { (icon, name, days) ->
                dev.arrhub.tv.ui.FocusBox({ move(days) }, Modifier.padding(start = 6.dp), androidx.compose.foundation.shape.RoundedCornerShape(8.dp)) { focused ->
                    androidx.compose.foundation.layout.Box(Modifier.size(33.dp).background(if (focused) androidx.compose.ui.graphics.Color.Transparent else cs.surfaceContainerHigh, androidx.compose.foundation.shape.RoundedCornerShape(8.dp)), contentAlignment = Alignment.Center) { Icon(icon, name, Modifier.size(16.5.dp)) }
                }
            }
        }
        LoadContent(loader) { agenda ->
            if (agenda.entries.isEmpty()) EmptyBox("Nothing monitored is due in these two weeks.", dev.arrhub.ui.Glyph.Calendar)
            else LazyColumn(contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 36.dp)) {
                items(agenda.unreachable) { UnreachableLabel(it, 0L, Modifier.padding(vertical = 4.dp)) }
                items(agenda.entries) { e ->
                    Row(Modifier.fillMaxWidth().clickable { open(e) }.height(66.5.dp).padding(horizontal = 9.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        SlimText("${e.date.format(weekdayFormat)} ${e.date.dayOfMonth}", 15.sp, FontWeight.Medium, cs.onSurfaceVariant, modifier = Modifier.width(56.dp), fit = true)
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.5.dp)) {
                            SlimText(e.title, 15.sp, FontWeight.SemiBold)
                            SlimText(dueText(e), 12.sp, FontWeight.Medium, cs.onSurfaceVariant, fit = true)
                        }
                    }
                    androidx.compose.material3.HorizontalDivider(Modifier.padding(horizontal = 9.dp), thickness = 1.dp, color = cs.outlineVariant)
                }
            }
        }
    }
}

/** "S02E08 · Today 9:00 PM", or "Downloaded" once it is there. */
private fun dueText(e: dev.arrhub.api.CalendarEntry): String {
    val time = e.time?.atZone(ZoneId.systemDefault())?.format(timeFormat)?.let { if (e.date == LocalDate.now()) "Today $it" else it }
    return listOfNotNull(e.detail.ifBlank { null }, if (e.hasFile) "Downloaded" else time).joinToString(" · ")
}
