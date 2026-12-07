package dev.arrhub.jellyfin

import dev.arrhub.api.ArrHttp
import dev.arrhub.api.bool
import dev.arrhub.api.int
import dev.arrhub.api.long
import dev.arrhub.api.obj
import dev.arrhub.api.objects
import dev.arrhub.api.str
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.time.Instant
import java.util.concurrent.TimeUnit

data class SyncGroup(val id: String, val name: String, val participants: List<String>, val state: String?)

/** What the server tells us to do, at [atLocalMs] on this phone's clock. */
sealed interface SyncCommand {
    val atLocalMs: Long
    val positionTicks: Long?
    data class Unpause(override val atLocalMs: Long, override val positionTicks: Long?) : SyncCommand
    data class Pause(override val atLocalMs: Long, override val positionTicks: Long?) : SyncCommand
    data class Seek(override val atLocalMs: Long, override val positionTicks: Long?) : SyncCommand
    data class Stop(override val atLocalMs: Long, override val positionTicks: Long?) : SyncCommand
}

/** The group's play queue: which item everyone should be on. */
data class SyncQueue(val itemId: String, val playlistItemId: String, val startTicks: Long, val isPlaying: Boolean)

interface SyncPlayListener {
    fun onJoined(group: SyncGroup)
    fun onLeft(reason: String?)
    fun onMessage(text: String)
    fun onQueue(queue: SyncQueue)
    fun onCommand(command: SyncCommand)
}

/**
 * Jellyfin SyncPlay ("watch together"). REST calls for actions, the session WebSocket for the group's
 * updates and commands, and a clock sync with the server so everyone pauses and resumes at the same moment.
 * Needs a username sign-in: API-key sessions have no user, and SyncPlay is per user.
 */
class SyncPlay(private val client: JellyfinClient, private val listener: SyncPlayListener) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private var socket: WebSocket? = null
    private var keepAlive: Job? = null
    private var pinger: Job? = null
    /** server time = local time + offset (ms). */
    private var offsetMs = 0L
    private var rttMs = 0L
    var playlistItemId: String? = null
        private set
    var inGroup = false
        private set

    fun serverNowMs() = System.currentTimeMillis() + offsetMs
    private fun toLocal(serverMs: Long) = serverMs - offsetMs
    private fun iso(ms: Long) = Instant.ofEpochMilli(ms).toString()

    suspend fun groups(): List<SyncGroup> = client.get("SyncPlay/List").objects().mapNotNull(::parseGroup)

    suspend fun create(name: String) { connect(); client.post("SyncPlay/New", buildJsonObject { put("GroupName", name) }) }

    suspend fun join(groupId: String) { connect(); client.post("SyncPlay/Join", buildJsonObject { put("GroupId", groupId) }) }

    suspend fun leave() {
        runCatching { client.post("SyncPlay/Leave", null) }
        inGroup = false
    }

    /** Puts [itemId] in front of the group, starting at [startTicks]. */
    suspend fun setQueue(itemId: String, startTicks: Long) {
        client.post("SyncPlay/SetNewQueue", buildJsonObject {
            put("PlayingQueue", buildJsonArray { add(JsonPrimitive(itemId)) })
            put("PlayingItemPosition", 0)
            put("StartPositionTicks", startTicks)
        })
    }

    // User actions while in a group go to the server, which then tells everyone (us included) what to do.
    suspend fun requestPause() { client.post("SyncPlay/Pause", null) }
    suspend fun requestUnpause() { client.post("SyncPlay/Unpause", null) }
    suspend fun requestSeek(ticks: Long) { client.post("SyncPlay/Seek", buildJsonObject { put("PositionTicks", ticks) }) }

    suspend fun ready(positionTicks: Long, isPlaying: Boolean) = state("SyncPlay/Ready", positionTicks, isPlaying)
    suspend fun buffering(positionTicks: Long, isPlaying: Boolean) = state("SyncPlay/Buffering", positionTicks, isPlaying)

    private suspend fun state(path: String, positionTicks: Long, isPlaying: Boolean) {
        val id = playlistItemId ?: return
        client.post(path, buildJsonObject {
            put("When", iso(serverNowMs()))
            put("PositionTicks", positionTicks)
            put("IsPlaying", isPlaying)
            put("PlaylistItemId", id)
        })
    }

    // ---- Connection ----

    private suspend fun connect() {
        syncClock()
        if (socket != null) return
        val base = client.config.baseUrl.replaceFirst("http", "ws")
        val request = Request.Builder()
            // Header auth plus api_key in the query, which is what Jellyfin's own web client uses for its socket.
            .url("$base/socket?api_key=${client.config.token}&deviceId=${client.config.deviceId}")
            .header("Authorization", client.authorization)
            .build()
        val ws = ArrHttp.client.newBuilder().pingInterval(30, TimeUnit.SECONDS).build()
        socket = ws.newWebSocket(request, object : WebSocketListener() {
            override fun onMessage(webSocket: WebSocket, text: String) {
                scope.launch { handle(text) }
            }
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                scope.launch {
                    socket = null
                    if (inGroup) listener.onMessage("Lost connection to Jellyfin. Watch together paused.")
                }
            }
            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) { scope.launch { socket = null } }
        })
        pinger?.cancel()
        pinger = scope.launch {
            while (isActive) {
                delay(10_000)
                runCatching { client.post("SyncPlay/Ping", buildJsonObject { put("Ping", rttMs) }) }
            }
        }
    }

    /** NTP-style: a few round trips to /GetUtcTime, keep the one with the shortest round trip. */
    private suspend fun syncClock() {
        var best: Pair<Long, Long>? = null // rtt to offset
        repeat(5) {
            runCatching {
                val t0 = System.currentTimeMillis()
                val res = client.get("GetUtcTime") as JsonObject
                val t3 = System.currentTimeMillis()
                val t1 = Instant.parse(res.str("RequestReceptionTime")).toEpochMilli()
                val t2 = Instant.parse(res.str("ResponseTransmissionTime")).toEpochMilli()
                val rtt = (t3 - t0) - (t2 - t1)
                val offset = ((t1 - t0) + (t2 - t3)) / 2
                if (best == null || rtt < best!!.first) best = rtt to offset
            }
        }
        best?.let { (rtt, offset) -> rttMs = rtt; offsetMs = offset }
    }

    private fun handle(text: String) {
        val msg = runCatching { json.parseToJsonElement(text) as JsonObject }.getOrNull() ?: return
        val data = msg["Data"]
        when (msg.str("MessageType")) {
            "ForceKeepAlive" -> {
                val seconds = ((data as? JsonPrimitive)?.content?.toLongOrNull() ?: 60L).coerceAtLeast(10)
                keepAlive?.cancel()
                keepAlive = scope.launch {
                    while (isActive) {
                        socket?.send("""{"MessageType":"KeepAlive"}""")
                        delay(seconds * 1000 / 2)
                    }
                }
            }
            "SyncPlayGroupUpdate" -> (data as? JsonObject)?.let(::groupUpdate)
            "SyncPlayCommand" -> (data as? JsonObject)?.let(::command)
        }
    }

    private fun groupUpdate(update: JsonObject) {
        val d = update["Data"]
        when (update.str("Type")) {
            "GroupJoined" -> {
                inGroup = true
                (d as? JsonObject)?.let(::parseGroup)?.let(listener::onJoined)
            }
            "GroupLeft" -> { inGroup = false; playlistItemId = null; listener.onLeft(null) }
            "NotInGroup" -> { inGroup = false; listener.onLeft(null) }
            "GroupDoesNotExist" -> { inGroup = false; listener.onLeft("That group no longer exists.") }
            "LibraryAccessDenied" -> listener.onMessage("Someone in the group can't access this item.")
            "UserJoined" -> listener.onMessage("${(d as? JsonPrimitive)?.content ?: "Someone"} joined")
            "UserLeft" -> listener.onMessage("${(d as? JsonPrimitive)?.content ?: "Someone"} left")
            "StateUpdate" -> {
                val state = (d as? JsonObject)?.str("State")
                if (state == "Waiting") listener.onMessage("Waiting for everyone to be ready…")
            }
            "PlayQueue" -> {
                val q = d as? JsonObject ?: return
                val list = (q["Playlist"] as? JsonArray)?.objects().orEmpty()
                val index = q.int("PlayingItemIndex") ?: 0
                val item = list.getOrNull(index) ?: return
                val itemId = item.str("ItemId") ?: return
                val pid = item.str("PlaylistItemId") ?: return
                playlistItemId = pid
                listener.onQueue(SyncQueue(itemId, pid, q.long("StartPositionTicks") ?: 0L, q.bool("IsPlaying") == true))
            }
        }
    }

    private fun command(c: JsonObject) {
        if (c.str("PlaylistItemId")?.let { it != playlistItemId } == true) return
        val whenMs = c.str("When")?.let { runCatching { Instant.parse(it).toEpochMilli() }.getOrNull() } ?: serverNowMs()
        val at = toLocal(whenMs)
        val pos = c.long("PositionTicks")
        listener.onCommand(
            when (c.str("Command")) {
                "Unpause" -> SyncCommand.Unpause(at, pos)
                "Pause" -> SyncCommand.Pause(at, pos)
                "Seek" -> SyncCommand.Seek(at, pos)
                "Stop" -> SyncCommand.Stop(at, pos)
                else -> return
            }
        )
    }

    private fun parseGroup(o: JsonObject): SyncGroup? {
        val id = o.str("GroupId") ?: return null
        val people = (o["Participants"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.content }.orEmpty()
        return SyncGroup(id, o.str("GroupName") ?: "Group", people, o.str("State"))
    }

    /** Leaves the group and closes the connection. */
    fun close() {
        val wasIn = inGroup
        CoroutineScope(Dispatchers.IO).launch { if (wasIn) runCatching { client.post("SyncPlay/Leave", null) } }
        socket?.close(1000, null)
        socket = null
        scope.cancel()
    }
}
