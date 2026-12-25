package dev.arrhub.ui

import androidx.compose.runtime.Composable
import dev.arrhub.api.CollectionMovie
import dev.arrhub.api.MovieCollection
import dev.arrhub.api.RadarrClient
import dev.arrhub.api.addMissing
import dev.arrhub.api.setCollectionMonitored

/** Adds [movies] of a collection: asks for quality and folder first. */
@Composable
internal fun CollectionAdd(client: RadarrClient, c: MovieCollection, movies: List<CollectionMovie>, onDismiss: () -> Unit, onDone: (String) -> Unit) {
    val name = c.title.collectionName()
    AddOptionsDialog(
        client = client,
        title = if (movies.size == 1) "Add ${movies[0].title}" else "Add ${movies.size} from $name",
        confirmLabel = if (movies.size == 1) "Add" else "Add ${movies.size}",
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
