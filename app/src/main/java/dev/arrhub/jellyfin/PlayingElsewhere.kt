package dev.arrhub.jellyfin

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import dev.arrhub.AppGraph
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

/** What is on at another player, for the strip above the library. */
data class PlayingElsewhere(val sessionId: String, val device: String, val title: String, val picture: String, val progress: Float, val detail: String = "")

/**
 * Another Jellyfin player (a TV, a browser) with something on right now that the remote can control, or null.
 * Asked every 10 seconds while the screen is visible, so the library can offer the remote in one tap.
 */
@Composable
fun rememberPlayingElsewhere(): PlayingElsewhere? {
    val config by AppGraph.jellyfinStore.config.collectAsState(initial = null)
    val c = config?.takeIf { it.isReady }
    var playing by remember(c) { mutableStateOf<PlayingElsewhere?>(null) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(c, lifecycle) {
        if (c == null) return@LaunchedEffect
        val client = JellyfinClient(c)
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                playing = try {
                    val on = client.sessions().filter { it.controllable && it.nowPlaying != null }
                    // Your own player first, then anyone's (an API key sees the whole house).
                    (on.firstOrNull { it.userName != null && it.userName == c.userName } ?: on.firstOrNull())?.let { s ->
                        val now = s.nowPlaying!!
                        PlayingElsewhere(
                            s.id, s.deviceName, now.title,
                            // Episodes have a wide still; films a wide backdrop.
                            if (now.seriesName != null) client.imageUrl(now.id) else client.backdropUrl(now.id),
                            now.runTimeTicks?.takeIf { it > 0 }?.let { s.positionTicks.toFloat() / it } ?: 0f,
                            if (now.season != null && now.episode != null) "Season ${now.season}, episode ${now.episode}" else "",
                        )
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
                delay(10_000)
            }
        }
    }
    return playing
}

/** "Harbour S02E03" or "Saltwater": the short name for one line. */
val JfNowPlaying.shortTitle: String
    get() = if (seriesName != null && season != null && episode != null) "%s S%02dE%02d".format(seriesName, season, episode) else title
