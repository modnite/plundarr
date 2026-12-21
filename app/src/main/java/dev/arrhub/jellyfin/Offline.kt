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
    fun supported(context: Context): Boolean = !context.packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK)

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

    /** Remembers where watching got to; [synced] = Jellyfin already has it. */
    suspend fun savePosition(itemId: String, ticks: Long, synced: Boolean) = withContext(Dispatchers.IO) {
        val info = readInfo(itemId) ?: return@withContext
        val run = info.runTimeTicks ?: 0L
        // Like Jellyfin: past 90% counts as watched and starts from the beginning next time.
        val done = run > 0 && ticks >= run * 9 / 10
        val next = info.copy(positionTicks = if (done) 0L else ticks, played = done || info.played, unsynced = !synced)
        writeInfo(next)
        withContext(Dispatchers.Main) { _entries.value[itemId]?.let { _entries.value = _entries.value + (itemId to it.copy(info = next)) } }
    }

    /** Sends resume points saved while offline to Jellyfin. Quietly waits for the next try if it can't reach it. */
    suspend fun syncPending(client: JellyfinClient) {
        val uid = client.config.userId ?: return
        val pending = _entries.value.values.map { it.info }.filter { it.unsynced && it.userId == uid }
        for (info in pending) {
            val p = JfPlayback(info.itemId, info.mediaSourceId, null, "", false, "DirectPlay", emptyList(), emptyList(), null, null)
            val ok = runCatching {
                // Started and stopped at the saved spot: Jellyfin stores it (and marks it watched past 90%).
                client.reportStart(p, info.positionTicks)
                client.reportStopped(p, if (info.played && info.positionTicks == 0L) (info.runTimeTicks ?: 0L) else info.positionTicks)
            }.isSuccess
            if (!ok) return
            savePosition(info.itemId, if (info.played && info.positionTicks == 0L) (info.runTimeTicks ?: 0L) else info.positionTicks, synced = true)
            Log.i(TAG, "synced the offline resume point of ${info.itemId}")
        }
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
            throw JellyfinException("Not enough space: needs ${sizeText(choice.sizeBytes ?: 0)}, ${sizeText(freeBytes())} free.")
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
        // Text subtitles in every language the file has (they are tiny); picture ones can't be shown offline.
        val subs = withContext(Dispatchers.IO) {
            p.subtitleStreams.filter { it.isText }.mapNotNull { s ->
                val f = File(d, "sub-${s.index}.vtt")
                runCatching { fetch(client.subtitleUrl(p, s.index), client.authorization, f) }
                    .onFailure { Log.w(TAG, "subtitle ${s.index} not saved: ${it.message}") }
                    .getOrNull()?.let { OfflineStream.of(s, f.path) }
            }
        }
        withContext(Dispatchers.IO) {
            runCatching { fetch(client.imageUrl(item.id, 480), null, posterFile(item.id)) }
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
        scope.launch(Dispatchers.IO) { itemDir(itemId).deleteRecursively() }
    }

    /** Deletes every download, e.g. when Jellyfin is removed or the app is logged out. */
    fun removeAll(context: Context) {
        if (!supported(context)) return
        init(context)
        manager(context)
        runCatching { DownloadService.sendRemoveAllDownloads(context, OfflineService::class.java, false) }
        _entries.value = emptyMap()
        scope.launch(Dispatchers.IO) { File(dir, "items").deleteRecursively() }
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

/** "1.4 GB", "820 MB". */
fun sizeText(bytes: Long): String {
    val gb = bytes / 1_073_741_824.0
    return if (gb >= 1) "%.1f GB".format(gb) else "${(bytes / 1_048_576).coerceAtLeast(1)} MB"
}
