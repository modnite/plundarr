package dev.arrhub.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.arrhub.api.ArrClient
import dev.arrhub.api.MediaItem
import dev.arrhub.api.QualityProfile
import dev.arrhub.api.RadarrClient
import dev.arrhub.api.RootFolder
import dev.arrhub.api.deleteMediaFiles
import dev.arrhub.api.eachCounting
import dev.arrhub.api.editTitles
import dev.arrhub.api.int
import dev.arrhub.api.lowQuality
import dev.arrhub.api.monitorEpisodes
import dev.arrhub.api.searchEpisodes
import dev.arrhub.api.searchTitles
import dev.arrhub.api.str
import dev.arrhub.api.upgradeAll
import dev.arrhub.auth.ArrService
import dev.arrhub.jellyfin.JellyfinMatches
import dev.arrhub.tv.ui.TvButton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/*
 * Doing one thing to several titles, downloads or episodes. A "Select" button in plain sight starts it; what can
 * be done is a row of labelled buttons. Nothing is reachable only by holding a button down.
 */

/** One thing that can be done to everything that is picked. */
class BulkAction(val glyph: ImageVector, val label: String, val enabled: Boolean = true, val danger: Boolean = false, val run: () -> Unit)

/** Which things are picked on one screen. The screen fills in what is there to pick and what can be done with it. */
@Stable
class Picks {
    var on by mutableStateOf(false)
        private set
    private val keys = mutableStateMapOf<Any, Unit>()
    /** Everything on screen that can be picked. */
    var there by mutableStateOf<List<Any>>(emptyList())
    var actions by mutableStateOf<List<BulkAction>>(emptyList())
    val count get() = keys.size
    val all get() = there.isNotEmpty() && there.all { it in keys }
    /** TV: the Select button takes the remote back when picking ends. */
    internal var comeBack = false

    operator fun contains(key: Any?) = key != null && keys.containsKey(key)
    fun start(first: Any? = null) { keys.clear(); if (first != null) keys[first] = Unit; on = true }
    fun toggle(key: Any) { if (keys.remove(key) == null) keys[key] = Unit }
    fun pickAll() { there.forEach { keys[it] = Unit } }
    fun pickNone() = keys.clear()
    /** Drops what is no longer there. */
    fun keepOnly(present: Set<Any>) { keys.keys.filter { it !in present }.forEach { keys.remove(it) } }
    fun stop() { if (on) comeBack = true; on = false; keys.clear(); actions = emptyList() }
}

fun plural(n: Int, one: String) = "$n $one" + if (n == 1) "" else "s"

/** The phone's header while picking: how many, All or None, and Done. */
@Composable
fun PickHeader(picks: Picks, modifier: Modifier = Modifier, hint: String = "Tap to choose") = Row(
    modifier.fillMaxWidth().height(42.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
) {
    SlimText(if (picks.count == 0) hint else "${picks.count} chosen", 23.sp, FontWeight.Medium, modifier = Modifier.weight(1f), fit = true)
    ActionButton(if (picks.all) "None" else "All", null, { if (picks.all) picks.pickNone() else picks.pickAll() })
    ActionButton("Done", null, { picks.stop() }, primary = true)
}

/** How many [BulkBar]s are up: the phone's menu along the bottom makes way for one. */
val LocalBulkBars = androidx.compose.runtime.staticCompositionLocalOf<androidx.compose.runtime.MutableIntState?> { null }

/** The phone's bar along the bottom while picking: every action with its icon and its name. */
@Composable
fun BulkBar(picks: Picks, modifier: Modifier = Modifier) {
    val bars = LocalBulkBars.current
    androidx.compose.runtime.DisposableEffect(bars) { bars?.let { it.intValue++ }; onDispose { bars?.let { it.intValue-- } } }
    val n = picks.actions.size
    Column(
        modifier.fillMaxWidth().sheetGround(SheetShape, null).clickable(remember { androidx.compose.foundation.interaction.MutableInteractionSource() }, null) {}
            .navigationBarsPadding().padding(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 12.dp).widthIn(max = 560.dp),
    ) {
        GlassPanel(picks.actions.map { a -> PanelItem(a.label, a.glyph, a.enabled && picks.count > 0, a.run) }, columns = if (n <= 4) n.coerceAtLeast(1) else 3, plain = true)
    }
}

/** The phone's Select button, the height of the button it stands beside. */
@Composable
fun SelectButton(onClick: () -> Unit, modifier: Modifier = Modifier) = ActionButton("Select", Glyph.Check, onClick, modifier)

/**
 * The TV's Select button. The remote returns to it when picking ends. [toFirst] moves the remote to the first thing
 * to pick; it runs before this button goes, or the focus would jump somewhere else in between.
 */
@Composable
fun TvSelectButton(picks: Picks, toFirst: () -> Unit = {}) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { if (picks.comeBack) { picks.comeBack = false; repeat(2) { delay(60); runCatching { focus.requestFocus() } } } }
    TvButton("Select", { runCatching(toFirst); picks.start() }, Modifier.focusRequester(focus), icon = Glyph.Check)
}

/**
 * The TV's row of buttons while picking: how many, Done, All (or None), then what can be done. Back goes up here
 * first, and out of picking from here.
 */
@Composable
fun TvBulkRow(picks: Picks, modifier: Modifier = Modifier) {
    val done = remember { FocusRequester() }
    var here by remember { mutableStateOf(false) }
    androidx.activity.compose.BackHandler { if (here || runCatching { done.requestFocus() }.isFailure) picks.stop() }
    Row(modifier.onFocusChanged { here = it.hasFocus }, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
        SlimText(if (picks.count == 0) "Press OK on each one" else "${picks.count} selected", 18.sp, FontWeight.Bold, modifier = Modifier.padding(end = 6.dp).widthIn(min = 105.dp))
        TvButton("Done", { picks.stop() }, Modifier.focusRequester(done))
        TvButton(if (picks.all) "None" else "All", { if (picks.all) picks.pickNone() else picks.pickAll() })
        picks.actions.forEach { a ->
            TvButton(a.label, a.run, color = if (a.danger) MaterialTheme.colorScheme.error else null, enabled = a.enabled && picks.count > 0)
        }
    }
}

/** The tick box, and a light tint, over a TV poster or episode picture while picking. */
@Composable
fun TvPickMark(picks: Picks, key: Any?) {
    if (!picks.on || key == null) return
    val on = key in picks
    Box(Modifier.fillMaxSize().then(if (on) Modifier.background(Color.White.copy(alpha = 0.28f), RoundedCornerShape(9.dp)) else Modifier)) { TvTick(on, Modifier.padding(6.dp)) }
}

@Composable
fun TvTick(on: Boolean, modifier: Modifier = Modifier) {
    val cs = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(7.dp)
    Box(
        modifier.size(24.dp).background(if (on) cs.primary else Color(0xBF0B0B10), shape).border(2.dp, if (on) cs.primary else Color(0xFFF4F4F6), shape),
        contentAlignment = Alignment.Center,
    ) { if (on) Icon(Glyph.Check, "Selected", Modifier.size(17.dp), tint = cs.onPrimary) }
}

private fun CoroutineScope.attempt(say: (String) -> Unit, op: suspend () -> Unit) = launch {
    try { op() } catch (e: CancellationException) { throw e } catch (e: Exception) { say(e.message ?: "That didn't work.") }
}

@Composable
internal fun rememberSay(): (String) -> Unit {
    val ctx = LocalContext.current.applicationContext
    return remember(ctx) { { text -> say(ctx, text) } }
}

/** "Search for 24 movies?" and the like: one question, one thing to do. */
@Composable
internal fun Ask(title: String, text: String, yes: String, danger: Boolean = false, icon: ImageVector? = null, no: String = if (danger) "Keep" else "Cancel", onDismiss: () -> Unit, onYes: () -> Unit) {
    if (dev.arrhub.tv.LocalIsTv.current) {
        AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text(title) },
            text = { Text(text) },
            confirmButton = { TextButton(danger = danger, onClick = { onDismiss(); onYes() }, contentPadding = TextButtonPadding) { if (danger) DangerLabel(yes) else ButtonLabel(yes) } },
            dismissButton = { TextButton(onClick = onDismiss, contentPadding = TextButtonPadding) { ButtonLabel("Cancel") } },
            startOnConfirm = !danger,
        )
        return
    }
    AppSheet(onDismiss, title, foot = { sheet -> AskButtons(yes, danger, icon, no, { sheet.close {} }) { sheet.close(onYes) } }) { Prose(text) }
}

/** The two buttons of a question. The white one never deletes: there it is the one that keeps things, and it comes first. */
@Composable
internal fun AskButtons(yes: String, danger: Boolean = false, icon: ImageVector? = null, no: String = if (danger) "Keep" else "Cancel", onNo: () -> Unit, enabled: Boolean = true, onYes: () -> Unit) {
    if (danger) {
        MainButton(no, onNo)
        SideButton(yes, onYes, icon = icon ?: Glyph.Trash, enabled = enabled)
    } else {
        MainButton(yes, onYes, icon = icon, enabled = enabled)
        SideButton(no, onNo)
    }
}

private enum class BulkAsk { SEARCH, MONITOR, WATCHED, QUALITY, REMOVE, DOWNLOAD }

/** What can be done with the picked titles of one library: fills in [picks] and shows the questions that go with it. */
@Composable
fun TitleBulk(client: ArrClient, all: List<MediaItem>, shown: List<MediaItem>, picks: Picks, matches: JellyfinMatches?) {
    val acts = titleActions(client, all.filter { it.id in picks }, matches, done = { picks.stop() })
    SideEffect { if (picks.on) { picks.there = shown.mapNotNull { it.id }; picks.actions = acts.list } }
}

/** What can be done with some titles: [list] for a row of buttons, the others for a title's own page. */
class TitleActions(val list: List<BulkAction>, val quality: () -> Unit, val watched: (() -> Unit)?, val remove: () -> Unit)

/** The actions for [items], with the questions that go with them. [done] runs once one has started, [removed] once they are gone. */
@Composable
fun titleActions(client: ArrClient, items: List<MediaItem>, matches: JellyfinMatches?, done: () -> Unit = {}, removed: () -> Unit = {}): TitleActions {
    val scope = dev.arrhub.jellyfin.AppScope
    val opening = rememberCoroutineScope()
    val say = rememberSay()
    var ask by remember { mutableStateOf<BulkAsk?>(null) }
    var choices by remember { mutableStateOf<Pair<List<QualityProfile>, List<RootFolder>>?>(null) }
    var moveTo by remember { mutableStateOf<RootFolder?>(null) }
    val movies = client.service == ArrService.RADARR
    val word = if (items.size == 1) items[0].title else plural(items.size, if (movies) "movie" else "show")
    val seen = if (matches == null) emptyList() else items.mapNotNull { matches.forItem(client.service, it) }

    fun edit(text: String, op: suspend () -> Unit) {
        scope.attempt(say) { op(); LibraryRefresh.request(client.service); say(text) }
        done()
    }
    fun search() {
        val list = items
        scope.attempt(say) {
            val failed = client.searchTitles(list)
            say(if (failed == 0) "Searching for $word" else if (failed == list.size) "Couldn't start the search." else "Searching. $failed couldn't be started.")
        }
        done()
    }
    fun upgrade(radarr: RadarrClient) {
        val list = items
        say("Looking for better copies. This can take a few minutes.")
        scope.attempt(say) { say(radarr.upgradeAll(list)) }
        done()
    }
    val tv = dev.arrhub.tv.LocalIsTv.current
    val low = client is RadarrClient && items.isNotEmpty() && items.all { it.lowQuality != null }
    val quality: () -> Unit = { opening.attempt(say) { choices = client.qualityProfiles() to client.rootFolders(); ask = BulkAsk.QUALITY } }
    val watched: (() -> Unit)? = if (seen.isNotEmpty()) ({ ask = BulkAsk.WATCHED }) else null
    val actions = listOfNotNull(
        if (low && tv) null else BulkAction(Glyph.Search, "Search") { if (items.size > if (tv) 10 else 1) ask = BulkAsk.SEARCH else search() },
        if (low || !tv && client is RadarrClient) BulkAction(Glyph.Upgrade, "Upgrade", low) { upgrade(client as RadarrClient) } else null,
        BulkAction(Glyph.BookmarkFilled, "Monitor") { ask = BulkAsk.MONITOR },
        BulkAction(Glyph.Film, "Quality", run = quality),
        if (matches != null) BulkAction(Glyph.Eye, "Watched", watched != null) { watched?.invoke() } else null,
        BulkAction(Glyph.Trash, "Remove", danger = true) { ask = BulkAsk.REMOVE },
    )
    val close = { ask = null }
    when (ask) {
        BulkAsk.SEARCH -> Ask("Search for $word?", "Every indexer is asked about each one. Some indexers only allow so many searches a day.", "Search", icon = Glyph.Search, onDismiss = close) { search() }
        BulkAsk.MONITOR -> DoSheet("Monitor $word?", listOf(Glyph.BookmarkFilled to "Monitor", Glyph.Bookmark to "Stop monitoring"), close, text = if (movies) "Monitored movies download by themselves when a copy turns up, and are replaced when a better one does." else "Episodes of a monitored show download by themselves when a copy turns up, and are replaced when a better one does.") { i ->
            edit((if (i == 0) "Monitoring " else "Stopped monitoring ") + word) { client.editTitles(items, monitored = i == 0) }
        }
        BulkAsk.WATCHED -> DoSheet("Mark $word as", listOf(Glyph.Eye to "Watched", Glyph.Restart to "Not watched"), close) { i -> markWatched(matches, seen.map { it.id }, i == 0, if (seen.size == items.size) word else plural(seen.size, if (movies) "movie" else "show"), say); done() }
        BulkAsk.QUALITY -> choices?.let { (profiles, folders) ->
            val same = items.map { it.raw.int("qualityProfileId") }.distinct().singleOrNull()
            fun setQuality(p: QualityProfile) = edit("Changed the quality of $word") { client.editTitles(items, qualityProfileId = p.id) }
            if (tv) AppSheet(close, "Quality") { sheet ->
                PickRows(profiles.map { it.name }, profiles.indexOfFirst { it.id == same }, start = sheet.start) { i -> sheet.close { setQuality(profiles[i]) } }
                if (folders.size > 1) {
                    SlimHeading("Move to another folder", Modifier.padding(start = 14.dp))
                    folders.forEach { f -> SlimRow(f.path, { sheet.close { moveTo = f } }, inset = 14.dp) }
                }
            } else {
                // On a phone both are chosen first, then saved.
                val now = items.map { it.raw.str("rootFolderPath")?.trimEnd('/') }.distinct().singleOrNull()
                var profile by remember { mutableStateOf(profiles.firstOrNull { it.id == same }) }
                var folder by remember { mutableStateOf(folders.firstOrNull { it.path.trimEnd('/') == now }) }
                AppSheet(close, if (folders.size > 1) "Quality and folder" else "Quality", foot = { sheet ->
                    MainButton("Save", {
                        sheet.close {
                            val p = profile; val f = folder
                            if (p != null && p.id != same) setQuality(p)
                            if (f != null && f.path.trimEnd('/') != now) moveTo = f
                        }
                    }, icon = Glyph.Check)
                    SideButton("Cancel", { sheet.close {} })
                }) {
                    SlimHeading("How good should the copy be?", top = 0.dp)
                    PickRows(profiles.map { it.name }, profiles.indexOf(profile)) { profile = profiles[it] }
                    if (folders.size > 1) {
                        SlimHeading("Folder")
                        PickRows(folders.map { it.path }, folders.indexOf(folder)) { folder = folders[it] }
                    }
                }
            }
        }
        BulkAsk.REMOVE -> DeleteMediaDialog(client, items, onDismiss = close) { ok, failed ->
            ask = null; done(); LibraryRefresh.request(client.service)
            if (failed == 0) removed()
            say("Removed " + (if (ok == 1 && items.size == 1) items[0].title else "$ok") + if (failed > 0) ", $failed couldn't be removed" else "")
        }
        else -> {}
    }
    moveTo?.let { f ->
        Ask("Move $word?", "The files are moved to ${f.path} too. Big libraries take a while.", "Move", onDismiss = { moveTo = null }) { edit("Moving $word") { client.editTitles(items, rootFolder = f.path) } }
    }
    return TitleActions(actions, quality, watched, { ask = BulkAsk.REMOVE })
}

/** Marks Jellyfin entries as watched or not, then reads them again so the screens agree. */
private fun markWatched(matches: JellyfinMatches?, ids: List<String>, played: Boolean, what: String, say: (String) -> Unit, then: () -> Unit = {}) {
    if (matches == null) return
    dev.arrhub.jellyfin.AppScope.attempt(say) {
        val failed = eachCounting(ids) { matches.client.setPlayed(matches.userId, it, played) }
        say(if (failed == ids.size) "Jellyfin didn't change anything." else "Marked $what as ${if (played) "watched" else "not watched"}" + if (failed > 0) ". $failed couldn't be changed." else "")
        dev.arrhub.jellyfin.refreshAfterWatching()
        then()
    }
}

/** A sheet with a few things to do, each with its icon. */
@Composable
internal fun DoSheet(title: String, options: List<Pair<ImageVector, String>>, onDismiss: () -> Unit, sub: String? = null, text: String? = null, onPick: (Int) -> Unit) {
    if (dev.arrhub.tv.LocalIsTv.current) { PickSheet(title, options.map { it.second }, -1, onDismiss, onPick = onPick); return }
    AppSheet(onDismiss, title, sub = sub, foot = { sheet -> SideButton("Cancel", { sheet.close {} }) }) { sheet ->
        if (text != null) Prose(text, Modifier.padding(bottom = 10.dp), 16.sp)
        options.forEachIndexed { i, (glyph, label) -> SlimRow(label, { sheet.close { onPick(i) } }, glyph = glyph, height = 56.dp) }
    }
}

/** An episode's key while picking. */
val EpisodeRow.pickKey: Any get() = sonarr?.id ?: jf?.id ?: title

/** What can be done with the picked episodes of a show: [rows] is the season on screen. */
@Composable
fun EpisodeBulk(client: ArrClient, rows: List<EpisodeRow>, picks: Picks, matches: JellyfinMatches?, offline: Boolean, reload: () -> Unit) {
    val items = rows.filter { it.pickKey in picks }
    val scope = dev.arrhub.jellyfin.AppScope
    val say = rememberSay()
    val ctx = LocalContext.current.applicationContext
    var ask by remember { mutableStateOf<BulkAsk?>(null) }
    val ids = items.mapNotNull { it.sonarr?.id }
    val files = items.mapNotNull { it.sonarr?.fileId }.distinct()
    val seen = items.mapNotNull { it.jf }
    val word = plural(items.size, "episode")
    fun go(text: String, op: suspend () -> Unit) {
        scope.attempt(say) { op(); say(text); reload() }
        picks.stop()
    }
    val actions = listOfNotNull(
        BulkAction(Glyph.Search, "Search", ids.isNotEmpty()) { go("Searching for $word") { client.searchEpisodes(ids) } },
        if (matches != null && offline) BulkAction(Glyph.Download, "Download", seen.isNotEmpty()) { ask = BulkAsk.DOWNLOAD } else null,
        if (matches != null) BulkAction(Glyph.Eye, "Watched", seen.isNotEmpty()) { ask = BulkAsk.WATCHED } else null,
        BulkAction(Glyph.BookmarkFilled, "Monitor", ids.isNotEmpty()) { ask = BulkAsk.MONITOR },
        BulkAction(Glyph.Trash, "Delete files", files.isNotEmpty(), danger = true) { ask = BulkAsk.REMOVE },
    )
    SideEffect { if (picks.on) { picks.there = rows.map { it.pickKey }; picks.actions = actions } }
    val close = { ask = null }
    when (ask) {
        BulkAsk.MONITOR -> DoSheet("Monitor $word?", listOf(Glyph.BookmarkFilled to "Monitor", Glyph.Bookmark to "Stop monitoring"), close, text = "Monitored episodes download by themselves when a copy turns up, and are replaced when a better one does.") { i ->
            go((if (i == 0) "Monitoring " else "Stopped monitoring ") + word) { client.monitorEpisodes(ids, i == 0) }
        }
        BulkAsk.WATCHED -> DoSheet("Mark $word as", listOf(Glyph.Eye to "Watched", Glyph.Restart to "Not watched"), close) { i -> markWatched(matches, seen.map { it.id }, i == 0, plural(seen.size, "episode"), say, reload); picks.stop() }
        BulkAsk.DOWNLOAD -> PickSheet("Download ${plural(seen.size, "episode")}", listOf("Original", "Smaller"), -1, close, listOf("The file as it is", "Converted by Jellyfin, takes less room")) { i ->
            if (matches != null) scope.attempt(say) {
                val failed = eachCounting(seen) { jf ->
                    val choice = dev.arrhub.jellyfin.Offline.choices(matches.client, matches.userId, jf).firstOrNull { it.playable && it.converted == (i == 1) } ?: error("No such copy")
                    dev.arrhub.jellyfin.Offline.start(ctx, matches.client, jf, choice)
                }
                say(if (failed == 0) "Downloading ${plural(seen.size, "episode")}" else "Downloading ${seen.size - failed}. $failed couldn't be started.")
            }
            picks.stop()
        }
        BulkAsk.REMOVE -> Ask("Delete ${plural(files.size, "file")}?", "This is permanent. The episodes stay in Sonarr as missing.", "Delete", danger = true, onDismiss = close) {
            scope.attempt(say) {
                val failed = client.deleteMediaFiles(files).size
                say("Deleted ${plural(files.size - failed, "file")}" + if (failed > 0) ", $failed couldn't be deleted" else "")
                LibraryRefresh.request(client.service); reload()
            }
            picks.stop()
        }
        else -> {}
    }
}
