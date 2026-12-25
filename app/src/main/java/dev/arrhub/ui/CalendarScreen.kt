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
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.fillMaxSize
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
    title?.let { (client, item) -> LibraryTitlePage(client, item, { title = null }, back = "Calendar") }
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
        Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ActionButton("Earlier", dev.arrhub.ui.Glyph.Back, { startEpochDay -= 7 })
            androidx.compose.foundation.layout.Box(Modifier.weight(1f), contentAlignment = Alignment.Center) { SlimText("${start.format(shortRange)} to ${end.format(shortRange)}", 16.sp, FontWeight.Medium, fit = true) }
            ActionButton("Later", null, { startEpochDay += 7 }, after = dev.arrhub.ui.Glyph.ChevronRight)
        }
        LoadContent(loader) { agenda ->
            if (agenda.entries.isEmpty()) MessagePage("Nothing due", "Nothing you follow comes out in these two weeks.", Modifier.fillMaxSize().padding(bottom = LocalNavSpace.current), dev.arrhub.ui.Glyph.Calendar)
            else LazyColumn(contentPadding = androidx.compose.foundation.layout.PaddingValues(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 16.dp + LocalNavSpace.current), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                items(agenda.unreachable) { UnreachableLabel(it, 0L) }
                items(agenda.entries) { e -> DayCard(e) { open(e) } }
            }
        }
    }
}

private val shortRange = DateTimeFormatter.ofPattern("d MMM")

/** One thing that comes out: the day at the left, then what it is, over its picture. */
@Composable
private fun DayCard(e: dev.arrhub.api.CalendarEntry, onClick: () -> Unit) {
    val white = androidx.compose.ui.graphics.Color.White
    val light = androidx.compose.ui.graphics.Color(0xFFE8E8EC)
    val today = LocalDate.now()
    androidx.compose.foundation.layout.Box(
        Modifier.fillMaxWidth().height(108.dp).clip(androidx.compose.foundation.shape.RoundedCornerShape(20.dp)).background(MaterialTheme.colorScheme.surfaceVariant).clickable(onClick = onClick),
    ) {
        coil3.compose.AsyncImage(e.picture, null, Modifier.matchParentSize(), contentScale = androidx.compose.ui.layout.ContentScale.Crop, alignment = androidx.compose.ui.BiasAlignment(0f, -0.4f))
        androidx.compose.foundation.layout.Box(Modifier.matchParentSize().background(androidx.compose.ui.graphics.Brush.horizontalGradient(0.12f to white.copy(0.87f, 0f, 0f, 0f), 0.45f to white.copy(0.6f, 0f, 0f, 0f), 1f to androidx.compose.ui.graphics.Color.Transparent)))
        Row(Modifier.fillMaxSize().padding(start = 18.dp, end = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.width(70.dp)) {
                SlimText(when (e.date) { today -> "Today"; today.plusDays(1) -> "Tomorrow"; else -> e.date.format(weekdayFormat) }, 15.sp, FontWeight.Medium, light, Modifier.padding(end = 8.dp), fit = true)
                SlimText("${e.date.dayOfMonth}", 30.sp, FontWeight.Normal, white)
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                SlimText(e.title, 20.sp, FontWeight.Medium, white, fit = true)
                val time = if (e.hasFile) "On disk" else e.time?.atZone(ZoneId.systemDefault())?.format(timeFormat)
                SlimText(listOfNotNull(e.words ?: e.detail.ifBlank { null }, time).joinToString(" · "), 15.sp, FontWeight.Normal, light, fit = true)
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
