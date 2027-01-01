package dev.arrhub.tv.ui

import dev.arrhub.api.fanart
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.layout.layout
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.arrhub.api.CollectionMovie
import dev.arrhub.api.MediaItem
import dev.arrhub.api.MovieCollection
import dev.arrhub.api.RadarrClient
import dev.arrhub.api.asItem
import dev.arrhub.api.facts
import dev.arrhub.api.setCollectionMonitored
import dev.arrhub.jellyfin.JellyfinMatches
import dev.arrhub.ui.BigTitle
import dev.arrhub.ui.CollectionAdd
import dev.arrhub.ui.CollectionFollow
import dev.arrhub.ui.Glyph
import dev.arrhub.ui.SlimText
import dev.arrhub.ui.collectionName
import dev.arrhub.ui.rememberSay
import dev.arrhub.ui.soft
import dev.arrhub.ui.tileStatus
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** One collection: adding what is missing, following it, and its movies, the ones you have first. */
@Composable
fun TvCollection(
    client: RadarrClient, c: MovieCollection?, have: List<MediaItem>, name: String, matches: JellyfinMatches?, downloading: Map<Int, Int>,
    onBack: () -> Unit, onChanged: (String) -> Unit, onOpen: (MediaItem) -> Unit,
) {
    BackHandler(onBack = onBack)
    val scope = rememberCoroutineScope()
    val say = rememberSay()
    val missing = c?.missing.orEmpty()
    val title = (c?.title ?: name).collectionName()
    var adding by remember { mutableStateOf<List<CollectionMovie>?>(null) }
    var following by remember { mutableStateOf(false) }
    var followed by remember(c) { mutableStateOf(c?.monitored == true) }
    var busy by remember(c) { mutableStateOf(false) }
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { repeat(3) { delay(if (it == 0) 80 else 300); if (runCatching { first.requestFocus() }.isSuccess) return@LaunchedEffect } }
    TvArt(c?.fanart ?: have.firstOrNull()?.facts()?.fanartUrl, ArtFade.COLLECTION) {
        Column(Modifier.fillMaxSize().padding(top = 52.dp)) {
            Column(Modifier.padding(horizontal = TvDims.edge)) {
                BigTitle(title, Modifier.padding(end = 280.dp), 48f)
                SlimText(if (c != null) "${c.have} of ${c.movies.size} in your library" else "${have.size} in your library", 17.sp, FontWeight.Normal, MaterialTheme.colorScheme.soft, Modifier.padding(top = 4.dp, bottom = 16.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (missing.isNotEmpty()) TvButton(if (missing.size == 1) "Add the missing one" else "Add the ${missing.size} missing", { adding = missing }, Modifier.focusRequester(first), icon = Glyph.Download, height = 54.dp)
                    if (c != null && !dev.arrhub.auth.OwnKey.limited) TvButton(if (followed) "Following" else "Follow", {
                        if (!followed) following = true
                        else {
                            busy = true
                            scope.launch {
                                runCatching { client.setCollectionMonitored(c, false, null) }.onSuccess { followed = false; onChanged("Stopped following $title") }.onFailure { say(it.message ?: "That didn't work.") }
                                busy = false
                            }
                        }
                    }, if (missing.isEmpty()) Modifier.focusRequester(first) else Modifier, icon = if (followed) Glyph.BookmarkFilled else Glyph.Bookmark, height = 54.dp, enabled = !busy)
                }
            }
            val all = remember(have, missing) { have.map { it to null } + missing.map { it.asItem() to it } }
            LazyRow(Modifier.padding(top = 14.dp), contentPadding = PaddingValues(start = TvDims.edge, end = TvDims.edge, bottom = 14.dp), horizontalArrangement = Arrangement.spacedBy(TvDims.gap)) {
                itemsIndexed(all, key = { i, _ -> i }) { i, (m, away) ->
                    val starts = i == 0 || i == have.size
                    Column(Modifier.padding(start = if (i == have.size && i > 0) 32.dp else 0.dp)) {
                        Box(Modifier.height(34.dp)) { if (starts) TvLabel(if (away == null) "In your library" else "Not in your library", Modifier.unbound()) }
                        PosterCard(m, { onOpen(m) }, status = if (away != null) dev.arrhub.ui.releasedText(away) else tileStatus(m, matches?.forItem(client.service, m), matches, m.id?.let { downloading[it] }))
                    }
                }
            }
        }
    }
    adding?.let { list -> CollectionAdd(client, c!!, list, { adding = null }) { adding = null; onChanged(it) } }
    if (following && c != null) CollectionFollow(client, c, { following = false }) { following = false; followed = true; onChanged(it) }
}

/** A heading over one poster may be wider than it. */
private fun Modifier.unbound(): Modifier = layout { m, c -> val p = m.measure(c.copy(maxWidth = androidx.compose.ui.unit.Constraints.Infinity)); layout(minOf(p.width, c.maxWidth), p.height) { p.place(0, 0) } }
