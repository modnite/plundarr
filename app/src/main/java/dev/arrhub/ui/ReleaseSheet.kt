package dev.arrhub.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.clickable
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.arrhub.api.ArrClient
import dev.arrhub.api.MediaItem
import dev.arrhub.api.Release
import dev.arrhub.api.ReleaseTarget
import dev.arrhub.api.formatBytesPublic
import dev.arrhub.jellyfin.AppScope
import dev.arrhub.jellyfin.findReleases
import dev.arrhub.jellyfin.take
import dev.arrhub.tv.LocalIsTv
import kotlinx.coroutines.launch

/** How many releases are listed before "Show more": a popular movie has hundreds. */
private const val PAGE = 30

/** Every copy the indexers have of a movie, a season or an episode, to pick one by hand. */
@Composable
fun ReleaseSheet(client: ArrClient, what: ReleaseTarget, name: String, onDismiss: () -> Unit) {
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
    AppSheet(onDismiss, "Choose a release") { _ ->
        SlimText(name, 14.sp, FontWeight.Medium, cs.onSurfaceVariant, Modifier.padding(horizontal = if (LocalIsTv.current) 14.dp else 0.dp).padding(bottom = 8.dp), maxLines = 2)
        when (val s = loader.state) {
            Load.Loading -> {
                ProgressBar(Modifier.fillMaxWidth().padding(vertical = 14.dp))
                Note(if (longer) "Asking every indexer. This can take a minute." else "Asking every indexer.")
            }
            is Load.Failed -> { Note("The search didn't work: ${s.message}"); SlimRow("Search again", loader.reload, height = 52.dp, divider = false) }
            is Load.Ok -> {
                if (s.value.isEmpty()) { Note("None of your indexers has it right now."); SlimRow("Search again", loader.reload, height = 52.dp, divider = false) }
                s.value.take(most).forEach { r -> ReleaseRow(r, r.guid in taken) { if (r.rejected) ask = r else take(r) } }
                if (s.value.size > most) SlimRow("Show more", { most += PAGE }, value = "${s.value.size - most} left", height = 52.dp, divider = false)
                else if (s.value.any { it.quick }) SlimRow("Search longer", { longer = true }, height = 52.dp, divider = false)
            }
        }
    }
    ask?.let { r ->
        Ask("Download it anyway?", r.why.joinToString(". ").ifBlank { "It was turned down." }, "Download", onDismiss = { ask = null }) { take(r) }
    }
}

@Composable
private fun Note(text: String) = Text(
    text, Modifier.padding(horizontal = if (LocalIsTv.current) 14.dp else 0.dp, vertical = 8.dp),
    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
)

@Composable
private fun ReleaseRow(r: Release, taken: Boolean, onClick: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    val tv = LocalIsTv.current
    Column {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 64.dp)
                .let { if (tv) it.tvRowTap(onClick = onClick).padding(horizontal = 14.dp) else it.softTap(Modifier.clickable(onClick = onClick)) },
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(Modifier.weight(1f).padding(vertical = 9.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    r.title, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.sp, lineHeight = 18.sp, fontWeight = FontWeight.SemiBold),
                    color = if (r.rejected) cs.onSurfaceVariant else cs.onSurface,
                )
                SlimText(listOfNotNull(r.quality, formatBytesPublic(r.size), r.age).joinToString(" · "), 13.sp, FontWeight.Medium, cs.onSurfaceVariant)
                SlimText(listOf(r.source, r.indexer).filter { it.isNotBlank() }.joinToString(" · "), 13.sp, FontWeight.Medium, cs.onSurfaceVariant)
                if (r.why.isNotEmpty()) SlimText(r.why.joinToString(" · "), 12.sp, FontWeight.Medium, cs.primary, maxLines = 2)
            }
            Icon(if (taken) Glyph.Check else Glyph.Download, if (taken) "Downloading" else "Download", Modifier.size(20.dp), tint = if (taken) cs.primary else cs.onSurface)
        }
        if (!tv) HorizontalDivider(thickness = 1.dp, color = cs.outlineVariant)
    }
}

/** For a show: which season or episode to look for, then its releases. A movie goes straight to them. */
@Composable
fun ReleaseChooser(client: ArrClient, item: MediaItem, show: ShowEpisodes?, startSeason: Int?, onDismiss: () -> Unit) {
    val id = item.id ?: return
    if (show == null) { ReleaseSheet(client, ReleaseTarget.Movie(id), item.title, onDismiss); return }
    var season by remember { mutableStateOf(startSeason) }
    var pick by remember { mutableStateOf<Pair<ReleaseTarget, String>?>(null) }
    val chosen = pick
    if (chosen != null) { ReleaseSheet(client, chosen.first, chosen.second, onDismiss); return }
    val now = season?.takeIf { it in show.seasons }
    // A new sheet per step, so each starts at its top with the remote on its first row.
    androidx.compose.runtime.key(now) {
        AppSheet(onDismiss, if (now == null) "Choose a season" else "Choose a release") { _ ->
            if (now == null) show.seasons.keys.forEach { n -> SlimRow(seasonName(n), { season = n }, height = 52.dp, chevron = true) }
            else {
                val rows = show.seasons.getValue(now)
                if (show.seasons.size > 1) SlimRow("Another season", { season = null }, height = 52.dp, chevron = true)
                SlimRow("All of ${seasonName(now)}", { pick = ReleaseTarget.Season(id, now) to "${item.title}, ${seasonName(now)}" }, height = 52.dp, chevron = true)
                rows.forEach { e ->
                    val ep = e.sonarr ?: return@forEach
                    SlimRow("${e.number}. ${e.title}", { pick = ReleaseTarget.Episode(ep.id) to "${item.title}, ${ep.label}" }, sub = e.line, height = 60.dp, chevron = true)
                }
            }
        }
    }
}
