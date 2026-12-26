package dev.arrhub.ui

import androidx.compose.ui.focus.focusRequester
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.clickable
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.arrhub.api.ArrClient
import dev.arrhub.api.MediaItem
import dev.arrhub.api.Release
import dev.arrhub.api.ReleaseTarget
import dev.arrhub.jellyfin.AppScope
import dev.arrhub.jellyfin.findReleases
import dev.arrhub.jellyfin.take
import dev.arrhub.tv.LocalIsTv
import kotlinx.coroutines.launch

/** How many releases are listed before "Show more": a popular movie has hundreds. */
private const val PAGE = 30

/** Every copy the indexers have of a movie, a season or an episode, to pick one by hand. */
@Composable
fun ReleaseSheet(client: ArrClient, what: ReleaseTarget, name: String, back: String = name, onDismiss: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    var longer by remember(client, what) { mutableStateOf(false) }
    val loader = rememberLoader(client, what, longer) { client.findReleases(what, longer) }
    val say = rememberSay()
    val taken = remember { mutableStateMapOf<String, Unit>() }
    var most by remember { mutableStateOf(PAGE) }
    var ask by remember { mutableStateOf<Release?>(null) }
    fun take(r: Release) {
        if (r.guid in taken) return
        taken[r.guid] = Unit
        AppScope.launch {
            try { client.take(r, what); LibraryRefresh.request(client.service); say("Downloading. It shows in Activity.") }
            catch (e: Exception) { taken.remove(r.guid); say("Couldn't download it: ${e.message ?: "unknown error"}") }
        }
    }
    if (!LocalIsTv.current) {
        var open by remember { mutableStateOf<Release?>(null) }
        FullPage(onDismiss) {
            SlimPage("Choose a release", onDismiss, back, sub = if (back != name) name else "Best match first") {
                when (val s = loader.state) {
                    Load.Loading -> { ProgressBar(Modifier.fillMaxWidth().padding(vertical = 14.dp)); Prose(if (longer) "Asking every indexer. This can take a minute." else "Asking every indexer.") }
                    is Load.Failed -> { Prose("The search didn't work: ${s.message}", Modifier.padding(bottom = 14.dp)); ActionButton("Search again", Glyph.Refresh, loader.reload) }
                    is Load.Ok -> {
                        if (s.value.isEmpty()) Prose("None of your indexers has it right now.")
                        s.value.take(most).forEachIndexed { i, r ->
                            ReleaseLine(r, r.guid in taken, best = i == 0 && !r.rejected, onOpen = { open = r }) { if (r.rejected) ask = r else take(r) }
                        }
                        ButtonLine(Modifier.padding(top = 14.dp)) {
                            if (s.value.size > most) ActionButton("Show more", Glyph.ChevronDown, { most += PAGE })
                            if (s.value.any { it.quick }) ActionButton("Search longer", Glyph.Search, { longer = true })
                            else ActionButton("Search again", Glyph.Refresh, loader.reload)
                        }
                    }
                }
            }
            // The whole name of a release, and who has it.
            open?.let { r ->
                AppSheet({ open = null }, r.friendly, sub = r.line, foot = { sheet ->
                    MainButton(if (r.guid in taken) "On its way" else "Get it", { sheet.close { take(r) } }, icon = Glyph.Download, enabled = r.guid !in taken)
                    SideButton("Cancel", { sheet.close {} })
                }) {
                    Prose(r.title, size = 15.sp)
                    if (r.indexer.isNotBlank()) SlimRow("Found on", null, value = r.indexer)
                    r.why.forEach { Prose(it, Modifier.padding(top = 4.dp), 15.sp, MaterialTheme.colorScheme.error) }
                }
            }
            ask?.let { r ->
                GetAnyway(r, { ask = null }) { take(r) }
            }
        }
        return
    }
    // The whole name of the one the remote is on stands under the title.
    var on by remember { mutableStateOf<Release?>(null) }
    val s = loader.state
    AppSheet(
        onDismiss, "Choose a release", sub = on?.let { listOf(it.title, it.indexer).filter(String::isNotBlank).joinToString(" · ") } ?: name, tvWidth = 440.dp,
        foot = if (s is Load.Loading) null else ({ _ ->
            val found = (s as? Load.Ok)?.value.orEmpty()
            if (found.size > most) SideButton("Show more", { most += PAGE }, icon = Glyph.ChevronDown)
            if (found.size <= most && found.any { it.quick }) SideButton("Search longer", { longer = true }, icon = Glyph.Search)
            else SideButton("Search again", loader.reload, icon = Glyph.Refresh)
        }),
    ) { sheet ->
        LaunchedEffect(s is Load.Ok) { if (s is Load.Ok) repeat(2) { kotlinx.coroutines.delay(60); runCatching { sheet.start.requestFocus() } } }
        when (s) {
            Load.Loading -> {
                ProgressBar(Modifier.fillMaxWidth().padding(14.dp))
                Prose(if (longer) "Asking every indexer. This can take a minute." else "Asking every indexer.")
            }
            is Load.Failed -> Prose("The search didn't work: ${s.message}")
            is Load.Ok -> {
                if (s.value.isEmpty()) Prose("None of your indexers has it right now.")
                s.value.take(most).forEachIndexed { i, r -> TvReleaseRow(r, r.guid in taken, if (i == 0) Modifier.focusRequester(sheet.start) else Modifier, { on = r }) { if (r.rejected) ask = r else take(r) } }
            }
        }
    }
    ask?.let { r -> GetAnyway(r, { ask = null }) { take(r) } }
}

@Composable
private fun GetAnyway(r: Release, onDismiss: () -> Unit, onYes: () -> Unit) = Ask(
    "Get it anyway?", "This ${r.friendly.replaceFirstChar { if (it == 'B' || it == 'D') it else it.lowercaseChar() }} was turned down: ${r.why.joinToString(". ").ifBlank { "it isn't what your rules ask for" }.trimEnd('.')}.",
    "Get it", danger = LocalIsTv.current, icon = Glyph.Download, no = "Cancel", onDismiss = onDismiss,
    onYes = onYes,
)

/** A copy in plain words, why it was turned down, and its Get button. Tap the words for its whole name. */
@Composable
private fun ReleaseLine(r: Release, taken: Boolean, best: Boolean, onOpen: () -> Unit, onGet: () -> Unit) = Row(
    Modifier.fillMaxWidth().heightIn(min = 66.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
) {
    val cs = MaterialTheme.colorScheme
    Column(Modifier.weight(1f).softTap(Modifier.clickable(onClickLabel = "Details", onClick = onOpen)).padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
        SlimText(r.friendly, 16.5.sp, FontWeight.Medium, fit = true)
        SlimText(r.line, 14.5.sp, FontWeight.Normal, cs.onSurfaceVariant, fit = true)
        if (r.plainWhy.isNotEmpty()) SlimText(r.plainWhy.take(2).joinToString(" · "), 14.5.sp, FontWeight.Normal, cs.error, fit = true)
    }
    ActionButton(if (taken) "Got it" else "Get", if (taken) Glyph.Check else Glyph.Download, onGet, primary = best && !taken, enabled = !taken)
}

/** A copy in a TV's list: OK gets it. */
@Composable
private fun TvReleaseRow(r: Release, taken: Boolean, modifier: Modifier, onFocused: () -> Unit, onClick: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    Row(
        modifier.fillMaxWidth().heightIn(min = 62.dp).tvRowTap(onFocused = onFocused, onClick = onClick).padding(horizontal = 14.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            SlimText(r.friendly, 18.sp, FontWeight.Medium, fit = true)
            SlimText(r.line, 15.5.sp, FontWeight.Normal, cs.soft, fit = true)
            if (r.plainWhy.isNotEmpty()) SlimText(r.plainWhy.take(2).joinToString(" · "), 15.sp, FontWeight.Normal, cs.error, fit = true)
        }
        Icon(if (taken) Glyph.Check else Glyph.Download, if (taken) "Downloading" else "Download", Modifier.size(20.dp))
    }
}

/** For a show: which season or episode to look for, then its releases. A movie goes straight to them. */
@Composable
fun ReleaseChooser(client: ArrClient, item: MediaItem, show: ShowEpisodes?, startSeason: Int?, onDismiss: () -> Unit) {
    val id = item.id ?: return
    if (show == null) { ReleaseSheet(client, ReleaseTarget.Movie(id), item.title, onDismiss = onDismiss); return }
    var season by remember { mutableStateOf(startSeason) }
    var pick by remember { mutableStateOf<Pair<ReleaseTarget, String>?>(null) }
    val chosen = pick
    if (chosen != null) { ReleaseSheet(client, chosen.first, chosen.second, back = item.title, onDismiss = onDismiss); return }
    val now = season?.takeIf { it in show.seasons }
    // A new sheet per step, so each starts at its top with the remote on its first row.
    androidx.compose.runtime.key(now) {
        val tv = LocalIsTv.current
        AppSheet(onDismiss, if (now == null) "Choose a season" else "Choose a release for", foot = if (tv) null else ({ sheet -> SideButton("Cancel", { sheet.close {} }) })) { _ ->
            if (now == null) show.seasons.keys.forEach { n -> SlimRow(seasonName(n), { season = n }, height = 52.dp, chevron = true) }
            else {
                val rows = show.seasons.getValue(now)
                val other = @Composable { if (show.seasons.size > 1) SlimRow("Another season", { season = null }, sub = otherSeasons(show.seasons.keys.filter { it != now }), height = if (tv) 66.dp else 60.dp, chevron = true) }
                SlimRow("All of ${seasonName(now).replaceFirstChar { it.lowercase() }}", { pick = ReleaseTarget.Season(id, now) to "${item.title}, ${seasonName(now)}" }, height = if (tv) 66.dp else 60.dp, chevron = true, sub = rows.count { it.missing }.let { if (it == 0) rows.onDiskText() else "$it of ${rows.size} missing" })
                @Composable fun line(e: EpisodeRow) {
                    val ep = e.sonarr ?: return
                    SlimRow("${e.number}. ${e.title}", { pick = ReleaseTarget.Episode(ep.id) to "${item.title}, ${ep.label}" }, sub = e.line, height = if (tv) 66.dp else 60.dp, chevron = true)
                }
                val (missing, have) = rows.partition { it.missing }
                missing.forEach { line(it) }
                other()
                // For a better copy of what is already there.
                if (have.any { it.sonarr != null }) SlimHeading("Already on the disk or still to come", if (tv) Modifier.padding(start = 14.dp) else Modifier)
                have.forEach { line(it) }
            }
        }
    }
}

/** "1, 3 or specials"; many are counted. */
private fun otherSeasons(n: List<Int>): String {
    val names = n.filter { it > 0 }.sorted().let { l -> if (l.size > 6) listOf("${l.first()} to ${l.last()}") else l.map { "$it" } } + (if (0 in n) listOf("specials") else emptyList())
    return if (names.size < 2) names.joinToString().replaceFirstChar { it.uppercase() } else names.dropLast(1).joinToString(", ") + " or " + names.last()
}
