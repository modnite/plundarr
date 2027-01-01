package dev.arrhub.auth

import android.os.Build
import dev.arrhub.AppGraph
import dev.arrhub.api.ArrApiException
import dev.arrhub.api.ArrHttp
import dev.arrhub.api.ArrJson
import dev.arrhub.jellyfin.JellyfinConfig
import dev.arrhub.jellyfin.PlundarrServer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request

/**
 * Moves this device to Plundarr Server's own https address when it has one that works everywhere.
 *
 * A device may be linked through an address that only works at home, or straight to Radarr, Sonarr and Jellyfin without
 * encryption. Plundarr Server says where it is reachable from everywhere; the links move there once that address answers,
 * and stay as they are when it doesn't. You stay signed in.
 */
object SafeAddress {
    @Volatile private var asked = 0L

    /**
     * Asks at most once an hour. Never throws: without an answer everything stays as it was. When nothing could be reached, as on
     * a TV whose network isn't up yet, it tries again a few times while the app is [open], and else the next time it opens.
     */
    suspend fun check(open: () -> Boolean) {
        if (System.currentTimeMillis() - asked < 3_600_000) return
        asked = System.currentTimeMillis()
        var asking = true
        try {
            for (pause in listOf(0L, 15_000, 60_000, 180_000, 600_000)) {
                delay(pause)
                if (pause > 0 && !open()) return // the first time it is only just opening
                asking = !withContext(Dispatchers.IO) { runCatching { move() }.getOrElse { it is ArrApiException } }
                if (!asking) return
            }
            asking = false
        } finally {
            if (asking) asked = 0
        }
    }

    /** False when Plundarr couldn't be reached, so that it is worth another try soon. Once a key was asked for it isn't. */
    private suspend fun move(): Boolean {
        val links = AppGraph.credentialStore.allConfigs.first()
        val from = links.values.filter { it.service.isLibrary }.firstNotNullOfOrNull { c -> PlundarrServer.root(c, again = true)?.let { c to it } } ?: return false
        val (link, root) = from
        val said = ArrHttp.getUrl(link, "$root/plundarr/v1/address".toHttpUrl()) as? JsonObject
        val to = (said?.get("address") as? JsonPrimitive)?.contentOrNull?.toHttpUrlOrNull()?.takeIf { it.isHttps } ?: return true
        if (!answers(to)) return false
        val jellyfin = AppGraph.jellyfinStore.current()
        if (root.toHttpUrlOrNull() == to) { // the servers are there already
            if (jellyfin != null) moveJellyfin(jellyfin, to)
            return true
        }
        val direct = links.values.filter { !it.throughPlundarr(root) && it.apiKey.isNotBlank() }
        val moved = links.values.filter { it.throughPlundarr(root) }.map { it.at(to) } + if (direct.isEmpty()) emptyList() else own(to, direct, said?.get("code"))
        // Every one has to answer there first, with its key.
        if (moved.isEmpty() || moved.any { c -> runCatching { ArrHttp.get(c, "system/status") }.isFailure }) return true
        moved.forEach { AppGraph.credentialStore.save(it) }
        if (jellyfin != null) moveJellyfin(jellyfin, to)
        return true
    }

    /**
     * A key of this device's own for the servers it is linked straight to. It shows their keys, over https only, and the code
     * it was just given at home, as it may come in through the internet.
     */
    private suspend fun own(to: HttpUrl, direct: List<ServerConfig>, code: JsonElement?): List<ServerConfig> {
        val body = JsonObject(listOfNotNull(
            "name" to JsonPrimitive(Build.MODEL.orEmpty().take(60)),
            "keys" to JsonObject(direct.associate { it.service.name.lowercase() to JsonPrimitive(it.apiKey) }),
            code?.let { "code" to it },
        ).toMap())
        val got = runCatching { ArrHttp.postUrl(direct.first(), to.newBuilder().encodedPath("/plundarr/v1/adopt").build(), body) }.getOrNull() as? JsonObject
        val servers = (got?.get("file") as? JsonObject)?.get("servers") as? JsonArray ?: return emptyList()
        return servers.filterIsInstance<JsonObject>().mapNotNull { s ->
            fun text(k: String) = (s[k] as? JsonPrimitive)?.contentOrNull
            val old = direct.firstOrNull { it.service.name == text("service") } ?: return@mapNotNull null
            old.copy(host = text("host") ?: return@mapNotNull null, port = (s["port"] as? JsonPrimitive)?.intOrNull ?: 443, useHttps = true,
                urlBase = text("urlBase").orEmpty(), apiKey = text("apiKey") ?: return@mapNotNull null)
        }
    }

    /** Only when it is the same Jellyfin, so the sign-in stays good. */
    private suspend fun moveJellyfin(j: JellyfinConfig, to: HttpUrl) {
        val next = j.copy(host = to.host, port = to.port, useHttps = true, urlBase = "/jellyfin")
        if (next == j) return
        val here = idOf(j.baseUrl) ?: return
        if (idOf(next.baseUrl) == here) AppGraph.jellyfinStore.save(next)
    }

    private suspend fun idOf(base: String): String? = withContext(Dispatchers.IO) {
        runCatching {
            ArrHttp.client.newCall(Request.Builder().url("$base/System/Info/Public").build()).execute().use {
                ((ArrJson.parseToJsonElement(it.body?.string().orEmpty()) as JsonObject)["Id"] as JsonPrimitive).contentOrNull
            }
        }.getOrNull()
    }

    private suspend fun answers(to: HttpUrl): Boolean = withContext(Dispatchers.IO) {
        runCatching { ArrHttp.client.newCall(Request.Builder().url(to.newBuilder().encodedPath("/healthz").build()).build()).execute().use { it.isSuccessful } }.getOrDefault(false)
    }

    private fun ServerConfig.throughPlundarr(root: String) = baseUrl == "$root/${service.name.lowercase()}"

    private fun ServerConfig.at(to: HttpUrl) = copy(host = to.host, port = to.port, useHttps = true)
}
