package dev.arrhub.api

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/**
 * What the servers answered last time, so a page opens with that at once and the new answer follows. Only the library
 * lists, in this app's own cache folder; no keys. Logging out clears it.
 */
object LastSeen {
    private var folder: File? = null

    fun init(context: Context) { folder = File(context.applicationContext.cacheDir, "last-seen") }

    private fun file(key: String) = folder?.let { d ->
        File(d, MessageDigest.getInstance("SHA-256").digest(key.encodeToByteArray()).joinToString("") { "%02x".format(it) })
    }

    private val early = ConcurrentHashMap<String, Deferred<Any?>>()
    private var started = false
    private var watching: Job? = null

    /** Reads the libraries while the app is still drawing its first screen; [ready] then has them at hand. */
    fun readEarly() {
        if (started) return
        started = true
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        watching = scope.launch { runCatching { dev.arrhub.jellyfin.readMatchesEarly() } }
        scope.launch {
            runCatching {
                dev.arrhub.AppGraph.credentialStore.configs.first().values.forEach { c ->
                    val client = ArrClient.forConfig(c)
                    early[client.lastKey] = async { client.readLastLibrary() }
                }
            }
        }
    }

    /** What [readEarly] found for [key], once: later it would be out of date. Without it, [read] does the work now. */
    @Suppress("UNCHECKED_CAST")
    suspend fun <T> ready(key: String, read: suspend () -> T?): T? {
        val found = early.remove(key)?.let { it.await() as T? } ?: read()
        // "Continue watching" comes with it: a page that opens without it moves under your finger a moment later.
        withTimeoutOrNull(500) { watching?.join() }
        return found
    }

    suspend fun read(key: String): String? = withContext(Dispatchers.IO) { runCatching { file(key)?.takeIf { it.isFile }?.readText() }.getOrNull() }

    /** Never in the way: a full disk only means the next start waits for the server again. */
    suspend fun write(key: String, text: String): Unit = withContext(Dispatchers.IO) {
        runCatching {
            val f = file(key) ?: return@runCatching
            f.parentFile?.mkdirs()
            val part = File.createTempFile("new", null, f.parentFile)
            part.writeText(text)
            if (!part.renameTo(f)) part.delete()
        }
    }

    fun clear() { early.clear(); runCatching { folder?.deleteRecursively() } }
}
