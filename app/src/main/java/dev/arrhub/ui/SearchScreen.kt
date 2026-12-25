package dev.arrhub.ui

import androidx.compose.material.icons.filled.SearchOff
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import dev.arrhub.api.int
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Search
import dev.arrhub.ui.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import dev.arrhub.ui.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.arrhub.api.AddOptions
import dev.arrhub.api.ArrClient
import dev.arrhub.api.RadarrClient
import dev.arrhub.api.addWithCollection
import dev.arrhub.api.obj
import dev.arrhub.api.str
import dev.arrhub.api.MediaItem
import dev.arrhub.api.QualityProfile
import dev.arrhub.api.RootFolder
import dev.arrhub.tv.PendingSearch
import dev.arrhub.tv.SearchRequest
import dev.arrhub.tv.VoiceListeningDialog
import dev.arrhub.tv.rememberVoiceInput
import dev.arrhub.api.facts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.text.font.FontWeight
import kotlinx.coroutines.launch

/** One server's part of the results. */
private class Found(val client: ArrClient, val state: Load<List<MediaItem>>, val reload: () -> Unit)

/**
 * Search and add, over every server at once: Movies and Shows under their own headings, the field at the
 * bottom. Results you already have say so; the others can be added.
 */
@Composable
fun SearchScreen(clients: List<ArrClient>, library: (ArrClient) -> List<MediaItem>? = { null }) {
    var term by rememberSaveable { mutableStateOf("") }
    var submitted by rememberSaveable { mutableStateOf("") }
    val added = remember(clients) { mutableStateListOf<String>() }
    var adding by remember(clients) { mutableStateOf<Pair<ArrClient, MediaItem>?>(null) }
    var details by remember(clients) { mutableStateOf<Pair<ArrClient, MediaItem>?>(null) }
    // Picking several results to add at once.
    val picks = remember(clients, submitted) { Picks() }
    var addingMany by remember(clients) { mutableStateOf<List<Pair<ArrClient, List<MediaItem>>>>(emptyList()) }
    val snackbar = remember { SnackbarHostState() }
    val focus = LocalFocusManager.current
    val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    // Results are refreshed after an add, so movies added with a collection get ticked straight away.
    val found = clients.map { c ->
        androidx.compose.runtime.key(c.service) {
            val l = rememberLoader(c, submitted) { if (submitted.isBlank()) emptyList() else c.lookup(submitted) }
            Found(c, l.state) { l.reload() }
        }
    }
    fun keyOf(c: ArrClient, i: MediaItem) = c.service.name + i.title + i.year

    // Voice search: the mic in the field, or "search Plundarr for …".
    val voice = rememberVoiceInput("Say a title") { text -> term = text; submitted = text.trim(); focus.clearFocus() }
    val pending by PendingSearch.request.collectAsState()
    LaunchedEffect(pending) {
        when (val r = pending) {
            is SearchRequest.Query -> { PendingSearch.consume(); term = r.text; submitted = r.text.trim() }
            SearchRequest.Listen -> { PendingSearch.consume(); voice.start?.invoke() }
            null -> {}
        }
    }
    VoiceListeningDialog(voice)
    val fieldFocus = remember { androidx.compose.ui.focus.FocusRequester() }
    // Opened from the bar's field: straight to the keyboard (not when it opened to listen, or to show results).
    LaunchedEffect(Unit) { if (term.isEmpty() && pending == null) runCatching { fieldFocus.requestFocus() } }
    val cs = MaterialTheme.colorScheme

    val free = found.flatMap { f -> (f.state as? Load.Ok)?.value.orEmpty().filter { !it.inLibrary && keyOf(f.client, it) !in added }.map { f.client to it } }
    val chosen = free.filter { (c, i) -> keyOf(c, i) in picks }
    val addAll = BulkAction(Glyph.Plus, if (chosen.isEmpty()) "Add" else "Add ${chosen.size}") {
        addingMany = chosen.groupBy({ it.first }, { it.second }).toList()
        picks.stop()
    }
    androidx.compose.runtime.SideEffect { if (picks.on) { picks.there = free.map { (c, i) -> keyOf(c, i) }; picks.actions = listOf(addAll) } }
    androidx.activity.compose.BackHandler(enabled = picks.on) { picks.stop() }

    // Movies and shows together, best matches first: what you have, then what can be added.
    val lists = found.map { f -> (f.state as? Load.Ok)?.value.orEmpty().map { f.client to it } }
    val all = (0 until (lists.maxOfOrNull { it.size } ?: 0)).flatMap { n -> lists.mapNotNull { it.getOrNull(n) } }
    val (mine, others) = all.partition { (c, i) -> i.inLibrary || keyOf(c, i) in added }
    Box(Modifier.fillMaxSize().imePadding()) {
        Column(Modifier.fillMaxSize().readableWidth(960.dp)) {
            if (picks.on) PickHeader(picks, Modifier.statusBarsPadding().padding(start = 20.dp, end = 20.dp, top = 14.dp))
            else {
                ScreenHeader("Search", null) { if (free.size > 1) SelectButton({ focus.clearFocus(); picks.start() }) }
                BarSearchField(
                    term, { term = it; if (it.isEmpty()) { submitted = ""; runCatching { fieldFocus.requestFocus() } } }, Modifier.padding(start = 20.dp, end = 20.dp, top = 12.dp), placeholder = "Movie or show",
                    onSearch = { submitted = term.trim(); focus.clearFocus(); keyboard?.hide() }, onMic = voice.start, focusRequester = fieldFocus,
                )
            }
            val low = Modifier.weight(1f).padding(bottom = LocalNavSpace.current)
            val say: (@Composable () -> Unit)? = voice.start?.let { go -> { MainButton("Say a name", go, Modifier.widthIn(max = 220.dp), icon = Glyph.Mic) } }
            when {
                submitted.isBlank() -> MessagePage("What do you want to watch?", "Type the name of a movie or a show" + (if (say != null) ", or say it." else "."), low, Glyph.Search, buttons = say)
                found.all { it.state is Load.Loading } -> Box(low.fillMaxWidth(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                found.all { (it.state as? Load.Ok)?.value?.isEmpty() == true } ->
                    MessagePage("No movie or show by that name", if (say != null) "Check the spelling, or say the name instead." else "Check the spelling and try again.", low, Glyph.Search, buttons = say)
                else -> LazyColumn(
                    Modifier.weight(1f), contentPadding = androidx.compose.foundation.layout.PaddingValues(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 24.dp + LocalNavSpace.current),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    found.forEach { f ->
                        val st = f.state
                        if (st is Load.Failed) item(key = "f" + f.client.service.name) { SlimRow("Can't search ${f.client.service.displayName}", f.reload, sub = st.message, value = "Try again") }
                        else if (st is Load.Loading) item(key = "l" + f.client.service.name) { ProgressBar(Modifier.fillMaxWidth()) }
                    }
                    if (!picks.on && mine.isNotEmpty()) {
                        item(key = "have") { SlimHeading("In your library", top = 10.dp, bottom = 0.dp) }
                        items(mine) { (c, i) ->
                            val own = library(c)?.firstOrNull { it.id == i.id && i.id != null }
                            val status = (own ?: i.takeIf { it.inLibrary })?.let { tileStatus(it, null, null, null) }?.ifBlank { null } ?: "Added"
                            ResultRow(i, listOfNotNull(i.year?.takeIf { it > 0 }?.toString(), status).joinToString(" · "), 46.dp, 17.5.sp, { details = c to i })
                        }
                    }
                    if (others.isNotEmpty()) {
                        if (!picks.on) item(key = "new") { SlimHeading("Not in your library", top = 10.dp, bottom = 0.dp) }
                        items(others) { (c, i) ->
                            val key = keyOf(c, i)
                            val line = listOfNotNull(i.year?.takeIf { it > 0 }?.toString(), if (c is RadarrClient) "Movie" else "Show").joinToString(" · ")
                            if (picks.on) ResultRow(i, line, 64.dp, 16.sp, { picks.toggle(key) }, picked = key in picks)
                            else ResultRow(i, line, 60.dp, 16.sp, { details = c to i }, onAdd = { adding = c to i })
                        }
                    }
                }
            }
        }
        if (picks.on) AddBar(picks, chosen.size, Modifier.align(Alignment.BottomCenter)) { addAll.run() }
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).padding(bottom = LocalNavSpace.current))
    }

    details?.let { (client, item) ->
        val already = item.inLibrary || keyOf(client, item) in added
        if (item.inLibrary && item.id != null) LibraryTitlePage(client, item, { details = null }, back = "Search", onRemoved = { found.firstOrNull { it.client == client }?.reload?.invoke() })
        else MediaDetailsDialog(
            client = client, item = item, onDismiss = { details = null },
            action = if (already) null else ("Add" to { details = null; adding = client to item }), back = "Search",
        )
    }
    val scope = rememberCoroutineScope()
    AddManyDialogs(addingMany, { addingMany = addingMany.drop(1) }, onAdded = { c, m -> added += keyOf(c, m) }, say = { scope.launch { snackbar.showSnackbar(it) } }) { c -> found.firstOrNull { it.client == c }?.reload?.invoke() }
    adding?.let { (client, item) ->
        AddTitleDialog(client, item, onDismiss = { adding = null }) { message ->
            added += keyOf(client, item)
            adding = null
            found.firstOrNull { it.client == client }?.reload?.invoke()
            scope.launch { snackbar.showSnackbar(message) }
        }
    }
}

/** Adding several results. Movies first, then shows: each server has its own qualities and folders. */
@Composable
fun AddManyDialogs(
    asked: List<Pair<ArrClient, List<MediaItem>>>, onNext: () -> Unit, onAdded: (ArrClient, MediaItem) -> Unit = { _, _ -> },
    say: (String) -> Unit = rememberSay(), onDone: (ArrClient) -> Unit,
) {
    val (client, items) = asked.firstOrNull() ?: return
    val what = if (items.size == 1) items[0].title else plural(items.size, if (client is RadarrClient) "movie" else "show")
    androidx.compose.runtime.key(client.service) {
        AddOptionsDialog(
            client = client, title = "Add $what", subtitle = if (items.size > 1) items.joinToString(", ") { it.title } else null,
            onDismiss = onNext,
            picture = items.singleOrNull()?.posterUrl,
            onConfirm = { opts ->
                val failed = dev.arrhub.api.eachCounting(items) { client.add(it, opts); onAdded(client, it) }
                if (failed == items.size) error("${client.service.displayName} didn't add anything.")
                if (failed == 0) "Added $what" else "Added ${items.size - failed}. $failed couldn't be added."
            },
            onDone = { message -> onNext(); onDone(client); say(message) },
        )
    }
}

/** The Add options for one search result, with "Also add the rest of <collection>" for a movie that is in one. */
@Composable
fun AddTitleDialog(client: ArrClient, item: MediaItem, onDismiss: () -> Unit, onDone: (String) -> Unit) {
    val radarr = client as? RadarrClient
    val collection = item.raw.obj("collection")
    val collectionTitle = collection?.let { it.str("title") ?: it.str("name") }
    var withCollection by remember(item) { mutableStateOf(false) }
    AddOptionsDialog(
        client = client,
        title = "Add ${item.title}",
        subtitle = listOfNotNull(item.year?.takeIf { it > 0 }?.toString(), if (radarr != null) "Movie" else "Show", item.raw.obj("statistics")?.int("totalEpisodeCount")?.takeIf { it > 0 }?.let { plural(it, "episode") }).joinToString(" · "),
        picture = item.posterUrl,
        extra = if (radarr != null && collectionTitle != null) {
            { if (dev.arrhub.tv.LocalIsTv.current) dev.arrhub.ui.SwitchLine("Also add the rest of $collectionTitle", withCollection, { withCollection = it })
                else SlimSwitchRow("Add the rest of ${collectionTitle.collectionName()} too", withCollection, { withCollection = it }, sub = "The other movies in this collection", inset = 14.dp) }
        } else null,
        onDismiss = onDismiss,
        onConfirm = { opts ->
            if (radarr != null && withCollection) radarr.addWithCollection(item, opts)
            else { client.add(item, opts); "Added ${item.title}" }
        },
        onDone = onDone,
    )
}

/** A result: its poster, its name and one line. One you don't have yet also has its Add button. */
@Composable
private fun ResultRow(item: MediaItem, line: String, width: androidx.compose.ui.unit.Dp, size: androidx.compose.ui.unit.TextUnit, onClick: () -> Unit, picked: Boolean? = null, onAdd: (() -> Unit)? = null) =
    Row(Modifier.fillMaxWidth().softTap(Modifier.clickable(onClick = onClick)), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        Poster(item.posterUrl, width)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            SlimText(item.title, size, FontWeight.Medium, fit = true)
            SlimText(line, 15.sp, FontWeight.Normal, MaterialTheme.colorScheme.onSurfaceVariant, fit = true)
            if (onAdd != null) ActionButton("Add", Glyph.Download, onAdd, Modifier.padding(top = 3.dp))
        }
        if (picked != null) SelectBadge(picked, onPicture = false)
    }

/** The one thing to do with picked results. */
@Composable
private fun AddBar(picks: Picks, n: Int, modifier: Modifier, onAdd: () -> Unit) {
    val bars = LocalBulkBars.current
    androidx.compose.runtime.DisposableEffect(bars) { bars?.let { it.intValue++ }; onDispose { bars?.let { it.intValue-- } } }
    Box(modifier.fillMaxWidth().sheetGround(SheetShape, null).navigationBarsPadding().padding(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 16.dp)) {
        MainButton(if (n == 0) "Add" else "Add ${plural(n, "title")}", onAdd, Modifier.fillMaxWidth(), icon = Glyph.Download, enabled = n > 0)
    }
}

/** Marks a search result you already have, so it stands apart from the ones you can add: plain grey text. */
@Composable
fun InLibraryPill(modifier: Modifier = Modifier) {
    Text(
        "In library", modifier = modifier.padding(horizontal = 4.dp), maxLines = 1, softWrap = false,
        style = MaterialTheme.typography.labelLarge.copy(fontSize = 13.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}
