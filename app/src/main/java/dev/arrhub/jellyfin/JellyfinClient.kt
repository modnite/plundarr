package dev.arrhub.jellyfin

import android.os.Build
import android.util.Log
import dev.arrhub.api.ArrHttp
import dev.arrhub.api.bool
import dev.arrhub.api.int
import dev.arrhub.api.long
import dev.arrhub.api.obj
import dev.arrhub.api.objects
import dev.arrhub.api.str
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.put
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException

/** A Jellyfin call failed; [message] is meant for the user. */
class JellyfinException(message: String, val code: Int = 0, cause: Throwable? = null) : IOException(message, cause)

data class JfStream(val index: Int, val title: String)

data class JfNowPlaying(
    val id: String,
    val name: String,
    val type: String,
    val seriesName: String?,
    val season: Int?,
    val episode: Int?,
    val year: Int?,
    val artists: String?,
    val runTimeTicks: Long?,
    val audio: List<JfStream>,
    val subtitles: List<JfStream>,
) {
    val title: String get() = seriesName ?: name
    val subtitle: String?
        get() = when {
            seriesName != null -> buildString {
                if (season != null && episode != null) append("S%02dE%02d · ".format(season, episode))
                append(name)
            }
            artists != null -> artists
            year != null -> year.toString()
            else -> null
        }
}

data class JfSession(
    val id: String,
    val deviceId: String?,
    val deviceName: String,
    val client: String,
    val userName: String?,
    val supportsRemoteControl: Boolean,
    val supportsMediaControl: Boolean,
    val supportedCommands: Set<String>,
    val nowPlaying: JfNowPlaying?,
    val positionTicks: Long,
    val isPaused: Boolean,
    val isMuted: Boolean,
    val volume: Int?,
    val canSeek: Boolean,
    val audioIndex: Int?,
    val subtitleIndex: Int?,
    /** Phone clock time when this snapshot was fetched, for smooth progress between polls. */
    val fetchedAtMs: Long,
) {
    val controllable: Boolean get() = supportsRemoteControl || supportsMediaControl
    fun supports(cmd: String) = cmd in supportedCommands

    /** Position now, estimated from the last report (clients only report every few seconds). */
    fun positionAt(nowMs: Long): Long {
        val run = nowPlaying?.runTimeTicks ?: Long.MAX_VALUE
        if (isPaused || nowPlaying == null) return positionTicks
        return (positionTicks + (nowMs - fetchedAtMs) * TICKS_PER_MS).coerceAtMost(run)
    }
}

const val TICKS_PER_MS = 10_000L

/** Logcat tag for Jellyfin problems (never logs tokens or passwords). */
internal const val LOG_TAG = "PlundarrJF"

/** Talks to one Jellyfin server. All calls run on the IO dispatcher. */
class JellyfinClient(val config: JellyfinConfig) {

    suspend fun sessions(): List<JfSession> {
        val query = buildMap {
            // As a user: only what that user may control. With an API key: every recent session.
            if (config.auth == JellyfinAuth.USER && config.userId != null) put("ControllableByUserId", config.userId)
            else put("ActiveWithinSeconds", "960")
        }
        val now = System.currentTimeMillis()
        return get("Sessions", query).objects()
            .filter { it.str("DeviceId") != JellyfinDevice.id } // hide Plundarr itself
            .mapNotNull { parseSession(it, now) }
            .sortedWith(compareByDescending<JfSession> { it.controllable }.thenByDescending { it.nowPlaying != null })
    }

    /** Pause, Unpause, PlayPause, Stop, NextTrack, PreviousTrack, Seek, Rewind, FastForward. */
    suspend fun playstate(sessionId: String, command: String, seekTicks: Long? = null) {
        val q = buildMap {
            if (seekTicks != null) put("seekPositionTicks", seekTicks.coerceAtLeast(0).toString())
            if (config.userId != null) put("controllingUserId", config.userId)
        }
        post("Sessions/$sessionId/Playing/$command", null, q)
    }

    /** General command without arguments: VolumeUp, ToggleMute, MoveUp, Select, Back, GoHome, ... */
    suspend fun command(sessionId: String, name: String) = post("Sessions/$sessionId/Command/$name", null)

    suspend fun setVolume(sessionId: String, volume: Int) =
        fullCommand(sessionId, "SetVolume", "Volume" to volume.coerceIn(0, 100).toString())

    suspend fun setAudio(sessionId: String, index: Int) = fullCommand(sessionId, "SetAudioStreamIndex", "Index" to index.toString())

    /** -1 turns subtitles off. */
    suspend fun setSubtitles(sessionId: String, index: Int) = fullCommand(sessionId, "SetSubtitleStreamIndex", "Index" to index.toString())

    private suspend fun fullCommand(sessionId: String, name: String, vararg args: Pair<String, String>) {
        val body = buildJsonObject {
            put("Name", name)
            if (config.userId != null) put("ControllingUserId", config.userId)
            put("Arguments", buildJsonObject { args.forEach { (k, v) -> put(k, v) } })
        }
        post("Sessions/$sessionId/Command", body)
    }

    /** Poster for the item; Jellyfin serves images without auth. */
    /** The wide picture (the first backdrop), for the remote's now-playing card. */
    fun backdropUrl(itemId: String, maxWidth: Int = 1000): String =
        url("Items/$itemId/Images/Backdrop/0", mapOf("fillWidth" to "$maxWidth", "quality" to "85")).toString()

    fun imageUrl(itemId: String, maxHeight: Int = 600): String =
        url("Items/$itemId/Images/Primary", mapOf("fillHeight" to "$maxHeight", "quality" to "90")).toString()

    /** Ends a username/password sign-in on the server. Best effort; ignored for API keys. */
    suspend fun signOut() {
        if (config.auth != JellyfinAuth.USER) return
        // Capped so an unreachable server can't hold up removing Jellyfin or logging out.
        runCatching { withTimeoutOrNull(3_000) { post("Sessions/Logout", null) } }
    }

    // ---- HTTP ----

    internal fun url(path: String, query: Map<String, String> = emptyMap()): HttpUrl =
        urlFor(config, path, query)

    internal suspend fun get(path: String, query: Map<String, String> = emptyMap()): JsonElement =
        call(Request.Builder().url(url(path, query)).get())

    internal suspend fun post(path: String, body: JsonElement?, query: Map<String, String> = emptyMap()): JsonElement =
        call(Request.Builder().url(url(path, query)).post((body?.toString() ?: "").toRequestBody(JSON_TYPE)))

    internal suspend fun postText(path: String, text: String): JsonElement =
        call(Request.Builder().url(url(path)).post(text.toRequestBody("text/plain; charset=utf-8".toMediaType())))

    internal suspend fun delete(path: String, query: Map<String, String> = emptyMap()): JsonElement = call(Request.Builder().url(url(path, query)).delete())

    /** Marks a movie, an episode or a whole show (all of its episodes) as watched, or not. */
    suspend fun setPlayed(userId: String, itemId: String, played: Boolean) {
        val q = mapOf("userId" to userId)
        if (played) post("UserPlayedItems/$itemId", null, q) else delete("UserPlayedItems/$itemId", q)
    }

    private suspend fun call(builder: Request.Builder): JsonElement =
        execute(builder.header("Authorization", authorization), config.token)

    /** Approves another device's Quick Connect [code] for this signed-in user (Copy from phone). */
    suspend fun authorizeQuickConnect(code: String) {
        val uid = config.userId ?: throw JellyfinException("Sign in with a Jellyfin user first.")
        post("QuickConnect/Authorize", null, mapOf("code" to code, "userId" to uid))
    }

    /** Header value for every authenticated request, also used by the video player. */
    val authorization: String get() = authHeader(config.token)

    companion object {
        private val JSON_TYPE = "application/json; charset=utf-8".toMediaType()
        private val json = Json { ignoreUnknownKeys = true; isLenient = true }
        private val http: OkHttpClient = ArrHttp.client.newBuilder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .build()

        private fun urlFor(config: JellyfinConfig, path: String, query: Map<String, String> = emptyMap()): HttpUrl {
            val builder = try {
                "${config.baseUrl}/${path.trimStart('/')}".toHttpUrl().newBuilder()
            } catch (e: IllegalArgumentException) {
                throw JellyfinException("That address isn't a valid host name or IP.", cause = e)
            }
            query.forEach { (k, v) -> builder.addQueryParameter(k, v) }
            return builder.build()
        }

        /**
         * Jellyfin's standard client header. Token is left out when signing in. The DeviceId is always this
         * install's own ([JellyfinDevice]), never one from a config, backup or another device.
         */
        internal fun authHeader(token: String?): String {
            val deviceId = JellyfinDevice.id
            fun clean(s: String) = s.replace("\"", "").replace(",", " ")
            val device = clean(listOfNotNull(Build.MANUFACTURER, Build.MODEL).joinToString(" ").ifBlank { "Android" })
            return buildString {
                append("MediaBrowser Client=\"Plundarr\", Device=\"$device\", DeviceId=\"${clean(deviceId)}\", Version=\"0.1.0\"")
                if (!token.isNullOrBlank()) append(", Token=\"${clean(token.trim())}\"")
            }
        }

        /** [token]: the saved token this request carries, so a 401 can flag it as needing sign-in (UI only). */
        private suspend fun execute(builder: Request.Builder, token: String? = null): JsonElement = withContext(Dispatchers.IO) {
            val request = builder.header("Accept", "application/json").build()
            try {
                http.newCall(request).execute().use { resp ->
                    val text = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) {
                        Log.w(LOG_TAG, "${request.method} ${request.url.encodedPath} -> HTTP ${resp.code}")
                        if (resp.code == 401 && !token.isNullOrBlank()) JellyfinAuthState.rejected(token)
                        throw JellyfinException(
                            when (resp.code) {
                                401 -> "Jellyfin rejected the sign-in. Check the API key, or sign in again."
                                403 -> text.trim().takeIf { it.length < 200 && " already watching as " in it } ?: "This Jellyfin user isn't allowed to do that."
                                404 -> "Not found (404). Check the address, port and URL base, or the player has gone away."
                                else -> "Jellyfin answered ${resp.code}."
                            },
                            resp.code,
                        )
                    }
                    if (!token.isNullOrBlank()) JellyfinAuthState.accepted(token)
                    if (text.isBlank()) JsonNull
                    else runCatching { json.parseToJsonElement(text) }
                        .getOrElse { throw JellyfinException("Got a page that isn't Jellyfin. A login page or proxy may be in the way.") }
                }
            } catch (e: JellyfinException) {
                throw e
            } catch (e: UnknownHostException) {
                logFail(request, e)
                throw JellyfinException("Can't find that address. Check the host name or IP.", cause = e)
            } catch (e: ConnectException) {
                logFail(request, e)
                throw JellyfinException("Nothing answered on that port. Check the port and that Jellyfin is reachable from this network.", cause = e)
            } catch (e: SocketTimeoutException) {
                logFail(request, e)
                throw JellyfinException("Timed out. The port may be blocked or not forwarded.", cause = e)
            } catch (e: SSLException) {
                logFail(request, e)
                throw JellyfinException("HTTPS failed. Jellyfin may not use HTTPS on this port, or its certificate isn't trusted.", cause = e)
            } catch (e: IOException) {
                logFail(request, e)
                throw JellyfinException("Connection failed: ${e.message ?: e.javaClass.simpleName}", cause = e)
            }
        }

        /** Path only: query strings can carry a token. */
        private fun logFail(request: Request, e: Exception) {
            Log.w(LOG_TAG, "${request.method} ${request.url.encodedPath} failed: ${e.javaClass.simpleName}: ${e.message}")
        }

        /**
         * Checks the server is Jellyfin and the API key works. Returns the config with the server's name filled in.
         */
        suspend fun testApiKey(config: JellyfinConfig): JellyfinConfig {
            val name = publicInfo(config)
            // /Sessions needs a valid token, so it proves the key works.
            execute(Request.Builder().url(urlFor(config, "Sessions", mapOf("ActiveWithinSeconds" to "60"))).get()
                .header("Authorization", authHeader(config.token)), config.token)
            return config.copy(auth = JellyfinAuth.API_KEY, userId = null, userName = null, serverName = name)
        }

        /** Signs in with a username and password and returns a config holding the access token (not the password). */
        suspend fun signIn(config: JellyfinConfig, username: String, password: String): JellyfinConfig {
            val name = publicInfo(config)
            val body = buildJsonObject { put("Username", username); put("Pw", password) }
            val result = try {
                execute(
                    Request.Builder().url(urlFor(config, "Users/AuthenticateByName"))
                        .post(body.toString().toRequestBody(JSON_TYPE))
                        .header("Authorization", authHeader(null))
                )
            } catch (e: JellyfinException) {
                if (e.code == 401) throw JellyfinException("Wrong username or password.", 401, e) else throw e
            }
            val obj = result as? JsonObject ?: throw JellyfinException("Jellyfin sent an unexpected answer when signing in.")
            val token = obj.str("AccessToken") ?: throw JellyfinException("Jellyfin didn't return a sign-in token.")
            val user = obj.obj("User")
            return config.copy(
                auth = JellyfinAuth.USER, token = token,
                userId = user?.str("Id"), userName = user?.str("Name") ?: username, serverName = name,
            )
        }

        /**
         * Quick Connect, step 1 (on the device signing in): asks the server for a 6-digit code. Returns
         * (code, secret). The code is approved from any signed-in Jellyfin app; the secret stays here.
         */
        suspend fun quickConnectStart(config: JellyfinConfig): Pair<String, String> {
            publicInfo(config)
            val o = try {
                execute(Request.Builder().url(urlFor(config, "QuickConnect/Initiate"))
                    .post("".toRequestBody(JSON_TYPE)).header("Authorization", authHeader(null))) as? JsonObject
            } catch (e: JellyfinException) {
                if (e.code == 401 || e.code == 403) throw JellyfinException("Quick Connect is off on this server (Dashboard > General).", e.code, e)
                throw e
            }
            val code = o?.str("Code") ?: throw JellyfinException("Jellyfin didn't return a Quick Connect code.")
            val secret = o.str("Secret") ?: throw JellyfinException("Jellyfin didn't return a Quick Connect code.")
            return code to secret
        }

        /**
         * Quick Connect, step 2: waits (up to [timeoutMs]) for the code to be approved, then signs in.
         * Returns the config holding this device's own token, or null if it wasn't approved in time.
         */
        suspend fun quickConnectFinish(config: JellyfinConfig, secret: String, timeoutMs: Long = 5 * 60_000L): JellyfinConfig? {
            val until = System.currentTimeMillis() + timeoutMs
            while (System.currentTimeMillis() < until) {
                val state = runCatching {
                    execute(Request.Builder().url(urlFor(config, "QuickConnect/Connect", mapOf("secret" to secret))).get()
                        .header("Authorization", authHeader(null))) as? JsonObject
                }.getOrNull()
                if (state?.bool("Authenticated") == true) {
                    val body = buildJsonObject { put("Secret", secret) }
                    val obj = execute(Request.Builder().url(urlFor(config, "Users/AuthenticateWithQuickConnect"))
                        .post(body.toString().toRequestBody(JSON_TYPE))
                        .header("Authorization", authHeader(null))) as? JsonObject
                        ?: throw JellyfinException("Jellyfin sent an unexpected answer when signing in.")
                    val user = obj.obj("User")
                    return config.copy(
                        auth = JellyfinAuth.USER,
                        token = obj.str("AccessToken") ?: throw JellyfinException("Jellyfin didn't return a sign-in token."),
                        userId = user?.str("Id"), userName = user?.str("Name"),
                        serverName = runCatching { publicInfo(config) }.getOrNull() ?: config.serverName,
                    )
                }
                kotlinx.coroutines.delay(2_000)
            }
            return null
        }

        /**
         * Checks that a saved config still works: the server answers and accepts the token.
         * User sign-ins use Users/Me, API keys use Sessions. Returns the config with the server name refreshed.
         */
        suspend fun checkToken(config: JellyfinConfig): JellyfinConfig {
            val name = publicInfo(config)
            val path = if (config.auth == JellyfinAuth.USER) "Users/Me" else "Sessions"
            val query = if (config.auth == JellyfinAuth.USER) emptyMap() else mapOf("ActiveWithinSeconds" to "60")
            execute(Request.Builder().url(urlFor(config, path, query)).get()
                .header("Authorization", authHeader(config.token)), config.token)
            return config.copy(serverName = name ?: config.serverName)
        }

        /** GET /System/Info/Public (no auth) to confirm this is Jellyfin. Returns the server name. */
        private suspend fun publicInfo(config: JellyfinConfig): String? {
            val info = try {
                execute(Request.Builder().url(urlFor(config, "System/Info/Public")).get()) as? JsonObject
            } catch (e: JellyfinException) {
                if (e.code == 404) throw JellyfinException("Reached a server, but not Jellyfin. Check the port and URL base.", 404, e)
                throw e
            } ?: throw JellyfinException("That address isn't a Jellyfin server.")
            val product = info.str("ProductName").orEmpty()
            if (info.str("Id") == null && !product.contains("Jellyfin", ignoreCase = true)) {
                throw JellyfinException("That address isn't a Jellyfin server.")
            }
            return info.str("ServerName")
        }

        private fun parseSession(o: JsonObject, now: Long): JfSession? {
            val id = o.str("Id") ?: return null
            val ps = o.obj("PlayState")
            val np = o.obj("NowPlayingItem")?.let { item ->
                val streams = item["MediaStreams"]?.let { runCatching { it.jsonArray }.getOrNull() }
                    ?.mapNotNull { it as? JsonObject }.orEmpty()
                fun pick(type: String) = streams.filter { it.str("Type") == type }.mapNotNull { s ->
                    val idx = s.int("Index") ?: return@mapNotNull null
                    JfStream(idx, s.str("DisplayTitle") ?: s.str("Language") ?: "Track ${idx}")
                }
                JfNowPlaying(
                    id = item.str("Id") ?: return@let null,
                    name = item.str("Name") ?: "Unknown",
                    type = item.str("Type").orEmpty(),
                    seriesName = item.str("SeriesName"),
                    season = item.int("ParentIndexNumber"),
                    episode = item.int("IndexNumber"),
                    year = item.int("ProductionYear"),
                    artists = item["Artists"]?.let { runCatching { it.jsonArray }.getOrNull() }
                        ?.mapNotNull { (it as? JsonPrimitive)?.content }?.takeIf { it.isNotEmpty() }?.joinToString(", "),
                    runTimeTicks = item.long("RunTimeTicks"),
                    audio = pick("Audio"),
                    subtitles = pick("Subtitle"),
                )
            }
            val commands = o["SupportedCommands"]?.let { runCatching { it.jsonArray }.getOrNull() }
                ?.mapNotNull { (it as? JsonPrimitive)?.content }?.toSet().orEmpty()
            return JfSession(
                id = id,
                deviceId = o.str("DeviceId"),
                deviceName = o.str("DeviceName") ?: "Unknown device",
                client = o.str("Client").orEmpty(),
                userName = o.str("UserName"),
                supportsRemoteControl = o.bool("SupportsRemoteControl") == true,
                supportsMediaControl = o.bool("SupportsMediaControl") == true,
                supportedCommands = commands,
                nowPlaying = np,
                positionTicks = ps?.long("PositionTicks") ?: 0L,
                isPaused = ps?.bool("IsPaused") == true,
                isMuted = ps?.bool("IsMuted") == true,
                volume = ps?.int("VolumeLevel"),
                canSeek = ps?.bool("CanSeek") != false,
                audioIndex = ps?.int("AudioStreamIndex"),
                subtitleIndex = ps?.int("SubtitleStreamIndex"),
                fetchedAtMs = now,
            )
        }
    }
}

/**
 * Which saved token Jellyfin has turned away (401). Kept in memory only: a 401 never clears or changes the
 * saved sign-in. The UI shows "sign in again" while [rejectedToken] equals the saved token.
 */
object JellyfinAuthState {
    private val _rejected = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)
    val rejectedToken: kotlinx.coroutines.flow.StateFlow<String?> = _rejected

    fun rejected(token: String) { _rejected.value = token }
    fun accepted(token: String) { _rejected.compareAndSet(token, null) }
    fun needsSignIn(config: JellyfinConfig?, rejected: String?): Boolean =
        config != null && config.isReady && rejected != null && rejected == config.token
}
