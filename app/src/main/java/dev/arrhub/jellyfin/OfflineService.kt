package dev.arrhub.jellyfin

import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.annotation.OptIn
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

    const val ACTION_OPEN_DOWNLOADS = "dev.arrhub.OPEN_DOWNLOADS"

    fun done(context: Context, info: OfflineInfo) {
        val n = helper(context).buildDownloadCompletedNotification(
            context, android.R.drawable.stat_sys_download_done, openDownloads(context), "${title(info)} is ready to watch offline",
        )
        runCatching { NotificationManagerCompat.from(context).notify(info.itemId.hashCode(), n) }
    }
}
