package dev.arrhub.auth

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.arrhub.AppGraph
import dev.arrhub.api.ArrApiException
import dev.arrhub.api.ArrHttp
import dev.arrhub.jellyfin.JellyfinAuth
import dev.arrhub.jellyfin.JellyfinClient
import dev.arrhub.jellyfin.JellyfinConfig
import dev.arrhub.jellyfin.JellyfinException
import dev.arrhub.jellyfin.PlundarrServer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import okhttp3.HttpUrl.Companion.toHttpUrl

/**
 * Movies and shows for anyone who signs in to Jellyfin through Plundarr Server: it gives this device a key of its own that
 * can do what that account may. Servers linked another way (a code, a backup, typed in) are left alone.
 */
object OwnKey {
    private val busy = Mutex()
    private var prefs: SharedPreferences? = null

    /** This account can't look after the library (remove, monitor, choose releases), so those buttons stay away. */
    var limited by mutableStateOf(false)
        private set

    fun init(context: Context) {
        prefs = context.applicationContext.getSharedPreferences("own_key", Context.MODE_PRIVATE)
        limited = prefs?.getBoolean("limited", false) == true
    }

    /** Someone gave only Plundarr's address: Jellyfin is under /jellyfin there. */
    suspend fun at(c: JellyfinConfig): JellyfinConfig =
        if (c.urlBase.trim('/', ' ').isEmpty() && PlundarrServer.isPlundarr(c.baseUrl)) c.copy(urlBase = "/jellyfin") else c

    /** After signing in. Throws when there is nothing to browse yet and Plundarr didn't answer. */
    suspend fun signedIn(j: JellyfinConfig) {
        try { link(j) } catch (e: CancellationException) { throw e } catch (e: Exception) {
            if (AppGraph.credentialStore.configs.first().isEmpty()) throw JellyfinException("You are signed in, but the movies and shows didn't answer. Try again.", cause = e)
        }
    }

    /** When the app opens: a key that no longer works is replaced, and what the account may do can have changed. */
    suspend fun check() {
        val j = AppGraph.jellyfinStore.current() ?: return
        try {
            val links = ours()
            if (links.isNotEmpty() && root(j) == links.first().baseUrl.substringBeforeLast('/')) try {
                val me = ArrHttp.getUrl(links.first(), "${root(j)}/plundarr/v1/me".toHttpUrl()) as? JsonObject
                text(me, "role")?.let(::role)
                return
            } catch (e: ArrApiException) { if (e.code != 401) return }
            link(j)
        } catch (e: CancellationException) { throw e } catch (e: Exception) { /* next time */ }
    }

    /** Signed out of Jellyfin: the key ended with it. */
    suspend fun forget() = withContext(NonCancellable) {
        ours().forEach { AppGraph.credentialStore.clear(it.service) }
        prefs?.edit()?.clear()?.apply()
        limited = false
    }

    private fun root(j: JellyfinConfig): String? =
        j.baseUrl.takeIf { j.isReady && j.auth == JellyfinAuth.USER && it.endsWith("/jellyfin") }?.removeSuffix("/jellyfin")

    private suspend fun link(j: JellyfinConfig) = busy.withLock {
        val linked = AppGraph.credentialStore.configs.first()
        val mine = ours()
        if (linked.size > mine.size) { if (mine.isEmpty()) forget(); return@withLock } // linked another way
        val root = root(j)?.takeIf { PlundarrServer.isPlundarr(it) }
        if (root == null) { if (mine.isNotEmpty() && root(j) == null) forget(); return@withLock }
        val got = try { ArrHttp.ask("$root/plundarr/v1/link".toHttpUrl(), JellyfinClient.authHeader(j.token)) as? JsonObject } catch (e: ArrApiException) {
            if (e.code == 404) return@withLock // an older Plundarr Server
            throw e
        }
        val servers = ((got?.get("file") as? JsonObject)?.get("servers") as? JsonArray).orEmpty().filterIsInstance<JsonObject>().mapNotNull { s ->
            ServerConfig(
                ArrService.library.firstOrNull { it.name == text(s, "service") } ?: return@mapNotNull null,
                text(s, "host") ?: return@mapNotNull null, (s["port"] as? JsonPrimitive)?.intOrNull ?: 443,
                (s["useHttps"] as? JsonPrimitive)?.contentOrNull == "true", text(s, "apiKey") ?: return@mapNotNull null, text(s, "urlBase").orEmpty(),
            )
        }
        // The first one saved replaces the setup page, which must not stop the second.
        withContext(NonCancellable) {
            prefs?.edit()?.putInt("key", servers.firstOrNull()?.apiKey.hashCode())?.apply()
            text(got, "role")?.let(::role)
            servers.forEach { AppGraph.credentialStore.save(it) }
        }
    }

    private fun role(r: String) {
        limited = r != "admin"
        prefs?.edit()?.putBoolean("limited", limited)?.apply()
    }

    private suspend fun ours(): List<ServerConfig> {
        val p = prefs?.takeIf { it.contains("key") } ?: return emptyList()
        return AppGraph.credentialStore.configs.first().values.filter { it.apiKey.hashCode() == p.getInt("key", 0) }
    }

    private fun text(o: JsonObject?, k: String) = (o?.get(k) as? JsonPrimitive)?.contentOrNull
}
