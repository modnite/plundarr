package dev.arrhub.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import dev.arrhub.api.ArrClient
import dev.arrhub.api.MediaItem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The Monitored button of a title's page, on the phone and the TV. */
class Monitoring(private val client: ArrClient, private val item: MediaItem, private val scope: CoroutineScope, private val onText: String, private val offText: String) {
    var on by mutableStateOf(item.monitored)
        private set
    private var saving = false
    private var touched = false

    /** The library's copy can be old, so the page asks the server when it opens. A press in the meantime wins. */
    suspend fun check() {
        val now = client.isMonitored(item) ?: return
        if (!touched) on = now
    }

    /** Saves the change, also when the page is closed right after the press, and has the library follow. */
    fun set(want: Boolean, say: (String) -> Unit) {
        if (saving) return
        saving = true
        touched = true
        on = want
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            withContext(NonCancellable) {
                try {
                    client.setMonitored(item, want)
                    LibraryRefresh.request(client.service)
                    say(if (want) onText else offText)
                } catch (e: Exception) {
                    on = !want
                    say("Couldn't change monitoring: ${e.message ?: "unknown error"}")
                } finally { saving = false }
            }
        }
    }
}

@Composable
fun rememberMonitoring(client: ArrClient, item: MediaItem, onText: String, offText: String): Monitoring {
    val scope = rememberCoroutineScope()
    val m = remember(client, item.id) { Monitoring(client, item, scope, onText, offText) }
    LaunchedEffect(m) { if (item.inLibrary) m.check() }
    return m
}
