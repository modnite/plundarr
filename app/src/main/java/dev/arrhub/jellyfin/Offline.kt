package dev.arrhub.jellyfin

import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.StatFs
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.offline.DefaultDownloadIndex
import androidx.media3.exoplayer.offline.DefaultDownloaderFactory
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadManager
import androidx.media3.exoplayer.offline.DownloadRequest
import androidx.media3.exoplayer.offline.DownloadService
import androidx.media3.exoplayer.scheduler.Requirements
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import dev.arrhub.tv.isTv
import dev.arrhub.AppGraph
import dev.arrhub.api.ArrHttp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.Request
import java.io.File
import java.util.concurrent.TimeUnit

/** One audio or subtitle track of a downloaded video, as Jellyfin numbered it. Subtitles carry their saved file. */
@Serializable
data class OfflineStream(
    val index: Int,
    val title: String,
    val language: String? = null,
    val codec: String? = null,
    val isDefault: Boolean = false,
    val isForced: Boolean = false,
    val isHearingImpaired: Boolean = false,
    val name: String? = null,
    /** Subtitles only: the WebVTT file saved next to the download. */
    val file: String? = null,
) {
    fun toStream(isText: Boolean) = JfMediaStream(
        index = index, title = title, language = language, codec = codec, isText = isText,
        // Never "external" here: the player only offers to delete external files from the server.
        isExternal = false, isDefault = isDefault, isForced = isForced, isHearingImpaired = isHearingImpaired, name = name,
        path = file,
    )

    companion object {
        fun of(s: JfMediaStream, file: String? = null) = OfflineStream(
            s.index, s.title, s.language, s.codec, s.isDefault, s.isForced, s.isHearingImpaired, s.name, file,
        )
    }
}

/** What Plundarr keeps about a download, beside the video itself (which lives in the download cache). */
@Serializable
data class OfflineInfo(
    val itemId: String,
    /** The Jellyfin user who downloaded it: other users never see it. */
    val userId: String,
    val name: String,
    val type: String,
    val seriesId: String? = null,
    val seriesName: String? = null,
    val seasonId: String? = null,
    val season: Int? = null,
    val episode: Int? = null,
    val year: Int? = null,
    val overview: String? = null,
    val runTimeTicks: Long? = null,
    val mediaSourceId: String,
    /** True for the smaller copy Jellyfin converted (HLS), false for the original file. */
    val converted: Boolean,
    /** Expected size in bytes (the file's size, or an estimate for a converted copy). */
    val sizeBytes: Long? = null,
    val audio: List<OfflineStream> = emptyList(),
    val audioIndex: Int? = null,
    val subtitles: List<OfflineStream> = emptyList(),
    /** Where watching got to on this phone, and whether Jellyfin has heard about it yet. */
    val positionTicks: Long = 0L,
    val played: Boolean = false,
    val unsynced: Boolean = false,
    val addedAt: Long = System.currentTimeMillis(),
) {
    val isEpisode get() = type == "Episode"
    val episodeLabel: String? get() = if (season != null && episode != null) "S%02dE%02d".format(season, episode) else null

    fun toItem() = JfItem(
        id = itemId, name = name, type = type, seriesId = seriesId, seriesName = seriesName, seasonId = seasonId,
        season = season, episode = episode, year = year, overview = overview, runTimeTicks = runTimeTicks,
        positionTicks = positionTicks, played = played, unplayed = null, rating = null, officialRating = null, hasPrimary = true,
    )
}

/** Progress from watching a download that Jellyfin still has to hear about. */
@Serializable
data class WatchedOffline(
    val itemId: String,
    val userId: String,
    val mediaSourceId: String,
    val positionTicks: Long,
    val runTimeTicks: Long? = null,
    /** Watched to the end. */
    val done: Boolean = false,
    /** When, in epoch milliseconds: what was watched last wins, here or on another device. */
    val watchedAt: Long,
)

/** A download as the screens show it. */
data class OfflineEntry(
    val info: OfflineInfo,
    val state: Int,
    /** 0..100, or null while unknown. */
    val percent: Float?,
    val bytes: Long,
    val waitingFor: Int = 0,
) {
    val done get() = state == Download.STATE_COMPLETED
    val failed get() = state == Download.STATE_FAILED
    val active get() = state == Download.STATE_QUEUED || state == Download.STATE_DOWNLOADING || state == Download.STATE_RESTARTING
}

/** The two ways to download a title. */
data class DownloadChoice(
    val converted: Boolean,
    val sizeBytes: Long?,
    /** The original can't play on this phone (codec, size): only the converted copy will. */
    val playable: Boolean = true,
)

/**
 * Offline downloads of Jellyfin movies and episodes, phone only and only for a Jellyfin user sign-in.
 * Videos are saved with media3's downloader (a foreground service with a progress notification, resumed when
 * the network comes back) into Plundarr's private storage; subtitles, picture and resume point sit beside them.
 */
@OptIn(UnstableApi::class)
object Offline {
    private const val TAG = "PlundarrOffline"
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    /** Bitrate of the smaller copy: about 1 GB an hour, fine on a phone screen. */
    const val SMALL_BITRATE = 2_000_000

    private lateinit var app: Context
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _entries = MutableStateFlow<Map<String, OfflineEntry>>(emptyMap())
    /** Every download on this phone (all users), by Jellyfin item id. */
    val entries: StateFlow<Map<String, OfflineEntry>> = _entries

    /** Phones and tablets only: TVs stream. */
    fun supported(context: Context): Boolean = !context.isTv()

    /** Downloads need a Jellyfin user (not an API key), so resume points and watched state belong to someone. */
    fun allowed(config: JellyfinConfig?): Boolean =
        config != null && config.isReady && config.auth == JellyfinAuth.USER && config.userId != null && config.playbackEnabled

    fun init(context: Context) {
        if (::app.isInitialized) return
        app = context.applicationContext
        scope.launch { reload() }
    }

    private val dir by lazy { File(app.filesDir, "offline").apply { mkdirs() } }
    private val database by lazy { StandaloneDatabaseProvider(app) }
    private val cache by lazy { SimpleCache(File(dir, "media"), NoOpCacheEvictor(), database) }
    private val index by lazy { DefaultDownloadIndex(database) }

    private val http by lazy {
        // Jellyfin holds a segment request open until it has converted that part, so allow a long wait.
        ArrHttp.client.newBuilder().readTimeout(180, TimeUnit.SECONDS).build()
    }

    @Volatile private var auth: Pair<String, Long>? = null

    /** The sign-in header, read fresh from the saved config (the service can run with no screen open). */
    private fun authorization(): String {
        auth?.takeIf { System.currentTimeMillis() - it.second < 60_000 }?.let { return it.first }
        val config = runBlocking { AppGraph.jellyfinStore.current() }
        val header = config?.let { JellyfinClient(it).authorization }.orEmpty()
        auth = header to System.currentTimeMillis()
        return header
    }

    private val upstream = DataSource.Factory {
        OkHttpDataSource.Factory(http).setDefaultRequestProperties(mapOf("Authorization" to authorization())).createDataSource()
    }

    /** Lets the player read downloads (and nothing else is written to the download store). */
    fun playbackFactory(network: DataSource.Factory): DataSource.Factory =
        CacheDataSource.Factory().setCache(cache).setUpstreamDataSourceFactory(network).setCacheWriteDataSinkFactory(null)

    private var manager: DownloadManager? = null

    /** media3's download manager; made on the main thread (it runs its callbacks there). */
    fun manager(context: Context): DownloadManager {
        init(context)
        manager?.let { return it }
        val writing = CacheDataSource.Factory().setCache(cache).setUpstreamDataSourceFactory(upstream)
        // One title at a time, its parts in order: Jellyfin converts a smaller copy as it is fetched.
        return DownloadManager(app, index, DefaultDownloaderFactory(writing, Runnable::run)).apply {
            maxParallelDownloads = 1
            addListener(object : DownloadManager.Listener {
                override fun onDownloadChanged(m: DownloadManager, download: Download, finalException: Exception?) {
                    if (finalException != null) Log.w(TAG, "download ${download.request.id} stopped: ${finalException.message}")
                    update(download)
                    if (download.state == Download.STATE_COMPLETED) finished(download.request.id)
                    watchProgress()
                }
                override fun onDownloadRemoved(m: DownloadManager, download: Download) {
                    _entries.value = _entries.value - download.request.id
                }
                override fun onWaitingForRequirementsChanged(m: DownloadManager, waiting: Boolean) {
                    scope.launch { reload() }
                }
            })
            manager = this
            scope.launch { reload() }
        }
    }

    private fun update(d: Download) {
        val id = d.request.id
        val info = _entries.value[id]?.info ?: readInfo(id) ?: return
        _entries.value = _entries.value + (id to entryOf(info, d))
    }

    private fun entryOf(info: OfflineInfo, d: Download): OfflineEntry = OfflineEntry(
        info, d.state, d.percentDownloaded.takeIf { it >= 0f }, d.bytesDownloaded,
        waitingFor = manager?.notMetRequirements ?: 0,
    )

    /** Reads every download and its saved details again. */
    suspend fun reload() {
        val list = withContext(Dispatchers.IO) {
            buildList {
                runCatching {
                    index.getDownloads().use { c -> while (c.moveToNext()) add(c.download) }
                }.onFailure { Log.w(TAG, "reading downloads failed: ${it.message}") }
            }
        }
        val live = manager?.currentDownloads.orEmpty().associateBy { it.request.id }
        _entries.value = list.mapNotNull { d ->
            val info = readInfo(d.request.id) ?: return@mapNotNull null
            d.request.id to entryOf(info, live[d.request.id] ?: d)
        }.toMap()
        watchProgress()
    }

    private var progressJob: Job? = null

    /** While something downloads, refresh its percentage every second (the manager only reports state changes). */
    private fun watchProgress() {
        val m = manager ?: return
        if (progressJob?.isActive == true) return
        if (m.currentDownloads.none { it.state == Download.STATE_DOWNLOADING }) return
        progressJob = scope.launch {
            while (isActive) {
                val now = m.currentDownloads
                now.forEach(::update)
                if (now.none { it.state == Download.STATE_DOWNLOADING }) break
                delay(1_000)
            }
        }
    }

    private fun finished(id: String) {
        val info = _entries.value[id]?.info ?: return
        DownloadNotices.done(app, info)
    }

    // ---- Saved details ----

    private fun itemDir(id: String) = File(dir, "items/" + id.filter { it.isLetterOrDigit() || it == '-' })
    fun posterFile(id: String) = File(itemDir(id), "poster.jpg")
    private fun wideFile(id: String) = File(itemDir(id), "wide.jpg")
    /** The picture for a row that is wider than it is high. An episode's own picture already is. */
    fun rowPicture(id: String) = wideFile(id).takeIf { it.length() > 0 } ?: posterFile(id)

    fun readInfo(id: String): OfflineInfo? = runCatching {
        json.decodeFromString(OfflineInfo.serializer(), File(itemDir(id), "info.json").readText())
    }.getOrNull()

    private fun writeInfo(info: OfflineInfo) {
        val d = itemDir(info.itemId).apply { mkdirs() }
        val tmp = File(d, "info.json.tmp")
        tmp.writeText(json.encodeToString(OfflineInfo.serializer(), info))
        tmp.renameTo(File(d, "info.json"))
    }

    /** A finished download of [itemId] for [userId], or null. */
    suspend fun completed(itemId: String, userId: String?): OfflineInfo? = withContext(Dispatchers.IO) {
        val d = runCatching { index.getDownload(itemId) }.getOrNull() ?: return@withContext null
        if (d.state != Download.STATE_COMPLETED) return@withContext null
        readInfo(itemId)?.takeIf { it.userId == userId }
    }

    private var segmentCache: SegmentCache? = null
    /** Intro and credits times of downloads, for skipping offline. */
    fun segments(context: Context): SegmentCache = segmentCache ?: SegmentCache(context.applicationContext).also { segmentCache = it }

    /** The next finished download of the same show after [episode], for watching on offline. */
    fun nextDownloaded(episode: JfItem, userId: String): OfflineInfo? {
        val s = episode.season ?: return null
        val e = episode.episode ?: return null
        return _entries.value.values.filter { it.done && it.info.userId == userId && it.info.seriesId == episode.seriesId }
            .map { it.info }
            .filter { (it.season ?: -1) > s || (it.season == s && (it.episode ?: -1) > e) }
            .minWithOrNull(compareBy<OfflineInfo> { it.season ?: 0 }.thenBy { it.episode ?: 0 })
    }

    /** The player's media item for a finished download (same address and cache key it was saved under). */
    suspend fun mediaItem(itemId: String): androidx.media3.common.MediaItem? = withContext(Dispatchers.IO) {
        runCatching { index.getDownload(itemId) }.getOrNull()?.request?.toMediaItem()
    }

    // ---- Watch progress ----

    private val progressLock = Mutex()
    private val syncLock = Mutex()

    /** One file per title whose progress Jellyfin hasn't heard about. Kept apart, so removing a download doesn't lose it. */
    private fun pendingFile(id: String) = File(dir, "pending/" + id.filter { it.isLetterOrDigit() || it == '-' } + ".json")

    private fun readPending(id: String): WatchedOffline? = runCatching {
        json.decodeFromString(WatchedOffline.serializer(), pendingFile(id).readText())
    }.getOrNull()

    /**
     * Remembers where watching got to, before Jellyfin is told, so nothing is lost if it can't be reached or the
     * app is closed meanwhile. Pass the returned stamp to [confirmSynced] once Jellyfin has it.
     */
    suspend fun savePosition(itemId: String, ticks: Long): Long? = withContext(Dispatchers.IO) {
        progressLock.withLock {
            val info = readInfo(itemId) ?: return@withLock null
            // Paused: nothing new to save, and the time it was watched stays as it was.
            if (ticks == info.positionTicks) return@withLock readPending(itemId)?.watchedAt
            val run = info.runTimeTicks ?: 0L
            // Like Jellyfin: past 90% counts as watched and starts from the beginning next time.
            val done = run > 0 && ticks >= run * 9 / 10
            val now = System.currentTimeMillis()
            val w = WatchedOffline(itemId, info.userId, info.mediaSourceId, if (done) 0L else ticks, info.runTimeTicks, done, now)
            val file = pendingFile(itemId).apply { parentFile?.mkdirs() }
            val tmp = File(file.path + ".tmp")
            tmp.writeText(json.encodeToString(WatchedOffline.serializer(), w))
            tmp.renameTo(file)
            publish(info.copy(positionTicks = w.positionTicks, played = done || info.played, unsynced = true))
            now
        }
    }

    /** Jellyfin has the progress saved at [stamp]. Anything watched since then stays waiting. */
    suspend fun confirmSynced(itemId: String, stamp: Long?) = withContext(Dispatchers.IO) {
        progressLock.withLock {
            val waiting = readPending(itemId)
            if (waiting != null && waiting.watchedAt != stamp) return@withLock
            pendingFile(itemId).delete()
            readInfo(itemId)?.takeIf { it.unsynced }?.let { publish(it.copy(unsynced = false)) }
        }
    }

    private suspend fun publish(info: OfflineInfo) {
        writeInfo(info)
        withContext(Dispatchers.Main) { _entries.value[info.itemId]?.let { _entries.value = _entries.value + (info.itemId to it.copy(info = info)) } }
    }

    /**
     * Sends progress from watching downloads to Jellyfin, with the time it was watched. Runs whenever the library
     * asks Jellyfin what is in progress, when something plays, and in the background once there is a network.
     * False when some of it still has to wait for the server.
     */
    suspend fun syncPending(client: JellyfinClient): Boolean = withContext(Dispatchers.IO) {
        if (!::app.isInitialized) return@withContext true
        val uid = client.config.userId ?: return@withContext true
        syncLock.withLock {
            val waiting = File(dir, "pending").listFiles { f -> f.extension == "json" }.orEmpty().mapNotNull { readPending(it.nameWithoutExtension) }
            // Saved by an earlier version, which only marked the download itself.
            val older = File(dir, "items").listFiles().orEmpty().mapNotNull { d ->
                readInfo(d.name)?.takeIf { i -> i.unsynced && waiting.none { it.itemId == i.itemId } }?.let { i ->
                    WatchedOffline(i.itemId, i.userId, i.mediaSourceId, i.positionTicks, i.runTimeTicks,
                        i.played && i.positionTicks == 0L, File(d, "info.json").lastModified())
                }
            }
            for (w in (waiting + older).filter { it.userId == uid }.sortedBy { it.watchedAt }) {
                try {
                    val there = client.item(uid, w.itemId)
                    when {
                        there.lastPlayed > w.watchedAt -> Log.i(TAG, "${w.itemId} was watched elsewhere since; keeping Jellyfin's position")
                        // Jellyfin ignores the first 5% as well.
                        !w.done && w.positionTicks < (w.runTimeTicks ?: 0L) / 20 -> Unit
                        else -> { client.saveWatched(uid, w); Log.i(TAG, "sent the offline progress of ${w.itemId} to Jellyfin") }
                    }
                } catch (e: java.io.IOException) {
                    Log.w(TAG, "sending the offline progress of ${w.itemId} failed: ${e.message}")
                    // 404: Jellyfin no longer has this title. Anything else: try again later.
                    if ((e as? JellyfinException)?.code != 404) return@withLock false
                }
                confirmSynced(w.itemId, w.watchedAt)
            }
            true
        }
    }

    /** Sends the waiting progress in the background as soon as there is a network, also with the app closed. */
    fun syncLater() {
        if (!::app.isInitialized) return
        runCatching {
            WorkManager.getInstance(app).enqueueUniqueWork(
                "offline_progress", ExistingWorkPolicy.REPLACE,
                OneTimeWorkRequestBuilder<OfflineSyncWorker>()
                    .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                    .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 1, TimeUnit.MINUTES)
                    .build(),
            )
        }.onFailure { Log.w(TAG, "scheduling the progress sync failed: ${it.message}") }
    }

    // ---- Starting and removing ----

    /**
     * The choices for [item]: the original file (when this phone plays it) and a smaller converted copy.
     * Asks Jellyfin, so it needs the server.
     */
    suspend fun choices(client: JellyfinClient, userId: String, item: JfItem): List<DownloadChoice> {
        val p = client.playbackInfo(userId, item.id, withContext(Dispatchers.Default) { DeviceProfile.build(null) }, subtitleIndex = -1)
        val original = DownloadChoice(converted = false, sizeBytes = p.sizeBytes, playable = p.playMethod == "DirectPlay")
        val small = DownloadChoice(converted = true, sizeBytes = estimate(item.runTimeTicks))
        // Only offered when it saves a good part of the space: converting an already small file gains little.
        val worthConverting = original.sizeBytes == null || small.sizeBytes == null || original.sizeBytes > small.sizeBytes * 3 / 2
        return listOfNotNull(original, small.takeIf { worthConverting || !original.playable })
    }

    private fun estimate(runTicks: Long?): Long? =
        runTicks?.takeIf { it > 0 }?.let { (SMALL_BITRATE + 192_000L) / 8 * (it / TICKS_PER_MS / 1000) }

    fun freeBytes(): Long = runCatching { StatFs(dir.path).availableBytes }.getOrDefault(0L)

    fun usedBytes(): Long = _entries.value.values.sumOf { it.bytes }

    /** Starts downloading [item]. Throws [JellyfinException] with a message for the user when it can't. */
    suspend fun start(context: Context, client: JellyfinClient, item: JfItem, choice: DownloadChoice) {
        init(context)
        val uid = client.config.userId ?: throw JellyfinException("Sign in to Jellyfin with a username to download.")
        val need = (choice.sizeBytes ?: 0L) + 500L * 1024 * 1024
        if (freeBytes() < need) {
            throw JellyfinException("Not enough space. This needs ${sizeText(need)} free, with 500 MB left over for the phone. It has ${sizeText(freeBytes())}.")
        }
        val profile = withContext(Dispatchers.Default) {
            DeviceProfile.build(if (choice.converted) SMALL_BITRATE else null)
        }
        // Subtitles are saved as separate files, so ask for the video without any burned in.
        val p = client.playbackInfo(
            uid, item.id, profile, forceTranscode = choice.converted, subtitleIndex = -1,
            maxBitrateOverride = if (choice.converted) SMALL_BITRATE else null,
        )
        if (!choice.converted && p.playMethod != "DirectPlay") throw JellyfinException("This phone can't play the original file. Download the smaller copy.")
        val d = itemDir(item.id).apply { mkdirs() }
        runCatching { segments(context).put(item.id, client.segments(item.id)) }
        // Subtitles in every language the file has (text ones are tiny, Blu-ray pictures some MB); DVD ones can't be shown offline.
        val subs = withContext(Dispatchers.IO) {
            p.subtitleStreams.filter { it.drawn }.mapNotNull { s ->
                val f = File(d, "sub-${s.index}.${if (s.isText) "vtt" else "sup"}")
                runCatching { fetch(client.subtitleUrl(p, s.index), client.authorization, f) }
                    .onFailure { Log.w(TAG, "subtitle ${s.index} not saved: ${it.message}") }
                    .getOrNull()?.let {
                        // Signs and moving text only live in the styled file; the plain one stays for a phone that can't draw it.
                        if (s.mayBeStyled) runCatching {
                            val a = File(d, "sub-${s.index}.ass")
                            fetch(client.subtitleUrl(p, s.index, styled = true), client.authorization, a)
                            if (!StyledTrack.isFancy(a.readText())) a.delete()
                        }.onFailure { Log.w(TAG, "styled subtitle ${s.index} not saved: ${it.message}") }
                        OfflineStream.of(s, f.path)
                    }
            }.also { _ ->
                if (d.listFiles()?.any { it.name.endsWith(".ass") } == true) p.fonts.forEachIndexed { i, font ->
                    runCatching { fetch(font.url, client.authorization, File(d, "${StyledTrack.FONT}$i-" + font.name.replace(Regex("[^A-Za-z0-9._-]"), "_"))) }
                        .onFailure { Log.w(TAG, "font ${font.name} not saved: ${it.message}") }
                }
            }
        }
        withContext(Dispatchers.IO) {
            runCatching { fetch(client.imageUrl(item.id, 480), null, posterFile(item.id)) }
            if (!item.isEpisode) runCatching { fetch(client.backdropUrl(item.id, 480), null, wideFile(item.id)) }
        }
        // A converted copy has the one audio track Jellyfin put in it.
        val audio = if (choice.converted) p.audioStreams.filter { it.index == p.audioIndex }.ifEmpty { p.audioStreams.take(1) } else p.audioStreams
        val info = OfflineInfo(
            itemId = item.id, userId = uid, name = item.name, type = item.type, seriesId = item.seriesId,
            seriesName = item.seriesName, seasonId = item.seasonId, season = item.season, episode = item.episode,
            year = item.year, overview = item.overview, runTimeTicks = item.runTimeTicks, mediaSourceId = p.mediaSourceId,
            converted = choice.converted, sizeBytes = choice.sizeBytes ?: p.sizeBytes,
            audio = audio.map { OfflineStream.of(it) }, audioIndex = p.audioIndex,
            subtitles = subs, positionTicks = if (item.canResume) item.positionTicks else 0L, played = item.played,
        )
        withContext(Dispatchers.IO) { writeInfo(info) }
        val request = DownloadRequest.Builder(item.id, Uri.parse(p.url))
            .apply {
                if (p.isHls) setMimeType(MimeTypes.APPLICATION_M3U8)
                // The file's address carries a play session; key it by the item so it is found again offline.
                else setCustomCacheKey("jellyfin-original:" + item.id)
            }
            .build()
        manager(context)
        _entries.value = _entries.value + (item.id to OfflineEntry(info, Download.STATE_QUEUED, 0f, 0L))
        applyRequirements(context, client.config)
        DownloadService.sendAddDownload(context, OfflineService::class.java, request, false)
        Log.i(TAG, "download of ${item.id} queued (${if (choice.converted) "smaller copy" else "original"})")
    }

    /** Wi-Fi only (the default) or any network, from Settings > Jellyfin. */
    fun applyRequirements(context: Context, config: JellyfinConfig?) {
        val wifiOnly = config?.downloadWifiOnly != false
        val r = Requirements(if (wifiOnly) Requirements.NETWORK_UNMETERED else Requirements.NETWORK)
        if (manager?.requirements == r) return
        runCatching { DownloadService.sendSetRequirements(context, OfflineService::class.java, r, false) }
    }

    /** Stops and deletes one download (video, subtitles and picture). */
    fun remove(context: Context, itemId: String) {
        init(context)
        manager(context)
        runCatching { DownloadService.sendRemoveDownload(context, OfflineService::class.java, itemId, false) }
        _entries.value = _entries.value - itemId
        segments(context).remove(itemId)
        scope.launch(Dispatchers.IO) { itemDir(itemId).deleteRecursively() }
    }

    /** Deletes every download, e.g. when Jellyfin is removed or the app is logged out. */
    fun removeAll(context: Context) {
        if (!supported(context)) return
        init(context)
        manager(context)
        runCatching { DownloadService.sendRemoveAllDownloads(context, OfflineService::class.java, false) }
        _entries.value = emptyMap()
        scope.launch(Dispatchers.IO) { File(dir, "items").deleteRecursively(); File(dir, "pending").deleteRecursively() }
    }

    private fun fetch(url: String, authorization: String?, to: File) {
        val req = Request.Builder().url(url).apply { authorization?.let { header("Authorization", it) } }.build()
        http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw JellyfinException("HTTP ${resp.code}", resp.code)
            val tmp = File(to.path + ".tmp")
            resp.body?.byteStream()?.use { input -> tmp.outputStream().use { input.copyTo(it) } } ?: throw JellyfinException("Empty answer")
            tmp.renameTo(to)
        }
    }
}

/** Tells Jellyfin about progress from downloads once there is a network; tries again until it gets through. */
class OfflineSyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        AppGraph.init(applicationContext)
        val config = AppGraph.jellyfinStore.current()?.takeIf { Offline.allowed(it) } ?: return Result.success()
        return if (Offline.syncPending(JellyfinClient(config))) Result.success() else Result.retry()
    }
}

/** "1.4 GB", "820 MB". */
fun sizeText(bytes: Long): String {
    val gb = bytes / 1_073_741_824.0
    return if (gb >= 1) "%.1f GB".format(gb) else "${(bytes / 1_048_576).coerceAtLeast(1)} MB"
}
