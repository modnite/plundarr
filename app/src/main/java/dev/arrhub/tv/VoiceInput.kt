package dev.arrhub.tv

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Mic
import dev.arrhub.ui.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import dev.arrhub.ui.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import dev.arrhub.ui.ButtonLabel
import dev.arrhub.ui.TextButtonPadding

/** Voice search. [start] is null when the device has no speech recognition at all (hide the mic then). */
class VoiceInput(val start: (() -> Unit)?, val listening: Boolean, val partial: String, val cancel: () -> Unit)

/**
 * Speech-to-text for the search field. Works with a phone's mic and with a TV remote's mic.
 * Prefers the system's own voice screen (no permission needed). If the device has none, as on some
 * TV boxes, it listens in-app with SpeechRecognizer, which asks once for microphone access.
 */
@Composable
fun rememberVoiceInput(prompt: String, onText: (String) -> Unit): VoiceInput {
    val ctx = LocalContext.current
    val latest by rememberUpdatedState(onText)
    var listening by remember { mutableStateOf(false) }
    var partial by remember { mutableStateOf("") }

    val intent = remember(prompt) {
        Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_PROMPT, prompt)
            .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
    }
    val hasVoiceScreen = remember(ctx) { intent.resolveActivity(ctx.packageManager) != null }
    val recognizer = remember(ctx) {
        if (SpeechRecognizer.isRecognitionAvailable(ctx)) runCatching { SpeechRecognizer.createSpeechRecognizer(ctx) }.getOrNull() else null
    }
    DisposableEffect(recognizer) { onDispose { recognizer?.destroy() } }

    val screen = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        r.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.takeIf { it.isNotBlank() }?.let(latest)
    }

    fun listenInApp() {
        val rec = recognizer ?: return
        partial = ""
        listening = true
        rec.setRecognitionListener(object : RecognitionListener {
            override fun onResults(results: Bundle?) {
                listening = false
                results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.takeIf { it.isNotBlank() }?.let(latest)
            }
            override fun onPartialResults(results: Bundle?) {
                results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.let { partial = it }
            }
            override fun onError(error: Int) { listening = false }
            override fun onReadyForSpeech(params: Bundle?) {}
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })
        rec.startListening(Intent(intent).putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true))
    }

    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok -> if (ok) listenInApp() }

    fun startInApp() {
        if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) listenInApp()
        else permission.launch(Manifest.permission.RECORD_AUDIO)
    }

    val start: (() -> Unit)? = when {
        hasVoiceScreen -> ({
            try { screen.launch(intent) } catch (_: ActivityNotFoundException) { startInApp() }
        })
        recognizer != null -> ({ startInApp() })
        else -> null
    }
    return VoiceInput(
        start = start,
        listening = listening,
        partial = partial,
        cancel = { recognizer?.cancel(); listening = false },
    )
}

/** Shown only while listening in-app (the system voice screen draws its own). */
@Composable
fun VoiceListeningDialog(voice: VoiceInput) {
    if (!voice.listening) return
    val tv = LocalIsTv.current
    val accent = dev.arrhub.ui.LocalAccent.current
    dev.arrhub.ui.AppSheet(voice.cancel, "Say a movie or show name", foot = { sheet -> dev.arrhub.ui.SideButton("Cancel", { sheet.close {} }) }) {
        androidx.compose.foundation.layout.Column(Modifier.fillMaxWidth().padding(vertical = if (tv) 50.dp else 12.dp), horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally) {
            androidx.compose.foundation.layout.Box(
                Modifier.size(if (tv) 130.dp else 104.dp).background(if (tv) androidx.compose.ui.graphics.Color(0x24FFFFFF) else accent, androidx.compose.foundation.shape.CircleShape), contentAlignment = androidx.compose.ui.Alignment.Center,
            ) { Icon(dev.arrhub.ui.Glyph.Mic, null, Modifier.size(if (tv) 58.dp else 46.dp), tint = if (tv) MaterialTheme.colorScheme.onSurface else dev.arrhub.ui.onColorFor(accent)) }
            dev.arrhub.ui.SlimText(if (voice.partial.isBlank()) "Listening" else "\u201C${voice.partial}\u201D", if (tv) 23.sp else 21.sp, androidx.compose.ui.text.font.FontWeight.Normal, modifier = Modifier.padding(top = if (tv) 26.dp else 18.dp), fit = true)
        }
    }
}
