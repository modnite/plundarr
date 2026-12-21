package dev.arrhub.notify

import android.content.Context
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.time.Instant

/** Every kind of alert Plundarr can send. Each is its own Android notification channel and its own switch in Settings. */
enum class NotifyKind(val channelId: String, val title: String, val description: String, val defaultOn: Boolean, val important: Boolean = false) {
    GRABBED("grabbed", "Release grabbed", "A release was sent to your download client", false),
    IMPORTED("imported", "Download finished", "A movie or episode finished downloading and was imported", true),
    READY_JELLYFIN("jellyfin_ready", "Ready to watch on Jellyfin", "A finished download shows up in your Jellyfin library", true),
    DOWNLOAD_FAILED("download_failed", "Download failed", "The download client reported a failed download", true, important = true),
    NEEDS_ATTENTION("needs_attention", "Needs attention", "Import blocked, waiting on you, or a queue warning", true, important = true),
    UPCOMING("upcoming", "Releasing today", "Once a day: what's airing or releasing today", false),
    APP_UPDATE("app_update", "Plundarr updates", "Once a day: a new version of Plundarr is out", true),

    // Server health: shown under their own heading in Settings, starting at UNREACHABLE.
    UNREACHABLE("unreachable", "Server unreachable", "Radarr or Sonarr couldn't be reached for a while, and when it's back", true, important = true),
    HEALTH_INDEXERS("health_indexers", "Indexer problems", "An indexer is failing or unavailable in Radarr, Sonarr or Prowlarr", true, important = true),
    HEALTH_DOWNLOAD_CLIENT("health_download_client", "Download client problems", "Radarr or Sonarr can't reach or use the download client", true, important = true),
    HEALTH_DISK("health_disk", "Disk space and folders", "A media folder is missing or nearly full", true, important = true),
    HEALTH_UPDATE("health_update", "Server updates", "A new version of Radarr, Sonarr or Prowlarr is available", false),
    HEALTH_OTHER("health_other", "Other server warnings", "Anything else on the server's System > Status page", false),
}

/** Something that finished downloading and should show up in Jellyfin soon. */
@Serializable
data class PendingWatch(
    val key: String,            // e.g. "movie:603" or "ep:81189:1:2"
    val kind: String,           // "movie" | "episode"
    val title: String,          // movie title, or series title
    val year: Int? = null,
    val tmdbId: Int? = null,
    val tvdbId: Int? = null,
    val season: Int? = null,
    val episode: Int? = null,
    val episodeTitle: String? = null,
    val since: Long,            // when it was imported (epoch ms)
    val poster: List<String> = emptyList(),    // artwork for the "ready to watch" notification (see NotifyArt)
    val backdrop: List<String> = emptyList(),
)

/** Notification settings and bookkeeping, in plain SharedPreferences (no secrets here). */
class NotifyPrefs(context: Context) {
    private val p = context.applicationContext.getSharedPreferences("notifications", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true }

    var masterEnabled: Boolean
        get() = p.getBoolean("master", true)
        set(v) { p.edit().putBoolean("master", v).apply() }

    fun isOn(kind: NotifyKind): Boolean = masterEnabled && p.getBoolean("on_${kind.channelId}", kind.defaultOn)
    fun rawOn(kind: NotifyKind): Boolean = p.getBoolean("on_${kind.channelId}", kind.defaultOn)
    fun set(kind: NotifyKind, on: Boolean) { p.edit().putBoolean("on_${kind.channelId}", on).apply() }

    var askedPermission: Boolean
        get() = p.getBoolean("asked_permission", false)
        set(v) { p.edit().putBoolean("asked_permission", v).apply() }

    /** Newest history record already handled, per server. Null = never checked (start from now, no backlog). */
    fun lastSeen(service: String): Instant? = p.getString("last_$service", null)?.let { runCatching { Instant.parse(it) }.getOrNull() }
    fun setLastSeen(service: String, at: Instant) { p.edit().putString("last_$service", at.toString()).apply() }

    fun stringSet(name: String): Set<String> = p.getStringSet(name, emptySet()).orEmpty()
    fun setStringSet(name: String, v: Set<String>) { p.edit().putStringSet(name, v.toSet()).apply() }

    fun int(name: String): Int = p.getInt(name, 0)
    fun setInt(name: String, v: Int) { p.edit().putInt(name, v).apply() }

    fun string(name: String): String? = p.getString(name, null)
    fun setString(name: String, v: String) { p.edit().putString(name, v).apply() }

    var pending: List<PendingWatch>
        get() = p.getString("pending", null)?.let { runCatching { json.decodeFromString(ListSerializer(PendingWatch.serializer()), it) }.getOrNull() }.orEmpty()
        set(v) { p.edit().putString("pending", json.encodeToString(ListSerializer(PendingWatch.serializer()), v.takeLast(300))).apply() }
}
