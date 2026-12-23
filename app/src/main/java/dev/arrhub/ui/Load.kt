package dev.arrhub.ui

import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.Inbox
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.background
import androidx.compose.ui.draw.clip
import dev.arrhub.ui.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException

sealed interface Load<out T> {
    data object Loading : Load<Nothing>
    data class Ok<T>(val value: T) : Load<T>
    /** [unreachable]: no answer at all (offline, wrong address), rather than an answer that says no. */
    data class Failed(val message: String, val unreachable: Boolean = false) : Load<Nothing>
}

/**
 * [reload] loads again and shows an error if that fails. [refresh] is the background kind (something
 * changed on the server): if it fails, the list already on screen stays.
 */
class Loader<T>(val state: Load<T>, val reload: () -> Unit, val refresh: () -> Unit = reload)

/** Runs [block] when a key changes or when reload() is called. Keeps the last value while reloading. */
@Composable
fun <T> rememberLoader(vararg keys: Any?, block: suspend () -> T): Loader<T> {
    var tick by remember { mutableIntStateOf(0) }
    var quiet by remember { mutableStateOf(false) }
    var state by remember(*keys) { mutableStateOf<Load<T>>(Load.Loading) }
    LaunchedEffect(*keys, tick) {
        if (state !is Load.Ok) state = Load.Loading
        val keepOnError = quiet && state is Load.Ok
        quiet = false
        state = try {
            Load.Ok(block())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (keepOnError) return@LaunchedEffect
            Load.Failed(
                e.message ?: e::class.simpleName ?: "Something went wrong",
                unreachable = e is java.io.IOException && e !is dev.arrhub.api.ArrApiException,
            )
        }
    }
    return Loader(state, reload = { tick++ }, refresh = { quiet = true; tick++ })
}

@Composable
fun <T> LoadContent(loader: Loader<T>, content: @Composable (T) -> Unit) {
    when (val s = loader.state) {
        Load.Loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        is Load.Failed -> ErrorBox(s.message, loader.reload)
        is Load.Ok -> content(s.value)
    }
}

@Composable
fun ErrorBox(message: String, retry: () -> Unit) {
    Column(
        Modifier.fillMaxSize().padding(horizontal = 32.dp, vertical = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        StateIcon(androidx.compose.material.icons.Icons.Filled.CloudOff, MaterialTheme.colorScheme.error)
        Text("Couldn't reach the server", style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
        Text(
            message, textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.widthIn(max = 420.dp),
        )
        Button(onClick = retry, contentPadding = ButtonPadding) { ButtonLabel("Try again") }
    }
}

/**
 * Empty state: a soft round icon over a short line of text, centred. The same look on every screen,
 * so "nothing here" never reads as "still loading" or "broken".
 */
@Composable
fun EmptyBox(
    text: String, icon: androidx.compose.ui.graphics.vector.ImageVector = dev.arrhub.ui.Glyph.Activity,
    /** One way out, such as "Show everything". */
    action: Pair<String, () -> Unit>? = null,
) {
    Column(
        Modifier.fillMaxSize().padding(horizontal = 32.dp, vertical = 24.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        StateIcon(icon, MaterialTheme.colorScheme.onSurfaceVariant)
        Text(
            text, textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.widthIn(max = 420.dp),
        )
        if (action != null) OutlineSlim(action.first, action.second, corner = 14.dp, fontSize = 14.sp, pad = 18.dp)
    }
}

@Composable
private fun StateIcon(icon: androidx.compose.ui.graphics.vector.ImageVector, tint: androidx.compose.ui.graphics.Color) {
    Box(
        // A hairline ring, no fill: the same family as the bar's round buttons.
        Modifier.size(56.dp).border(1.dp, MaterialTheme.colorScheme.outlineVariant, androidx.compose.foundation.shape.CircleShape),
        contentAlignment = Alignment.Center,
    ) { androidx.compose.material3.Icon(icon, null, Modifier.size(26.dp), tint = tint) }
}
