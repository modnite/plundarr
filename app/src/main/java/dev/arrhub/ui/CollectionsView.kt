package dev.arrhub.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import dev.arrhub.api.CollectionMovie
import dev.arrhub.api.MovieCollection
import dev.arrhub.api.RadarrClient
import dev.arrhub.api.addMissing
import dev.arrhub.api.setCollectionMonitored
import kotlinx.coroutines.launch

/** Adds [movies] of a collection: asks for quality and folder first. */
@Composable
internal fun CollectionAdd(client: RadarrClient, c: MovieCollection, movies: List<CollectionMovie>, onDismiss: () -> Unit, onDone: (String) -> Unit) {
    val name = c.title.collectionName()
    AddOptionsDialog(
        client = client,
        title = if (movies.size == 1) "Add ${movies[0].title}" else "Add ${movies.size} from $name",
        confirmLabel = if (movies.size == 1) "Add" else "Add ${movies.size}",
        subtitle = movies.singleOrNull()?.let { "${releasedText(it)} · Movie" },
        picture = movies.singleOrNull()?.posterUrl,
        onDismiss = onDismiss,
        onConfirm = { opts ->
            val only = movies.map { it.tmdbId }.toSet()
            val (n, failed) = client.addMissing(c.copy(movies = c.movies.filter { it.inLibrary || it.tmdbId in only }), opts)
            if (movies.size == 1 && failed.isEmpty()) "Added ${movies[0].title}" else "Added $n from $name" + if (failed.isNotEmpty()) ". ${failed.size} failed: ${failed.take(3).joinToString()}" else ""
        },
        onDone = onDone,
    )
}

/** Follows a collection: Radarr adds its new movies by itself, with the options asked for here. */
@Composable
internal fun CollectionFollow(client: RadarrClient, c: MovieCollection, onDismiss: () -> Unit, onDone: (String) -> Unit) = AddOptionsDialog(
    client = client, title = "Follow ${c.title.collectionName()}", confirmLabel = "Follow", onDismiss = onDismiss,
    onConfirm = { opts -> client.setCollectionMonitored(c, true, opts); "Following ${c.title.collectionName()}" }, onDone = onDone,
)

/** Under these keys a collection is picked in the library's grid. */
internal fun collectionKey(tmdbId: Int?) = "c$tmdbId"

/** What can be done with several collections at once: add what is missing from them, follow them, stop following them. */
@Composable
internal fun CollectionBulk(client: RadarrClient, shown: List<Int>, info: Map<Int, MovieCollection>, picks: Picks, onChanged: (String) -> Unit) {
    var adding by remember { mutableStateOf(false) }
    var following by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val chosen = shown.filter { collectionKey(it) in picks }.mapNotNull { info[it] }
    val missing = chosen.sumOf { it.missing.size }
    val word = if (chosen.size == 1) chosen[0].title.collectionName() else plural(chosen.size, "collection")
    fun stop() {
        busy = true
        scope.launch {
            var failed = 0
            for (c in chosen.filter { it.monitored }) try { client.setCollectionMonitored(c, false, null) }
            catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { failed++ }
            busy = false; picks.stop()
            onChanged(if (failed == 0) "Stopped following $word" else "$failed couldn't be changed")
        }
    }
    SideEffect {
        if (picks.on) {
            picks.there = shown.map(::collectionKey)
            picks.actions = listOfNotNull(
                BulkAction(Glyph.Download, "Add missing", missing > 0 && !busy) { adding = true },
                if (dev.arrhub.auth.OwnKey.limited) null else BulkAction(Glyph.BookmarkFilled, "Follow", chosen.any { !it.monitored } && !busy) { following = true },
                if (dev.arrhub.auth.OwnKey.limited) null else BulkAction(Glyph.Close, "Stop following", chosen.any { it.monitored } && !busy) { stop() },
            )
        }
    }
    if (adding) AddOptionsDialog(
        client = client, title = "Add ${plural(missing, "missing movie")}", confirmLabel = "Add", subtitle = word, onDismiss = { adding = false },
        onConfirm = { opts ->
            var added = 0
            val failed = mutableListOf<String>()
            for (c in chosen) client.addMissing(c, opts).let { (n, f) -> added += n; failed += f }
            "Added ${plural(added, "movie")}" + if (failed.isNotEmpty()) ". ${failed.size} failed: ${failed.take(3).joinToString()}" else ""
        },
        onDone = { adding = false; picks.stop(); onChanged(it) },
    )
    if (following) AddOptionsDialog(
        client = client, title = "Follow $word", confirmLabel = "Follow", onDismiss = { following = false },
        onConfirm = { opts -> for (c in chosen.filter { !it.monitored }) client.setCollectionMonitored(c, true, opts); "Following $word" },
        onDone = { following = false; picks.stop(); onChanged(it) },
    )
}
