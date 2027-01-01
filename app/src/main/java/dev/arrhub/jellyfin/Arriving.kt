package dev.arrhub.jellyfin

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import dev.arrhub.api.ArrApiException
import dev.arrhub.api.ArrClient
import dev.arrhub.api.ArrHttp
import dev.arrhub.api.ArrJson
import dev.arrhub.auth.ArrService
import dev.arrhub.auth.ServerConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.ceil
import kotlin.math.roundToInt

/** A download that can be watched before it is complete. Plundarr Server does the work. */
@Serializable
data class Arriving(
    val hash: String, val file: Int, val engine: String = "", val mediaId: Int = 0, val episode: ArrivingEpisode? = null,
    val progress: Float = 0f, val state: String = "", val left: Long = 0, val size: Long = 0, val step: String = "",
) {
    val ready get() = state == "ready"
    /** " S02E04" for an episode, nothing for a movie. */
    val code get() = episode?.let { " S%02dE%02d".format(it.season, it.episode) }.orEmpty()
    /** Why it can't be watched yet. */
    val whyNot get() = when (state) { "slow" -> "Too slow to watch yet"; "waiting" -> "Waiting for the download"; else -> "Ready in a few seconds" }
    /** "Downloading 14% · 6 min left" */
    val words: String get() {
        dev.arrhub.api.stepWords(step)?.let { return it }
        val min = ceil(left / 60.0).toInt()
        return "Downloading ${(progress * 100).roundToInt()}%" + if (min == 0) "" else " · " + (if (min < 60) "$min min" else "${(min / 60.0).roundToInt()} h") + " left"
    }
}

@Serializable
data class ArrivingEpisode(val id: Int, val season: Int, val episode: Int)

@Serializable
private data class ArrivingList(val items: List<Arriving> = emptyList())

/** Finds Plundarr Server from a Radarr or Sonarr link. */
internal object PlundarrServer {
    private val known = ConcurrentHashMap<String, Pair<Long, String?>>()

    /** Its address: where the server is linked through it, else port 7575 on the same machine, or plundarr.wg beside radarr.wg. [again] asks once more after a "no". */
    suspend fun root(c: ServerConfig, again: Boolean = false): String? {
        val base = c.baseUrl
        for (end in listOf("/radarr", "/sonarr")) if (base.endsWith(end)) return base.removeSuffix(end)
        known[base]?.let { (at, root) -> if (root != null || (!again && System.currentTimeMillis() - at < 300_000)) return root }
        val beside = c.host.substringAfter('.', "").takeIf { it.isNotEmpty() && ':' !in c.host && c.host.any(Char::isLetter) }?.let { c.copy(host = "plundarr.$it", urlBase = "").baseUrl }
        val root = listOfNotNull(c.copy(port = 7575, urlBase = "").baseUrl.takeIf { !c.useHttps }, beside).firstOrNull { isPlundarr(it) }
        known[base] = System.currentTimeMillis() to root
        return root
    }

    /** Asked without the key, so that only goes to something that is Plundarr. */
    private suspend fun isPlundarr(root: String): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            ArrHttp.client.newCall(Request.Builder().url("$root/plundarr/v1/state").build()).execute().use {
                val s = ArrJson.parseToJsonElement(it.body?.string().orEmpty()) as JsonObject
                "version" in s && "needsSetup" in s
            }
        }.getOrDefault(false)
    }

    /** What Plundarr downloaded itself. A link that goes through it already has this in the server's own history. */
    suspend fun history(c: ServerConfig, since: Instant): List<JsonElement> {
        if (c.baseUrl.endsWith("/radarr") || c.baseUrl.endsWith("/sonarr")) return emptyList()
        val root = root(c) ?: return emptyList()
        val engine = if (c.service == ArrService.RADARR) "radarr" else "sonarr"
        return try { (ArrHttp.getUrl(c, "$root/plundarr/v1/history?engine=$engine&date=$since".toHttpUrl()) as? JsonArray).orEmpty() } catch (e: ArrApiException) { emptyList() }
    }

    suspend fun list(c: ServerConfig, id: Int): List<Arriving> {
        val root = root(c) ?: return emptyList()
        val engine = if (c.service == ArrService.RADARR) "radarr" else "sonarr"
        val got = ArrHttp.getUrl(c, "$root/plundarr/v1/arriving?engine=$engine&id=$id".toHttpUrl())
        return ArrJson.decodeFromJsonElement(ArrivingList.serializer(), got).items.filter { it.engine == engine && it.mediaId == id }
    }

    /** Starts it and answers with Jellyfin's id for it. */
    suspend fun play(c: ServerConfig, a: Arriving): String {
        val root = root(c) ?: throw JellyfinException("Can't reach Plundarr Server.")
        val body = JsonObject(mapOf("hash" to JsonPrimitive(a.hash), "file" to JsonPrimitive(a.file)))
        val got = try { ArrHttp.postUrl(c, "$root/plundarr/v1/arriving/play".toHttpUrl(), body) } catch (e: ArrApiException) {
            val own = runCatching { ((ArrJson.parseToJsonElement(e.body) as JsonObject)["error"] as JsonPrimitive).contentOrNull }.getOrNull()
            throw JellyfinException(own ?: e.message ?: "That didn't work.")
        }
        return ((got as? JsonObject)?.get("item") as? JsonPrimitive)?.contentOrNull ?: throw JellyfinException("Plundarr Server gave no answer.")
    }
}

/** What is on its way for one title, kept up to date while its page is open. */
class ArrivingTitle(val all: List<Arriving>, val starting: Boolean, val play: (Arriving) -> Unit) {
    /** The movie, or of a show the first episode on its way. */
    val first get() = all.minByOrNull { a -> a.episode?.let { it.season * 10_000 + it.episode } ?: 0 }
    fun episode(id: Int?) = if (id == null) null else all.firstOrNull { it.episode?.id == id }
}

@Composable
fun rememberArriving(client: ArrClient, id: Int?, wanted: Boolean, tell: (String) -> Unit): ArrivingTitle {
    val ctx = LocalContext.current
    var all by remember(client, id) { mutableStateOf(emptyList<Arriving>()) }
    var starting by remember(client, id) { mutableStateOf(false) }
    val owner = LocalLifecycleOwner.current
    LaunchedEffect(client, id, wanted) {
        if (id == null || !wanted) { all = emptyList(); return@LaunchedEffect }
        owner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                try { all = PlundarrServer.list(client.config, id) } catch (e: CancellationException) { throw e } catch (_: Exception) {}
                delay(2_500)
            }
        }
    }
    return ArrivingTitle(all, starting) { a ->
        if (!starting) {
            starting = true
            AppScope.launch {
                try { JellyfinPlayerActivity.start(ctx, PlundarrServer.play(client.config, a), null) } catch (e: Exception) { tell(e.message ?: "That didn't work.") }
                starting = false
            }
        }
    }
}
