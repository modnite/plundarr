package dev.arrhub.ui

import androidx.compose.ui.focus.focusRequester
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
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
fun CalendarScreen(clients: List<ArrClient>, place: TvActivityPlace? = null, onOpen: ((ArrClient, dev.arrhub.api.MediaItem) -> Unit)? = null) {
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
    val own = rememberSaveable { mutableLongStateOf(LocalDate.now().toEpochDay()) }
    var startEpochDay by place?.start ?: own
    val start = LocalDate.ofEpochDay(startEpochDay)
    val end = start.plusDays(13)
    val loader = rememberLoader(clients, startEpochDay) {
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
        TvCalendar(loader, place, open)
        return
    }
    Column {
        Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ActionButton("Earlier", dev.arrhub.ui.Glyph.Back, { startEpochDay -= 7 })
            androidx.compose.foundation.layout.Box(Modifier.weight(1f), contentAlignment = Alignment.Center) { SlimText(weeksFrom(startEpochDay), 16.sp, FontWeight.Medium, fit = true) }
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

/** "25 Dec to 7 Jan": the two weeks from a day. */
internal fun weeksFrom(day: Long) = LocalDate.ofEpochDay(day).let { "${it.format(shortRange)} to ${it.plusDays(13).format(shortRange)}" }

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

/** What comes out, on a TV: two cards across, each with its day at the left and its picture at the right. */
@Composable
private fun TvCalendar(loader: Loader<Agenda>, place: TvActivityPlace?, open: (dev.arrhub.api.CalendarEntry) -> Unit) = LoadContent(loader) { agenda ->
    if (agenda.entries.isEmpty()) MessagePage("Nothing due", "Nothing you follow comes out in these two weeks.", Modifier.fillMaxSize().padding(bottom = 60.dp), dev.arrhub.ui.Glyph.Calendar, scroll = false)
    else androidx.compose.foundation.lazy.grid.LazyVerticalGrid(
        androidx.compose.foundation.lazy.grid.GridCells.Fixed(2), contentPadding = androidx.compose.foundation.layout.PaddingValues(start = 48.dp, end = 48.dp, top = 16.dp, bottom = 40.dp),
        horizontalArrangement = Arrangement.spacedBy(20.dp), verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        items(agenda.unreachable.size, span = { androidx.compose.foundation.lazy.grid.GridItemSpan(2) }) { UnreachableLabel(agenda.unreachable[it], 0L) }
        items(agenda.entries.size) { i ->
            val e = agenda.entries[i]
            val key = "${e.service}:${e.titleId}:${e.date}:${e.detail}"
            val back = androidx.compose.runtime.remember { androidx.compose.ui.focus.FocusRequester() }
            androidx.compose.runtime.LaunchedEffect(Unit) { if (place != null && place.opened == key) { place.opened = null; repeat(2) { kotlinx.coroutines.delay(60); runCatching { back.requestFocus() } } } }
            TvDayCard(e, Modifier.focusRequester(back)) { place?.opened = key; open(e) }
        }
    }
}

@Composable
private fun TvDayCard(e: dev.arrhub.api.CalendarEntry, modifier: Modifier, onClick: () -> Unit) {
    val shape = androidx.compose.foundation.shape.RoundedCornerShape(20.dp)
    dev.arrhub.tv.ui.FocusBox(onClick, modifier.fillMaxWidth().height(174.dp), shape, plain = true) { focused ->
        val ink = if (focused) androidx.compose.ui.graphics.Color(0xFF0A0A0A) else MaterialTheme.colorScheme.onSurface
        Row(Modifier.fillMaxSize().then(if (focused) Modifier.background(dev.arrhub.tv.tvHighlight(MaterialTheme.colorScheme)) else Modifier.glass(shape))) {
            Column(Modifier.weight(1f).fillMaxHeight().padding(start = 20.dp, end = 12.dp, top = 16.dp, bottom = 18.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    SlimText("${e.date.dayOfMonth}", 34.sp, FontWeight.Normal, ink, Modifier.alignByBaseline())
                    SlimText(if (e.date == LocalDate.now()) "Today" else e.date.format(weekdayFormat), 16.sp, FontWeight.Medium, ink, Modifier.alignByBaseline())
                }
                androidx.compose.foundation.layout.Spacer(Modifier.weight(1f))
                SlidingName(e.title, 21.sp, color = ink, weight = FontWeight.Medium, run = focused)
                val time = if (e.hasFile) "On disk" else e.time?.atZone(ZoneId.systemDefault())?.format(timeFormat)
                SlimText(listOfNotNull(e.words ?: e.detail.ifBlank { null }, time).joinToString(" · "), 15.5.sp, FontWeight.Normal, if (focused) androidx.compose.ui.graphics.Color(0xFF444444) else MaterialTheme.colorScheme.subText, Modifier.padding(top = 2.dp), fit = true)
            }
            coil3.compose.AsyncImage(e.picture, null, Modifier.width(216.dp).fillMaxHeight(), contentScale = androidx.compose.ui.layout.ContentScale.Crop, alignment = androidx.compose.ui.BiasAlignment(0f, -0.3f))
        }
    }
}
