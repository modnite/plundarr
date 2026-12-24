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
import androidx.compose.foundation.lazy.itemsIndexed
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
fun SearchScreen(clients: List<ArrClient>) {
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

    // imePadding keeps the field being typed in above the keyboard.
    Column(Modifier.imePadding()) {
        if (picks.on) PickHeader(picks, Modifier.padding(horizontal = 10.dp))
        else if (free.size > 1) Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 6.dp), horizontalArrangement = Arrangement.End) { SelectButton({ focus.clearFocus(); picks.start() }) }
        Box(Modifier.weight(1f).readableWidth(960.dp)) {
            when {
                submitted.isBlank() -> EmptyBox("Search by name for movies and shows to add.", Glyph.Search)
                found.all { it.state is Load.Loading } -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                found.all { (it.state as? Load.Ok)?.value?.isEmpty() == true } -> EmptyBox("No results for \"$submitted\".", Glyph.Search)
                else -> LazyColumn(Modifier.padding(top = 10.dp), contentPadding = androidx.compose.foundation.layout.PaddingValues(start = 20.dp, end = 20.dp, bottom = 16.dp)) {
                    found.forEachIndexed { i, f ->
                        if ((f.state as? Load.Ok)?.value?.isEmpty() == true) return@forEachIndexed
                        item(key = "h" + f.client.service.name) { SlimHeading(f.client.service.label(), top = if (i == 0) 18.dp else 22.dp) }
                        when (val st = f.state) {
                            Load.Loading -> item(key = "l" + f.client.service.name) { ProgressBar(Modifier.fillMaxWidth()) }
                            is Load.Failed -> item(key = "f" + f.client.service.name) {
                                SlimRow("Can't search ${f.client.service.displayName}", f.reload, sub = st.message, value = "Try again", divider = false)
                            }
                            is Load.Ok -> itemsIndexed(st.value) { _, item ->
                                ResultRow(item, item.inLibrary || keyOf(f.client, item) in added, picks, keyOf(f.client, item), onOpen = { details = f.client to item }, onAdd = { adding = f.client to item })
                            }
                        }
                    }
                }
            }
            SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter))
        }
        if (picks.on) BulkBar(picks)
        else Row(
            Modifier.fillMaxWidth().drawBehind { drawLine(cs.outlineVariant, androidx.compose.ui.geometry.Offset.Zero, androidx.compose.ui.geometry.Offset(size.width, 0f), 1.dp.toPx()) }
                .navigationBarsPadding().padding(start = 20.dp, end = 20.dp, top = 14.dp, bottom = 12.dp),
        ) {
            BarSearchField(
                term, { term = it }, Modifier.weight(1f), placeholder = "Search or add",
                onSearch = { submitted = term.trim(); focus.clearFocus() }, onMic = voice.start, focusRequester = fieldFocus,
            )
        }
    }

    details?.let { (client, item) ->
        val already = item.inLibrary || keyOf(client, item) in added
        if (item.inLibrary && item.id != null) LibraryTitlePage(client, item, { details = null }, onRemoved = { found.firstOrNull { it.client == client }?.reload?.invoke() })
        else MediaDetailsDialog(
            client = client, item = item, onDismiss = { details = null },
            action = if (already) null else ("Add" to { details = null; adding = client to item }),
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
        subtitle = listOfNotNull(if (radarr != null) "Movie" else "Show", item.year?.takeIf { it > 0 }?.toString()).joinToString(" · "),
        extra = if (radarr != null && collectionTitle != null) {
            { dev.arrhub.ui.SwitchLine("Also add the rest of $collectionTitle", withCollection, { withCollection = it }) }
        } else null,
        onDismiss = onDismiss,
        onConfirm = { opts ->
            if (radarr != null && withCollection) radarr.addWithCollection(item, opts)
            else { client.add(item, opts); "Added ${item.title}" }
        },
        onDone = onDone,
    )
}

/** A result: small poster, title, year and kind, then "In library" or Add. */
@Composable
private fun ResultRow(item: MediaItem, already: Boolean, picks: Picks, key: Any, onOpen: () -> Unit, onAdd: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    val facts = remember(item) { item.facts() }
    Row(Modifier.fillMaxWidth().heightIn(min = 76.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        Row(
            Modifier.weight(1f).softTap(Modifier.clickable { if (!picks.on) onOpen() else if (!already) picks.toggle(key) }), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            if (picks.on && !already) SelectBadge(key in picks, onPicture = false)
            Box(Modifier.size(40.dp, 60.dp).clip(androidx.compose.foundation.shape.RoundedCornerShape(6.dp)).background(cs.surfaceContainerHigh)) {
                item.posterUrl?.let { coil3.compose.AsyncImage(it, null, contentScale = androidx.compose.ui.layout.ContentScale.Crop, modifier = Modifier.matchParentSize()) }
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                SlimText(item.title, 16.sp, FontWeight.SemiBold)
                val meta = listOfNotNull(item.year?.takeIf { it > 0 }?.toString(), facts.extra?.substringBefore(" · ") ?: facts.genres.firstOrNull())
                if (meta.isNotEmpty()) SlimText(meta.joinToString(" · "), 13.sp, FontWeight.Medium, cs.onSurfaceVariant)
            }
        }
        if (already) SlimText("In library", 13.sp, FontWeight.SemiBold, cs.primary)
        else if (!picks.on) ActionButton("Add", null, onAdd)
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
