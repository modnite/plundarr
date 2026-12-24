package dev.arrhub.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.arrhub.api.MediaItem
import dev.arrhub.api.RadarrClient
import dev.arrhub.api.describe
import dev.arrhub.api.upgrade
import dev.arrhub.api.upgradeAll
import dev.arrhub.jellyfin.AppScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/**
 * Looking for better copies takes minutes, so it doesn't belong to the page that started it: closing the page leaves
 * it running, and coming back shows it still at work.
 */
object Upgrades {
    private val busy = mutableStateMapOf<Int, Unit>()
    /** "2 of 5" while "Upgrade all" runs. */
    var all by mutableStateOf<String?>(null)
        private set

    fun running(item: MediaItem) = item.id != null && busy.containsKey(item.id)

    fun start(radarr: RadarrClient, item: MediaItem, say: (String) -> Unit) {
        val id = item.id ?: return
        if (running(item)) return
        busy[id] = Unit
        AppScope.launch {
            val text = try { radarr.upgrade(item).describe(item.title) } catch (e: CancellationException) { throw e }
            catch (e: Exception) { "Couldn't search for an upgrade: ${e.message ?: "unknown error"}" }
            finally { busy.remove(id) }
            say(text)
        }
    }

    fun startAll(radarr: RadarrClient, items: List<MediaItem>, say: (String) -> Unit) {
        if (all != null || items.isEmpty()) return
        all = "1 of ${items.size}"
        AppScope.launch {
            val text = try { radarr.upgradeAll(items) { n, total -> all = "$n of $total" } } finally { all = null }
            say(text)
        }
    }
}
