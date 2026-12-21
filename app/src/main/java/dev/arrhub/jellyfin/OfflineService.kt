package dev.arrhub.jellyfin

import android.annotation.SuppressLint
import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.annotation.OptIn
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadManager
import androidx.media3.exoplayer.offline.DownloadNotificationHelper
import androidx.media3.exoplayer.offline.DownloadService
import androidx.media3.exoplayer.scheduler.PlatformScheduler
import androidx.media3.exoplayer.scheduler.Requirements
import androidx.media3.exoplayer.scheduler.Scheduler
import dev.arrhub.AppGraph
import dev.arrhub.MainActivity
import dev.arrhub.R
import dev.arrhub.api.ArrHttp
import dev.arrhub.auth.ArrService
import dev.arrhub.notify.NotifyArt
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import dev.arrhub.notify.NotifyArtLoader
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** Runs offline downloads in the background, with a progress notification (phone only). */
@OptIn(UnstableApi::class)
class OfflineService : DownloadService(
    NOTIFICATION_ID, DEFAULT_FOREGROUND_NOTIFICATION_UPDATE_INTERVAL, DownloadNotices.CHANNEL, R.string.downloads_channel, 0,
) {
    override fun onCreate() {
        AppGraph.init(this)
        super.onCreate()
    }

    override fun getDownloadManager(): DownloadManager = Offline.manager(this)

    // Picks downloads up again after the network comes back or the phone restarts, without opening the app.
    override fun getScheduler(): Scheduler = PlatformScheduler(this, JOB_ID)

    override fun getForegroundNotification(downloads: MutableList<Download>, notMetRequirements: Int): Notification {
        val names = downloads.filter { it.state != Download.STATE_COMPLETED }
            .mapNotNull { Offline.entries.value[it.request.id]?.info?.let(DownloadNotices::title) }
        val message = when {
            notMetRequirements and Requirements.NETWORK_UNMETERED != 0 -> "Waiting for Wi-Fi"
            notMetRequirements != 0 -> "Waiting for a connection"
            names.size == 1 -> names.first()
            names.size > 1 -> "${names.first()} and ${names.size - 1} more"
            else -> null
        }
        return DownloadNotices.helper(this).buildProgressNotification(
            this, android.R.drawable.stat_sys_download, DownloadNotices.openDownloads(this), message, downloads, notMetRequirements,
        )
    }

    private companion object {
        const val NOTIFICATION_ID = 7301
        const val JOB_ID = 7302
    }
}

@OptIn(UnstableApi::class)
internal object DownloadNotices {
    const val CHANNEL = "plundarr_downloads"
    private var helper: DownloadNotificationHelper? = null

    fun helper(context: Context) = helper ?: DownloadNotificationHelper(context.applicationContext, CHANNEL).also { helper = it }

    fun title(info: OfflineInfo): String =
        if (info.isEpisode) listOfNotNull(info.seriesName, info.episodeLabel).joinToString(" ") else info.name

    /** Opens Plundarr on its Downloads page. */
    fun openDownloads(context: Context): PendingIntent = PendingIntent.getActivity(
        context, 7303,
        Intent(context, MainActivity::class.java).setAction(ACTION_OPEN_DOWNLOADS).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    /**
     * Artwork for the notice. Radarr's or Sonarr's pictures come first, like every other movie and show notification:
     * Jellyfin's own can be wrong when a metadata plugin matched the wrong title (Star Wars 1977 got Star Wars: Visions
     * art from an anime plugin). Jellyfin's pictures, and the poster saved with the download, are only the fallback.
     */
    private suspend fun artwork(app: Context, info: OfflineInfo): NotifyArtLoader.Loaded? {
        val servers = runCatching { AppGraph.credentialStore.configs.first() }.getOrNull().orEmpty()
        val jf = AppGraph.jellyfinStore.current()?.takeIf { it.isReady }
        val client = jf?.let { JellyfinClient(it) }
        // The ids Radarr and Sonarr know the title by: the film's own, or the show's for an episode.
        val ids = client?.let { c ->
            runCatching {
                val q = mapOf("Fields" to "ProviderIds")
                val path = if (jf.userId != null) "Users/${jf.userId}/Items/${info.seriesId ?: info.itemId}" else "Items/${info.seriesId ?: info.itemId}"
                ((c.get(path, q) as? JsonObject)?.get("ProviderIds") as? JsonObject)
                    ?.mapValues { (_, v) -> (v as? kotlinx.serialization.json.JsonPrimitive)?.content.orEmpty() }
                    ?.mapKeys { it.key.lowercase() }
            }.getOrNull()
        }.orEmpty()
        val arr: NotifyArt? = runCatching {
            if (info.isEpisode) {
                val cfg = servers[ArrService.SONARR] ?: return@runCatching null
                val tvdb = ids["tvdb"]?.takeIf { it.isNotBlank() } ?: return@runCatching null
                ((ArrHttp.get(cfg, "series", mapOf("tvdbId" to tvdb)) as? JsonArray)?.firstOrNull() as? JsonObject)?.let { NotifyArt.of(it, cfg) }
            } else {
                val cfg = servers[ArrService.RADARR] ?: return@runCatching null
                val tmdb = ids["tmdb"]?.takeIf { it.isNotBlank() } ?: return@runCatching null
                ((ArrHttp.get(cfg, "movie", mapOf("tmdbId" to tmdb)) as? JsonArray)?.firstOrNull() as? JsonObject)?.let { NotifyArt.of(it, cfg) }
            }
        }.getOrNull()
        if (arr != null) NotifyArtLoader.load(app, arr, servers.values)?.let { if (it.poster != null) return it }
        val c = client ?: return NotifyArtLoader.load(app, null, emptyList(), Offline.posterFile(info.itemId))
        val wide = if (info.isEpisode) listOfNotNull(info.seriesId?.let { c.backdropUrl(it, 1024) }, c.imageUrl(info.itemId, 540))
            else listOf(c.backdropUrl(info.itemId, 1024))
        return NotifyArtLoader.load(app, NotifyArt(listOfNotNull(c.imageUrl(info.seriesId ?: info.itemId, 480)), wide), emptyList(), Offline.posterFile(info.itemId))
    }

    const val ACTION_OPEN_DOWNLOADS = "dev.arrhub.OPEN_DOWNLOADS"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /**
     * "Ready to watch offline", with the title's artwork like the other movie and show notifications: the poster
     * saved with the download beside the text, and a wide picture when expanded (the episode's still or the
     * show's backdrop; the film's backdrop). Without artwork if it can't be had, so the notice still goes out.
     */
    @SuppressLint("MissingPermission")
    fun done(context: Context, info: OfflineInfo) {
        val app = context.applicationContext
        scope.launch {
            val art = runCatching { artwork(app, info) }.getOrNull()
            val n = NotificationCompat.Builder(app, CHANNEL)
                .setSmallIcon(R.drawable.ic_notification)
                .apply { art?.poster?.let { setLargeIcon(it) } }
                .setContentTitle(title(info))
                .setContentText("Ready to watch offline")
                .apply {
                    art?.backdrop?.let { wide ->
                        setStyle(NotificationCompat.BigPictureStyle().bigPicture(wide).bigLargeIcon(null as android.graphics.Bitmap?).setSummaryText("Ready to watch offline"))
                    }
                }
                .setContentIntent(openDownloads(app))
                .setAutoCancel(true)
                .build()
            runCatching { NotificationManagerCompat.from(app).notify(info.itemId.hashCode(), n) }
        }
    }
}
