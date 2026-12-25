package dev.arrhub.tv.ui

import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import dev.arrhub.tv.tvTextInput
import dev.arrhub.ui.AppSheet
import dev.arrhub.ui.MainButton
import dev.arrhub.ui.MessagePage
import dev.arrhub.ui.SlimRow
import dev.arrhub.ui.glass
import dev.arrhub.ui.tileStatus
import androidx.compose.material.icons.filled.SearchOff
import androidx.compose.foundation.background
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.Tv
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.font.FontWeight
import dev.arrhub.ui.Glyph
import dev.arrhub.ui.Load
import dev.arrhub.ui.SlimText
import dev.arrhub.api.ArrClient
import dev.arrhub.api.MediaItem
import dev.arrhub.auth.ArrService
import dev.arrhub.tv.PendingSearch
import dev.arrhub.tv.SearchRequest
import dev.arrhub.tv.VoiceListeningDialog
import dev.arrhub.tv.rememberVoiceInput
import dev.arrhub.ui.EmptyBox
import dev.arrhub.ui.LoadContent
import dev.arrhub.ui.rememberLoader

/**
 * What the Search page was showing. Kept by TvHome, not inside TvSearch: opening a result replaces the
 * page with the details screen, and coming back must show the same results with the remote on the
 * poster that was opened (rememberSaveable alone is dropped when the page leaves the screen).
 */
class TvSearchState {
    var term by mutableStateOf("")
    var submitted by mutableStateOf("")
    /** Key of the result last opened; focus returns there. Plain field: only read when the page opens. */
    var openedKey: String? = null
    /** Picking several results to add. */
    val picks = dev.arrhub.ui.Picks()
    internal val first = FocusRequester()
    /** The first result of all, and whether the remote should still go to it: a new search has just been asked for. */
    internal val top = FocusRequester()
    internal var landing = false
    private val cache = HashMap<ArrService, Pair<String, List<MediaItem>>>()
    fun cached(s: ArrService, q: String) = cache[s]?.takeIf { it.first == q }?.second
    fun store(s: ArrService, q: String, list: List<MediaItem>) { cache[s] = q to list }
    /** After an add: the next visit asks again, so the title says it is in the library. */
    fun forget(s: ArrService) { cache.remove(s) }
    fun search(text: String) { term = text; submitted = text.trim(); openedKey = null; landing = submitted.isNotEmpty() }
}

private fun resultKey(s: ArrService, m: MediaItem) = "$s:${m.id ?: 0}:${m.title}:${m.year ?: 0}"

private typealias Hit = Pair<ArrClient, MediaItem>

/**
 * Search to add, over every server at once: say a name, or type it with the on-screen keyboard. What you already have is
 * at the left, what can be added at the right, movies and shows together with the best matches first.
 */
@Composable
fun TvSearch(
    clients: Map<ArrService, ArrClient>,
    state: TvSearchState = remember { TvSearchState() },
    takeFocus: Boolean = true,
    onOpen: (ArrClient, MediaItem) -> Unit,
) {
    val focus = LocalFocusManager.current
    val entry = remember { FocusRequester() }
    val restore = remember { FocusRequester() }
    val typing = remember { dev.arrhub.tv.TvTyping() }
    val picks = state.picks
    var asking by remember { mutableStateOf(false) }
    var adding by remember { mutableStateOf<List<Pair<ArrClient, List<MediaItem>>>>(emptyList()) }
    var addOne by remember { mutableStateOf<Hit?>(null) }
    val voice = rememberVoiceInput("Say a title") { text -> state.search(text); focus.clearFocus() }
    val say = dev.arrhub.ui.rememberSay()
    val pending by PendingSearch.request.collectAsState()
    LaunchedEffect(pending) {
        when (val r = pending) {
            is SearchRequest.Query -> { PendingSearch.consume(); state.search(r.text) }
            SearchRequest.Listen -> { PendingSearch.consume(); voice.start?.invoke() }
            null -> {}
        }
    }
    VoiceListeningDialog(voice)
    if (asking) AppSheet({ asking = false }, "Search") { sheet ->
        SlimRow("Say a name", { sheet.close { voice.start?.invoke() } }, Modifier.focusRequester(sheet.start), glyph = Glyph.Mic)
        SlimRow("Type it", { sheet.close { typing.start() } }, glyph = Glyph.Search)
    }

    Column(Modifier.fillMaxSize()) {
        val submitted = state.submitted
        if (!picks.on) SearchField(
            state.term, { state.term = it }, Modifier.padding(start = TvDims.edge, end = TvDims.edge, top = 15.dp).then(if (submitted.isBlank()) Modifier else Modifier.focusRequester(entry)),
            hint = if (voice.start != null) "Press OK to type or speak" else "Press OK to type", typing = typing,
            press = if (voice.start != null) ({ asking = true }) else null,
        ) { state.search(state.term); focus.clearFocus() }
        // Say it or type it: the two ways in, while there is nothing to show.
        val ways: @Composable () -> Unit = {
            voice.start?.let { MainButton("Say a name", it, Modifier.focusRequester(entry), icon = Glyph.Mic) }
            MainButton(if (submitted.isBlank()) "Type a name" else "Type again", { typing.start() }, if (voice.start == null) Modifier.focusRequester(entry) else Modifier, icon = Glyph.Search)
        }
        if (submitted.isBlank()) {
            MessagePage("What do you want to watch?", if (voice.start != null) "Say the name of a movie or a show, or type it." else "Type the name of a movie or a show.", Modifier.padding(top = 46.dp), buttons = ways)
            return@Column
        }
        val found = clients.map { (service, client) ->
            androidx.compose.runtime.key(service) {
                val l = rememberLoader(client, submitted) { state.cached(service, submitted) ?: client.lookup(submitted).also { state.store(service, submitted, it) } }
                Triple(client, l.state) { l.reload() }
            }
        }
        val lists = found.map { (c, st, _) -> (st as? Load.Ok)?.value.orEmpty().map { c to it } }
        val all = (0 until (lists.maxOfOrNull { it.size } ?: 0)).flatMap { n -> lists.mapNotNull { it.getOrNull(n) } }
        // What can be picked: everything found that isn't in the library yet.
        val (mine, free) = all.partition { it.second.inLibrary }
        val chosen = free.filter { (c, m) -> resultKey(c.service, m) in picks }
        androidx.compose.runtime.SideEffect {
            val keys = free.map { (c, m) -> resultKey(c.service, m) as Any }
            if (picks.there != keys) picks.there = keys
            if (picks.on) picks.actions = listOf(dev.arrhub.ui.BulkAction(Glyph.Download, if (chosen.isEmpty()) "Add" else if (chosen.size == 1) "Add 1 title" else "Add ${chosen.size} titles") {
                adding = chosen.groupBy({ it.first }, { it.second }).toList(); picks.stop()
            })
        }
        val again = { c: ArrClient -> state.forget(c.service); found.firstOrNull { it.first == c }?.third?.invoke(); Unit }
        val answered = found.none { it.second is Load.Loading }
        // A new search ends on what it found, not up in the menu where the closed keyboard leaves the remote.
        LaunchedEffect(submitted, answered) {
            if (answered && state.landing) { state.landing = false; repeat(2) { kotlinx.coroutines.delay(90); runCatching { (if (all.isEmpty()) entry else state.top).requestFocus() } } }
        }
        dev.arrhub.ui.AddManyDialogs(adding, { adding = adding.drop(1) }, onDone = again)
        addOne?.let { (c, m) -> dev.arrhub.ui.AddTitleDialog(c, m, onDismiss = { addOne = null }) { msg -> addOne = null; again(c); say(msg) } }
        val top = (mine.firstOrNull() ?: free.firstOrNull())?.let { (c, m) -> resultKey(c.service, m) }
        // Back from a title: the remote lands on the one that was opened.
        LaunchedEffect(Unit) { if (takeFocus && state.openedKey != null) { kotlinx.coroutines.delay(80); runCatching { restore.requestFocus() } } }
        fun open(h: Hit) { state.openedKey = resultKey(h.first.service, h.second); onOpen(h.first, h.second) }
        fun spot(h: Hit): Modifier {
            val key = resultKey(h.first.service, h.second)
            return (if (key == state.openedKey) Modifier.focusRequester(restore) else Modifier).then(if (key == top) Modifier.focusRequester(state.top) else Modifier)
        }
        fun kind(h: Hit) = listOfNotNull(h.second.year?.takeIf { it > 0 }?.toString(), if (h.first.service == ArrService.RADARR) "Movie" else "Show").joinToString(" \u00B7 ")
        if (picks.on) {
            LaunchedEffect(Unit) { kotlinx.coroutines.delay(80); runCatching { state.first.requestFocus() } }
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = TvDims.edge, end = TvDims.edge, top = 10.dp, bottom = 40.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                itemsIndexed(free.chunked(6)) { i, line ->
                    Row(horizontalArrangement = Arrangement.spacedBy(TvDims.gap)) {
                        line.forEachIndexed { n, h ->
                            val key = resultKey(h.first.service, h.second)
                            PosterCard(h.second, { picks.toggle(key) }, if (i == 0 && n == 0) Modifier.focusRequester(state.first) else Modifier, badge = { dev.arrhub.ui.TvPickMark(picks, key) }, status = kind(h))
                        }
                    }
                }
            }
            return@Column
        }
        found.forEach { (c, st, reload) ->
            if (st is Load.Failed) Row(Modifier.padding(start = TvDims.edge, end = TvDims.edge, top = 14.dp), horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
                SlimText("Can't search ${c.service.displayName}: ${st.message}", 16.sp, FontWeight.Medium, modifier = Modifier.weight(1f, fill = false), maxLines = 2)
                TvButton("Try again", reload, icon = Glyph.Restart)
            }
        }
        when {
            all.isEmpty() && !answered -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { androidx.compose.material3.CircularProgressIndicator() }
            all.isEmpty() -> if (found.any { it.second is Load.Ok }) MessagePage("No movie or show by that name", if (voice.start != null) "Check the spelling, or say the name instead." else "Check the spelling and try again.", Modifier.padding(top = 46.dp), buttons = ways)
            else -> Row(Modifier.fillMaxSize().padding(top = 14.dp)) {
                if (mine.isNotEmpty()) Column(Modifier.width(485.dp)) {
                    Box(Modifier.height(48.dp).padding(start = TvDims.edge), contentAlignment = Alignment.CenterStart) { TvLabel("In your library") }
                    LazyColumn(Modifier.fillMaxSize(), state = rememberLazyListState(mine.indexOfFirst { resultKey(it.first.service, it.second) == state.openedKey }.coerceAtLeast(0)), contentPadding = PaddingValues(start = TvDims.edge - 7.dp, bottom = 40.dp), verticalArrangement = Arrangement.spacedBy(0.dp)) {
                        items(mine) { h -> Owned(h.second, listOfNotNull(h.second.year?.takeIf { it > 0 }?.toString(), tileStatus(h.second, null, null, null).ifBlank { null }).joinToString(" \u00B7 "), spot(h)) { open(h) } }
                    }
                }
                if (free.isNotEmpty()) Column(Modifier.weight(1f)) {
                    val left = if (mine.isEmpty()) TvDims.edge else 15.dp
                    Row(Modifier.fillMaxWidth().height(48.dp).padding(start = left, end = TvDims.edge), verticalAlignment = Alignment.CenterVertically) {
                        TvLabel("Not in your library", Modifier.weight(1f))
                        if (free.size > 1) dev.arrhub.ui.TvSelectButton(picks)
                    }
                    LazyColumn(Modifier.fillMaxSize(), state = rememberLazyListState(free.indexOfFirst { resultKey(it.first.service, it.second) == state.openedKey }.coerceAtLeast(0)), contentPadding = PaddingValues(start = left - 7.dp, end = TvDims.edge - 7.dp, bottom = 40.dp)) {
                        items(free) { h -> Addable(h.second, kind(h), spot(h), { open(h) }) { addOne = h } }
                    }
                }
            }
        }
    }
    // Only when opened by the remote's search button, not while browsing the menu or when coming back to a result.
    LaunchedEffect(Unit) { if (takeFocus && state.openedKey == null) runCatching { entry.requestFocus() } }
}

/** The field across the page: what was asked, and white with how to change it while the remote is on it. */
@Composable
private fun SearchField(value: String, onValue: (String) -> Unit, modifier: Modifier, hint: String, typing: dev.arrhub.tv.TvTyping, press: (() -> Unit)?, onSearch: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    val source = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    val focused by source.collectIsFocusedAsState()
    val fill = dev.arrhub.tv.tvHighlight(cs)
    val ink = if (!focused) cs.onSurface else if (fill.luminance() > 0.5f) Color(0xFF0A0A0A) else Color.White
    val quiet = if (!focused) cs.onSurfaceVariant else ink.copy(alpha = 0.7f)
    val style = MaterialTheme.typography.bodyLarge.copy(color = ink, fontSize = 21.sp, fontWeight = FontWeight.Medium)
    val shape = RoundedCornerShape(18.dp)
    androidx.compose.foundation.text.BasicTextField(
        value, onValue, modifier.fillMaxWidth().height(60.dp).tvTextInput(source, press?.let { p -> { _ -> p() } }, typing), interactionSource = source, singleLine = true, textStyle = style,
        cursorBrush = androidx.compose.ui.graphics.SolidColor(ink),
        keyboardOptions = dev.arrhub.tv.tvKeyboard(androidx.compose.foundation.text.KeyboardOptions(imeAction = androidx.compose.ui.text.input.ImeAction.Search)),
        keyboardActions = androidx.compose.foundation.text.KeyboardActions(onSearch = { onSearch() }),
        decorationBox = { inner ->
            Row(Modifier.fillMaxSize().then(if (focused) Modifier.background(fill, shape) else Modifier.glass(shape)).padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                Icon(Glyph.Search, null, Modifier.size(23.dp), tint = ink)
                Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                    if (value.isEmpty()) SlimText("Movie or show", 21.sp, FontWeight.Medium, quiet)
                    inner()
                }
                if (focused) SlimText(hint, 15.sp, FontWeight.Normal, quiet)
            }
        },
    )
}

/** What a row's text looks like on and off the remote. */
@Composable
private fun ink(focused: Boolean): Pair<Color, Color> {
    val cs = MaterialTheme.colorScheme
    val dark = dev.arrhub.tv.tvHighlight(cs).luminance() > 0.5f
    return if (!focused) cs.onSurface to cs.onSurfaceVariant else if (dark) Color(0xFF0A0A0A) to Color(0xFF444444) else Color.White to Color(0xFFD2D2D6)
}

@Composable
private fun Owned(m: MediaItem, line: String, modifier: Modifier, onClick: () -> Unit) = FocusBox(onClick, modifier.fillMaxWidth(), clipContent = false, plain = true) { focused ->
    val (ink, quiet) = ink(focused)
    Row(Modifier.fillMaxWidth().then(if (focused) Modifier.background(dev.arrhub.tv.tvHighlight(MaterialTheme.colorScheme), RoundedCornerShape(16.dp)) else Modifier).padding(horizontal = 7.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.clip(RoundedCornerShape(10.dp))) { BakedImage(m.posterUrl, 62.dp, 93.dp, if (focused) 0.dp else 10.dp) }
        Column(Modifier.weight(1f).padding(start = 18.dp, end = 10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            dev.arrhub.ui.SlidingName(m.title, 20.sp, color = ink, weight = FontWeight.Medium, run = focused)
            SlimText(line, 16.sp, FontWeight.Normal, quiet, fit = true)
        }
    }
}

/** A title you don't have: OK on it opens its page, the button beside its picture adds it. */
@Composable
private fun Addable(m: MediaItem, line: String, modifier: Modifier, onOpen: () -> Unit, onAdd: () -> Unit) {
    val row = remember { FocusRequester() }
    val add = remember { FocusRequester() }
    Box {
        FocusBox(onOpen, modifier.fillMaxWidth().focusRequester(row).focusProperties { right = add }, clipContent = false, plain = true) { focused ->
            val (ink, quiet) = ink(focused)
            Row(Modifier.fillMaxWidth().then(if (focused) Modifier.background(dev.arrhub.tv.tvHighlight(MaterialTheme.colorScheme), RoundedCornerShape(16.dp)) else Modifier).padding(7.dp)) {
                Box(Modifier.clip(RoundedCornerShape(12.dp))) { BakedImage(m.posterUrl, 90.dp, 135.dp, if (focused) 0.dp else 12.dp) }
                Column(Modifier.weight(1f).padding(start = 18.dp, top = 13.dp, end = 10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    dev.arrhub.ui.SlidingName(m.title, 20.sp, color = ink, weight = FontWeight.Medium, run = focused)
                    SlimText(line, 16.sp, FontWeight.Normal, quiet, fit = true)
                }
            }
            if (focused) Box(Modifier.padding(start = 115.dp, top = 80.dp).size(96.dp, 48.dp).background(ink.copy(alpha = 0.12f), RoundedCornerShape(13.dp)))
        }
        val inside = Modifier.padding(start = 115.dp, top = 80.dp)
        Box(inside) { TvButton("Add", onAdd, Modifier.width(96.dp).focusRequester(add).focusProperties { left = row }, icon = Glyph.Download, height = 48.dp) }
    }
}
