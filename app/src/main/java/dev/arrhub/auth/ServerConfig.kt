package dev.arrhub.auth

import kotlinx.serialization.Serializable

enum class ArrService(val displayName: String, val defaultPort: Int, val apiVersion: String = "v3") {
    RADARR("Radarr", 7878),
    SONARR("Sonarr", 8989),
    /** Optional indexer manager. It has no library, so it never appears in the Radarr/Sonarr switcher. */
    PROWLARR("Prowlarr", 9696, "v1");

    /** Radarr and Sonarr hold a media library; Prowlarr does not. */
    val isLibrary: Boolean get() = this != PROWLARR

    companion object {
        val library: List<ArrService> get() = entries.filter { it.isLibrary }
    }
}

/**
 * Everything needed to reach one Radarr or Sonarr server.
 * [urlBase] is the optional "URL Base" from the server's Settings > General (e.g. "/radarr"
 * behind a reverse proxy). Empty when the app is served at the root.
 */
@Serializable
data class ServerConfig(
    val service: ArrService,
    val host: String,
    val port: Int,
    val useHttps: Boolean,
    val apiKey: String,
    val urlBase: String = "",
) {
    /** e.g. https://media.example.com:7878/radarr (no trailing slash). */
    val baseUrl: String
        get() {
            val scheme = if (useHttps) "https" else "http"
            val h = if (host.contains(':') && !host.startsWith("[")) "[$host]" else host // IPv6
            val base = urlBase.trim().trim('/').let { if (it.isEmpty()) "" else "/$it" }
            return "$scheme://$h:$port$base"
        }

    /** Never print the API key in logs or crash reports. */
    override fun toString(): String =
        "ServerConfig(service=$service, baseUrl=$baseUrl, apiKey=***)"
}
