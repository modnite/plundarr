package dev.arrhub.jellyfin

import android.net.Uri
import androidx.annotation.OptIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FastForward
import androidx.compose.material.icons.filled.Forward10
import androidx.compose.material.icons.filled.Forward30
import androidx.compose.material.icons.filled.Forward5
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material.icons.filled.Replay30
import androidx.compose.material.icons.filled.Replay5
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.cast.CastPlayer
import androidx.media3.cast.SessionAvailabilityListener
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import dev.arrhub.tv.isTv
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.text.Cue
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.appcompat.app.AppCompatActivity
import android.util.Log
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import dev.arrhub.AppGraph
import dev.arrhub.api.ArrHttp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val TAG = "PlundarrPlayer"
private const val TICK_MS = 250L

enum class SubStyle(val label: String) { WHITE("White"), YELLOW("Yellow"), BOXED("Boxed") }

data class SyncUi(
    val available: Boolean = true,
    val unavailableReason: String? = null,
    val inGroup: Boolean = false,
    val groupName: String? = null,
    val people: List<String> = emptyList(),
)

/** Where the "find subtitles online" search stands, for the subtitles menu. */
sealed interface OnlineSubs {
    data object Idle : OnlineSubs
    data object Searching : OnlineSubs
    data class Results(val list: List<RemoteSubtitle>) : OnlineSubs
    data class Downloading(val id: String) : OnlineSubs
    data object NoneFound : OnlineSubs
    /** The server has no subtitle downloader plugin, so nothing can ever be found. */
    data object NoProvider : OnlineSubs
    /** The Jellyfin user lacks the "Allow subtitle management" permission. */
    data object NotAllowed : OnlineSubs
    data class Failed(val message: String) : OnlineSubs
}

/** One choice in the audio menu. [jfIndex] for Jellyfin streams, [exoGroup] when switched inside the player. */
data class AudioOption(val label: String, val selected: Boolean, val jfIndex: Int?, val exoGroup: Int?)

/**
 * Everything behind the player screen: Jellyfin playback info, the local ExoPlayer and the Chromecast player,
 * our own subtitle drawing (delay, size, style), audio/subtitle switching, progress reports, next episode,
 * and SyncPlay. UI reads the Compose state below; all calls happen on the main thread.
 */
@OptIn(UnstableApi::class)
class PlayerController(private val activity: AppCompatActivity) : SyncPlayListener {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val reportScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    // ---- State for the UI ----
    var exo by mutableStateOf<ExoPlayer?>(null); private set
    var item by mutableStateOf<JfItem?>(null); private set
    var playback by mutableStateOf<JfPlayback?>(null); private set
    var loading by mutableStateOf(true); private set
    var error by mutableStateOf<String?>(null); private set
    var toast by mutableStateOf<String?>(null)
    var isPlaying by mutableStateOf(false); private set
    var cues by mutableStateOf<List<Cue>>(emptyList()); private set
    /** The Blu-ray picture subtitle on screen now. */
    var picture by mutableStateOf<SubtitlePicture?>(null); private set
    /** What a styled subtitle track shows now. */
    var styled by mutableStateOf<StyledPicture?>(null); private set
    /** How large the video is on screen, for [styled]. */
    var videoOnScreen = 0 to 0
    /** Jellyfin index of the chosen subtitle; -1 = off. */
    var subtitleIndex by mutableIntStateOf(-1); private set
    var subtitleDelayMs by mutableLongStateOf(0L)
    var subtitleScale by mutableFloatStateOf(1f)
    var subtitleStyle by mutableStateOf(SubStyle.WHITE)
    /** Language for automatic and downloaded subtitles (Settings > Jellyfin; follows the last track picked). */
    var subLanguage by mutableStateOf(SubtitleLanguages.all.first()); private set
    var online by mutableStateOf<OnlineSubs>(OnlineSubs.Idle); private set
    var speed by mutableFloatStateOf(1f); private set
    /** Skip amounts from Settings > Jellyfin (5 to 30 s), used by double-tap, skip buttons and the remote. */
    var skipBackMs by mutableLongStateOf(10_000L); private set
    var skipForwardMs by mutableLongStateOf(30_000L); private set
    var audioOptions by mutableStateOf<List<AudioOption>>(emptyList()); private set
    var casting by mutableStateOf(false); private set
    var sync by mutableStateOf(SyncUi()); private set
    var hasNext by mutableStateOf(false); private set
    /** Changes whenever the active player is swapped, so the view rebinds. */
    var playerVersion by mutableIntStateOf(0); private set
    /** Playing a copy downloaded to this phone (offline viewing) instead of streaming from Jellyfin. */
    var local by mutableStateOf(false); private set

    /** Skip intro / recap / credits, or the countdown to the next episode; null = nothing to offer. */
    var prompt by mutableStateOf<SkipPrompt?>(null); private set
    /** The screen holds the countdown while a menu is open or the viewer is using the controls. */
    var holdCountdown = false
    /** Skip intros, recaps and credits and move on without a countdown (Settings > Jellyfin, or the player's button). */
    var autoSkip by mutableStateOf(false)
    /** Auto skip is for shows; films keep the "Skip credits" button. */
    val autoSkipping: Boolean get() = autoSkip && item?.isEpisode == true
    /** What auto skip already passed in this video: rewinding into it afterwards lets you watch it. */
    private val autoSkipped = HashSet<SkipPrompt.Skip>()

    val castAvailable: Boolean get() = castContext != null
    /** The Jellyfin connection in use, for the in-player download button. */
    val jellyfin: JellyfinClient? get() = client

    private var client: JellyfinClient? = null
    private var userId: String? = null
    private var subtitleTrack: SubtitleTrack? = null
    /** A Blu-ray track of a download is read whole; a streamed one a minute at a time, once the film is playing. */
    private var pictureTrack: PictureTrack? = null
    private var pictureStream: PictureStream? = null
    private var pictureJob: Job? = null
    private var triedTranscode = false
    /** Send HEVC to the cast device as-is; turned off for the session if the receiver can't play it. */
    private var castHevc = true
    private var started = false
    private var progressJob: Job? = null
    private val castContext = castContextOrNull(activity)
    private var castPlayer: CastPlayer? = null
    private var syncPlay: SyncPlay? = null
    private var syncWaitingReady = false
    private var queueOnJoin = false
    private var subtitleJob: Job? = null
    private var loadStartedAt = 0L
    private var autoSubs = true
    private var autoDownload = true
    /** The viewer turned subtitles off in this session: later episodes stay off too. */
    private var subsOff = false
    /** Items already searched automatically, so a failed search isn't repeated on every reload. */
    private val autoSearched = HashSet<String>()
    private var onlineJob: Job? = null
    /**
     * Remembered per video: the subtitle delay set for each track, which Open Subtitles file each download
     * came from, and downloads the viewer deleted as out of sync (never downloaded again by themselves).
     */
    private val subMemory = activity.getSharedPreferences("subtitle_memory", android.content.Context.MODE_PRIVATE)
    /** Audio language to start in (Settings > Jellyfin; follows the last track picked). Null = the file's default. */
    private var audioLang: SubLanguage? = SubtitleLanguages.all.first()
    /** Direct play: the Jellyfin audio index to switch to once the player has read the file's tracks. */
    private var pendingAudio: Int? = null
    /**
     * Per show: the audio language and subtitle choice the viewer last picked in one of its episodes, so the
     * next episode (also days later, or autoplayed) starts the same way. Keys audio:<seriesId>, sub:<seriesId>.
     */
    private val seriesTracks = activity.getSharedPreferences("series_tracks", android.content.Context.MODE_PRIVATE)
    /** The kind of subtitle ("full", "sdh", "forced") picked for this show's episodes, or null when nothing was picked. */
    private var seriesSubKind: String? = null

    val activePlayer: Player? get() = if (casting) castPlayer else exo

    private var segments: List<Segment> = emptyList()
    private var segmentsFor: String? = null
    private var nextUp: JfItem? = null
    private var nextJob: Job? = null
    private var promptJob: Job? = null
    private var countdownMs = SkipRules.COUNTDOWN_MS
    /** "Watch credits" was picked: play to the end and stop there. Seeking back out of the credits undoes it. */
    private var stayHere = false
    private var lastPos = -1L
    private var stalledMs = 0L
    /** The next episode is on its way, so reaching the end doesn't start it a second time. */
    private var advancing = false

    // ---- Start / load ----

    fun start(itemId: String, startTicks: Long?) {
        asked = itemId to startTicks
        scope.launch {
            try {
                val config = AppGraph.jellyfinStore.current()?.takeIf { it.isReady }
                    ?: return@launch fail("Jellyfin isn't set up. Add it in Settings > Servers.")
                val uid = config.userId ?: return@launch fail("Choose who is watching first: Settings, Servers, Watching.")
                val c = JellyfinClient(config)
                client = c; userId = uid
                skipBackMs = config.skipBackSec.coerceIn(5, 30) * 1000L
                skipForwardMs = config.skipForwardSec.coerceIn(5, 30) * 1000L
                autoSubs = config.autoSubtitles
                autoDownload = config.downloadSubtitles
                // A new film (also one opened from a notification while this player was open) starts with the
                // usual subtitle choice; "Off" picked for the previous one only carries on to its next episodes.
                subsOff = false
                subLanguage = SubtitleLanguages.byCode(config.subtitleLanguage)
                audioLang = config.audioLanguage.takeIf { it.isNotBlank() }?.let { SubtitleLanguages.byCode(it) }
                // Before the player is made: opened from a notification, nothing else has set downloads up yet.
                if (Offline.supported(activity)) Offline.init(activity)
                if (exo == null) exo = createExo(c)
                if (config.auth != JellyfinAuth.USER) {
                    sync = SyncUi(available = false, unavailableReason = "Watch together needs a username sign-in. Switch to Username in Settings > Servers > Jellyfin.")
                } else if (local && !sync.inGroup) sync = SyncUi()
                local = false
                if (castPlayer == null) castContext?.let { ctx ->
                    castPlayer = CastPlayer(ctx, CastSubtitleConverter()).apply {
                        addListener(listener)
                        setSessionAvailabilityListener(castListener)
                    }
                }
                // A copy downloaded to this phone plays from storage: no network needed, no data used.
                if (Offline.supported(activity)) {
                    Offline.init(activity)
                    watchDownloads()
                    // Resume points saved while offline go to Jellyfin once it can be reached.
                    reportScope.launch { runCatching { Offline.syncPending(c) } }
                    Offline.completed(itemId, uid)?.let { saved ->
                        startLocal(c, uid, saved, startTicks)
                        if (castPlayer?.isCastSessionAvailable == true) castListener.onCastSessionAvailable()
                        return@launch
                    }
                }
                // Fetch the item (for the resume point) and Jellyfin's playback plan at the same time.
                val t0 = System.currentTimeMillis()
                val (first, plan) = coroutineScope {
                    val itemAsync = async { c.item(uid, itemId) }
                    val planAsync = async { fetchPlan(itemId, forceTranscode = false, audio = null, subtitle = null) }
                    itemAsync.await() to planAsync.await()
                }
                Log.i(TAG, "item + playback info in ${System.currentTimeMillis() - t0} ms")
                load(first, startTicks ?: if (first.canResume) first.positionTicks else 0L, prefetched = plan)
                if (castPlayer?.isCastSessionAvailable == true) castListener.onCastSessionAvailable()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                fail(e.message ?: "Couldn't start playback.")
            }
        }
    }

    private var asked: Pair<String, Long?>? = null

    /** After an error: the same video again, from where it stopped. */
    fun tryAgain() {
        val (id, ticks) = asked ?: return
        val playing = item
        error = null; loading = true
        start(playing?.id ?: id, activePlayer?.currentPosition?.takeIf { it > 0 }?.times(TICKS_PER_MS) ?: ticks)
    }

    private fun fail(message: String) { loading = false; error = message }

    private suspend fun startLocal(c: JellyfinClient, uid: String, saved: OfflineInfo, startTicks: Long?) {
        local = true
        if (!sync.inGroup) sync = SyncUi(available = false, unavailableReason = "Watch together streams from the server, so it isn't available for downloads.")
        Log.i(TAG, "playing the download of ${saved.itemId}")
        // A spot saved on this phone that Jellyfin hasn't heard about yet wins. Otherwise Jellyfin's own (it may have
        // been watched on the TV since), if it answers quickly; offline, the spot saved here.
        val start = startTicks
            ?: (if (saved.unsynced) null else kotlinx.coroutines.withTimeoutOrNull(2_500) { runCatching { c.item(uid, saved.itemId) }.getOrNull() })
                ?.let { if (it.canResume) it.positionTicks else 0L }
            ?: saved.positionTicks
        load(saved.toItem(), start, prefetched = localPlan(saved))
    }

    /** A downloaded copy as a playback plan: its tracks as Jellyfin numbered them, subtitles from the saved files. */
    private fun localPlan(s: OfflineInfo) = JfPlayback(
        itemId = s.itemId, mediaSourceId = s.mediaSourceId, playSessionId = null, url = "", isHls = s.converted,
        playMethod = "DirectPlay",
        audioStreams = s.audio.map { it.toStream(isText = false) },
        subtitleStreams = s.subtitles.filter { it.file != null }.map { it.toStream(isText = !it.file.orEmpty().endsWith(".sup")) },
        audioIndex = s.audioIndex, subtitleIndex = null,
    )

    /** (Re)loads [target] on the active player. Also used to switch audio or burn in subtitles. */
    private suspend fun load(
        target: JfItem, startTicks: Long, forceTranscode: Boolean = false,
        audio: Int? = null, subtitle: Int? = null, playWhenReady: Boolean = true,
        prefetched: JfPlayback? = null,
    ) {
        val c = client ?: return
        stopReport()
        loading = true; error = null
        if (target.id != item?.id) { onlineJob?.cancel(); online = OnlineSubs.Idle }
        // A fresh start of an episode: use what the viewer picked for this show before.
        if (audio == null && subtitle == null) applySeriesMemory(target)
        if (target.id != segmentsFor) prepareSkips(target)
        item = target
        var p = prefetched ?: fetchPlan(target.id, forceTranscode, audio, subtitle)
        // Audio in the chosen language: on a fresh start only (a reload for subtitles or casting keeps the track).
        pendingAudio = null
        if (audio == null) preferredAudio(p)?.takeIf { it != p.audioIndex }?.let { want ->
            if (casting || p.playMethod == "Transcode") {
                // Jellyfin builds the stream with one audio track, so ask again for the right one.
                p = fetchPlan(target.id, forceTranscode, want, subtitle)
            } else {
                pendingAudio = want
                p = p.copy(audioIndex = want)
            }
        }
        // Automatic subtitles: only on a fresh start (a reload for audio or casting keeps the current choice).
        var searchOnline = false
        var searchForced = false
        if (subtitle == null && !casting) {
            autoPick(p)?.let { idx ->
                val picture = p.subtitleStreams.firstOrNull { it.index == idx }?.drawn == false
                p = if (picture && idx != p.subtitleIndex) {
                    // DVD subtitles are burned in, so Jellyfin has to build the stream with them.
                    pendingAudio = null
                    fetchPlan(target.id, forceTranscode, p.audioIndex, idx)
                } else p.copy(subtitleIndex = idx)
            }
            if ((p.subtitleIndex ?: -1) >= 0 && toast?.startsWith("Picture subtitles are off") == true) toast = null
            val wantSubs = !subsOff && (seriesSubKind?.let { it != "forced" } ?: autoSubs)
            searchOnline = !local && wantSubs && autoDownload && (p.subtitleIndex ?: -1) < 0 && target.id !in autoSearched
            // Subtitles off and the file has no foreign-parts track: look for one online (matched files only).
            searchForced = !local && !wantSubs && autoDownload && (p.subtitleIndex ?: -1) < 0 && target.id !in autoSearched
        }
        playback = p
        hasNext = target.isEpisode && target.seriesId != null && (nextUp != null || nextJob?.isActive == true || !nextKnown)
        subtitleIndex = p.subtitleIndex ?: -1
        if (searchOnline || searchForced) {
            autoSearched += target.id
            onlineJob?.cancel()
            val lang = spokenLanguage(p)
            onlineJob = scope.launch { if (searchForced) findForcedOnline(lang) else findOnline(auto = true) }
        }
        // Subtitles load alongside the video instead of before it: Jellyfin may need several seconds
        // to pull a subtitle out of a large MKV, and the video shouldn't wait for that.
        subtitleJob?.cancel()
        subtitleFailures = 0
        subtitleJob = scope.launch { loadSubtitleTrack() }
        refreshAudioOptions()
        loadStartedAt = System.currentTimeMillis()
        Log.i(TAG, "playing via ${p.playMethod}" + (if (p.transcodeReasons.isNotEmpty()) " because ${p.transcodeReasons}" else ""))

        // Casting: text subtitles go to the TV as their own track (see CastSubtitleConverter), not burned in.
        val castSub = p.subtitleStreams.firstOrNull { it.index == p.subtitleIndex }?.takeIf { casting && it.isText }
        val media = if (local) {
            localMedia(target) ?: run { fail("This download is missing. Remove it and download it again."); return }
        } else MediaItem.Builder()
            .setUri(onScreen(p.url))
            .apply {
                if (castSub != null) setSubtitleConfigurations(listOf(
                    MediaItem.SubtitleConfiguration.Builder(Uri.parse(onScreen(c.subtitleUrl(p, castSub.index, withToken = true))))
                        .setMimeType(MimeTypes.TEXT_VTT)
                        .setLanguage(castSub.language)
                        .setLabel(castSub.title)
                        .setSelectionFlags(C.SELECTION_FLAG_DEFAULT)
                        .build()
                ))
            }
            .setMediaId(target.id)
            .setMimeType(if (p.isHls) MimeTypes.APPLICATION_M3U8 else if (casting) MimeTypes.VIDEO_MP4 else null)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(title())
                    .setArtworkUri(Uri.parse(onScreen(c.imageUrl(target.seriesId?.takeIf { casting } ?: target.id))))
                    .build()
            )
            .build()
        val player = activePlayer ?: return
        startAtPicture = startTicks > 0 && !p.isHls && player === exo && !sync.inGroup
        player.setMediaItem(media, startTicks / TICKS_PER_MS)
        player.prepare()
        if (castSub != null) scope.launch { delay(2_500); applyCastSubtitleStyle(castContext) }
        player.setPlaybackSpeed(speed)
        // The video loads while the TV switches; it starts once the picture is back. A group doesn't wait for one screen.
        val thisLoad = loadStartedAt
        if (!casting && !sync.inGroup) FrameRate.match(activity, p.frameRate)
        if (loadStartedAt != thisLoad) return // something else was opened meanwhile
        player.playWhenReady = playWhenReady && !(sync.inGroup && syncWaitingReady)
    }

    /** A Chromecast fetches the video itself and can't be told to trust a home certificate, so it gets the plain address. */
    private fun onScreen(url: String) = if (casting) dev.arrhub.api.ServerTrust.forOthers(url) else url

    /** The player's media item for the download of [target], with its title and picture. */
    private suspend fun localMedia(target: JfItem): MediaItem? {
        val saved = Offline.mediaItem(target.id) ?: return null
        val poster = withContext(Dispatchers.IO) { runCatching { Offline.posterFile(target.id).readBytes() }.getOrNull() }
        return saved.buildUpon().setMediaMetadata(
            MediaMetadata.Builder().setTitle(title()).apply {
                // The system can't read app-private files, so hand it the picture itself.
                poster?.let { setArtworkData(it, MediaMetadata.PICTURE_TYPE_FRONT_COVER) }
            }.build()
        ).build()
    }

    private var downloadWatch: Job? = null

    /** Follows this phone's downloads, so a download of what is playing takes over as soon as it finishes. */
    private fun watchDownloads() {
        if (downloadWatch?.isActive == true) return
        downloadWatch = scope.launch {
            // A light check every few seconds: it also catches a download that finished while the stream was
            // buffering or casting, which a one-off "finished" event would miss.
            while (isActive) {
                delay(3_000)
                val playing = item ?: continue
                if (local || playing.id in keptStreaming) continue
                val e = Offline.entries.value[playing.id] ?: continue
                if (e.done && e.info.userId == userId) runCatching { switchToDownload(e.info) }
                    .onFailure { if (it is CancellationException) throw it; Log.w(TAG, "switching to the download failed: ${it.message}") }
            }
        }
    }

    private var switching = false
    /** Titles that keep streaming although their download finished (burned-in subtitles), so the note shows once. */
    private val keptStreaming = HashSet<String>()

    /**
     * The download of what is streaming has just finished: carry on from the copy on the phone, from the same
     * spot, without stopping. The picture stays up during the swap (the view keeps the last frame), the subtitles
     * already on screen stay as they are, and the audio language carries over when the copy has it.
     * Not while casting or watching together (both stream from Jellyfin), and not when Jellyfin burns picture
     * subtitles into the stream (the copy has none): then the download is used the next time this plays.
     */
    private suspend fun switchToDownload(saved: OfflineInfo) {
        val target = item ?: return
        val streamed = playback ?: return
        val player = exo ?: return
        if (local || casting || sync.inGroup || switching || !started || error != null || target.id != saved.itemId) return
        if (player.playbackState == Player.STATE_ENDED || player.playbackState == Player.STATE_IDLE) return
        val burnedIn = streamed.subtitleStreams.firstOrNull { it.index == streamed.subtitleIndex }?.drawn == false
        if (burnedIn) { keptStreaming += target.id; toast = "Downloaded. It plays from the phone next time."; return }
        switching = true
        try {
            val media = localMedia(target) ?: return
            // Anything that changed while the copy was being opened (another title, casting) cancels the swap.
            if (item?.id != target.id || casting || sync.inGroup || local) return
            val plan = localPlan(saved)
            val current = currentStream()
            val keepAudio = streamed.audioIndex?.takeIf { a -> plan.audioStreams.any { it.index == a } }
            val next = plan.copy(
                audioIndex = keepAudio ?: plan.audioIndex,
                // The track on screen stays listed even if the copy has no file of it, so the menu still shows it picked.
                subtitleStreams = plan.subtitleStreams + listOfNotNull(current?.takeIf { cur -> plan.subtitleStreams.none { it.index == cur.index } }),
                subtitleIndex = subtitleIndex.takeIf { it >= 0 },
            )
            Log.i(TAG, "download of ${target.id} finished while streaming; switching to it")
            stopReport()
            local = true
            sync = SyncUi(available = false, unavailableReason = "Watch together streams from the server, so it isn't available for downloads.")
            playback = next
            // Original file: the copy has every audio track, so pick the one that was playing once the player has read them.
            pendingAudio = keepAudio?.takeIf { plan.audioStreams.size > 1 }
            val wasPlaying = player.playWhenReady
            val at = player.currentPosition
            player.setMediaItem(media, at)
            player.prepare()
            player.playWhenReady = wasPlaying
            refreshAudioOptions()
            toast = "Now playing the download"
        } finally {
            switching = false
        }
    }

    /**
     * Asks Jellyfin how to play the item. If the only reason it wants to convert the video is a picture-based
     * default subtitle (DVD), ask again with subtitles off: direct play starts in about a second, while
     * burning subtitles in means waiting for the server to start converting.
     */
    private suspend fun fetchPlan(itemId: String, forceTranscode: Boolean, audio: Int?, subtitle: Int?): JfPlayback {
        val p = askPlan(itemId, forceTranscode, audio, subtitle)
        val picture = subtitle != null && p.subtitleStreams.any { it.index == subtitle && !(if (casting) it.isText else it.drawn) }
        if (!picture || p.playMethod == "Transcode") return p
        // A picture subtitle only shows when Jellyfin burns it in. Playing the file as is would leave it
        // picked in the menu with nothing on screen.
        Log.i(TAG, "picture subtitle $subtitle came back as ${p.playMethod}; asking Jellyfin to burn it in")
        return askPlan(itemId, true, audio, subtitle)
    }

    /** The file each title plays from, which Jellyfin needs to know before it honours a track choice. */
    private val sourceIds = HashMap<String, String>()

    private suspend fun askPlan(itemId: String, forceTranscode: Boolean, audio: Int?, subtitle: Int?): JfPlayback {
        val c = client ?: throw JellyfinException("Jellyfin isn't set up.")
        val uid = userId ?: throw JellyfinException("No Jellyfin user chosen.")
        val profile = withContext(Dispatchers.Default) {
            if (casting) DeviceProfile.buildCast(c.config.maxBitrate, castHevc) else DeviceProfile.build(c.config.maxBitrate)
        }
        val p = c.playbackInfo(uid, itemId, profile, forceTranscode, audio, subtitle, withToken = casting, mediaSourceId = sourceIds[itemId])
        sourceIds[itemId] = p.mediaSourceId
        val onlySubtitles = p.transcodeReasons.isNotEmpty() && p.transcodeReasons.all { it.startsWith("Subtitle", ignoreCase = true) }
        if (subtitle == null && !forceTranscode && !casting && onlySubtitles) {
            // Jellyfin's default track is often the viewer's own earlier pick (it remembers it per film), so it
            // is never dropped silently: a text copy in the same language is used instead when there is one
            // (instant, no re-encode), and a picture track in a language the viewer reads stays on (burned in).
            val def = p.subtitleStreams.firstOrNull { it.index == p.subtitleIndex }
            val twin = def?.let { textTwin(p, it) }
            val wanted = def != null && (subLanguage.matches(def.language) || spokenLanguage(p).matches(def.language))
            if (twin != null) {
                Log.i(TAG, "default picture subtitle ${def?.index} would force a transcode; using text track ${twin.index}")
                val direct = c.playbackInfo(uid, itemId, profile, false, audio, twin.index, withToken = false, mediaSourceId = p.mediaSourceId)
                if (direct.playMethod != "Transcode") return direct
            } else if (!wanted) {
                Log.i(TAG, "default subtitle ${def?.index} (${def?.language}) would force a transcode; retrying with subtitles off")
                val direct = c.playbackInfo(uid, itemId, profile, false, audio, -1, withToken = false, mediaSourceId = p.mediaSourceId)
                if (direct.playMethod != "Transcode") {
                    toast = "Picture subtitles are off so the video starts faster. Turn them on in Subtitles."
                    return direct
                }
            } else {
                Log.i(TAG, "keeping picture subtitle ${def?.index} (${def?.language}); Jellyfin burns it in")
            }
        }
        return p
    }

    fun title(): String {
        val i = item ?: return ""
        return i.seriesName ?: i.name
    }

    fun subtitleLine(): String? {
        val i = item ?: return null
        return if (i.seriesName != null) listOfNotNull(i.episodeLabel, i.name).joinToString(" ") else i.year?.toString()
    }

    /**
     * The film has its own HTTP/1.1 connection. Over HTTP/2 a skip shares one with everything else, and what the server
     * already sent for the old spot has to arrive before the first byte of the new one.
     */
    private val filmClient by lazy {
        ArrHttp.client.newBuilder().protocols(listOf(okhttp3.Protocol.HTTP_1_1)).connectionPool(okhttp3.ConnectionPool()).addInterceptor(dev.arrhub.api.StraightRoute()).build()
    }

    private fun createExo(c: JellyfinClient): ExoPlayer {
        // Auth in a header, so the token never shows up in stream URLs or logs.
        val http = OkHttpDataSource.Factory(filmClient).setDefaultRequestProperties(mapOf("Authorization" to c.authorization))
        // Phones can also read their downloads (offline viewing); anything not downloaded streams as usual.
        val source = if (Offline.supported(activity)) Offline.playbackFactory(http) else http
        // Dolby and DTS sound goes to the phone's own decoder (or the TV's receiver) when it has one, else to FFmpeg.
        val renderers = DefaultRenderersFactory(activity).setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON).setEnableDecoderFallback(true)
        return ExoPlayer.Builder(activity, renderers)
            .setMediaSourceFactory(DefaultMediaSourceFactory(activity).setDataSourceFactory(source))
            .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true)
            .setHandleAudioBecomingNoisy(true)
            // Start after half a second of video instead of ExoPlayer's default 2.5 s; keep a deeper buffer once playing.
            .setLoadControl(
                DefaultLoadControl.Builder()
                    .setBufferDurationsMs(15_000, 50_000, 500, 2_000)
                    .setPrioritizeTimeOverSizeThresholds(true)
                    // What was just watched stays in memory, so a short skip back needs nothing from the server.
                    .setBackBuffer(30_000, true)
                    .build()
            )
            .setSeekBackIncrementMs(10_000)
            .setSeekForwardIncrementMs(30_000)
            .build()
            .apply {
                // Plundarr draws text subtitles itself (for delay and styling), so the player's own text output is off.
                trackSelectionParameters = trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build()
                addListener(listener)
                startSubtitleLoop()
            }
    }

    // ---- Player events ----

    private val listener = object : Player.Listener {
        override fun onPlaybackStateChanged(state: Int) {
            val p = activePlayer ?: return
            when (state) {
                Player.STATE_READY -> {
                    if (loading && loadStartedAt > 0) Log.i(TAG, "first frame ready ${System.currentTimeMillis() - loadStartedAt} ms after loading the stream")
                    loading = false
                    if (!started) {
                        started = true
                        val pos = ticks()
                        report { c, pb -> c.reportStart(pb, pos) }
                        startProgressLoop()
                    }
                    if (sync.inGroup && syncWaitingReady) {
                        syncWaitingReady = false
                        val pos = ticks()
                        scope.launch { runCatching { syncPlay?.ready(pos, false) } }
                    }
                }
                Player.STATE_BUFFERING -> {
                    loading = true
                    if (sync.inGroup && started) {
                        val pos = ticks(); val playing = p.playWhenReady
                        scope.launch { runCatching { syncPlay?.buffering(pos, playing) } }
                        syncWaitingReady = true
                    }
                }
                Player.STATE_ENDED -> onEnded()
                else -> Unit
            }
        }

        override fun onIsPlayingChanged(playing: Boolean) {
            isPlaying = playing
            if (started) { val pos = ticks(); report { c, pb -> c.reportProgress(pb, pos, !playing) } }
        }

        override fun onTracksChanged(tracks: Tracks) {
            applyPendingAudio(); refreshAudioOptions()
            val p = exo
            if (startAtPicture && !tracks.isEmpty && p != null) {
                // Now the player knows where the full pictures are: carry on from the one before the saved spot (see seekNear).
                startAtPicture = false
                p.setSeekParameters(SeekParameters.PREVIOUS_SYNC)
                p.seekTo(p.currentPosition)
                p.setSeekParameters(SeekParameters.EXACT)
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            val target = item ?: return
            // The phone couldn't play the original file: ask Jellyfin to convert it, from the same spot.
            Log.w(TAG, "playback error ${error.errorCodeName} via ${playback?.playMethod}" + if (local) " (download)" else "", error)
            if (local) { fail("Couldn't play the download (${error.errorCodeName}). Remove it and download it again."); return }
            if (casting && castHevc) {
                // An older Chromecast without HEVC: have Jellyfin convert to H.264 instead, from the same spot.
                castHevc = false
                val at = ticks()
                scope.launch { safely { load(target, at, audio = playback?.audioIndex, subtitle = subtitleIndex) } }
            } else if (!triedTranscode && !casting && playback?.playMethod != "Transcode") {
                triedTranscode = true
                val at = ticks()
                scope.launch { safely { load(target, at, forceTranscode = true, audio = playback?.audioIndex, subtitle = subtitleIndex) } }
            } else {
                fail("Playback failed (${error.errorCodeName}).")
            }
        }
    }

    private var startAtPicture = false

    private fun ticks(): Long = (activePlayer?.currentPosition ?: 0L) * TICKS_PER_MS

    private suspend fun safely(block: suspend () -> Unit) {
        try { block() } catch (e: CancellationException) { throw e } catch (e: Exception) { fail(e.message ?: "Something went wrong.") }
    }

    // ---- Controls (route through SyncPlay when in a group) ----

    fun togglePlay() {
        val p = activePlayer ?: return
        if (sync.inGroup) {
            scope.launch { runCatching { if (p.isPlaying) syncPlay?.requestPause() else syncPlay?.requestUnpause() } }
        } else {
            if (p.playbackState == Player.STATE_ENDED) p.seekTo(0)
            p.playWhenReady = !p.playWhenReady
        }
    }

    fun pause() { activePlayer?.pause() }

    fun seekTo(ms: Long) {
        val target = beforeNext(ms.coerceAtLeast(0))
        if (sync.inGroup) scope.launch { runCatching { syncPlay?.requestSeek(target * TICKS_PER_MS) } }
        else activePlayer?.seekTo(target)
    }

    /**
     * For dragging along the bar. A film has a full picture only every few seconds, and showing any other spot means decoding
     * everything since the last one. Nobody aims a long skip to the second, so it starts at that picture: at once, and never too far.
     */
    fun seekNear(ms: Long) {
        val p = activePlayer as? ExoPlayer
        if (p == null || sync.inGroup || kotlin.math.abs(ms - p.currentPosition) < 60_000) return seekTo(ms)
        p.setSeekParameters(SeekParameters.PREVIOUS_SYNC)
        seekTo(ms)
        p.setSeekParameters(SeekParameters.EXACT)
    }

    /** Skipping past the end of an episode stops where the countdown to the next one begins, so it can still be cancelled. */
    private fun beforeNext(ms: Long): Long {
        val dur = activePlayer?.duration ?: return ms
        if (nextUp == null || stayHere || autoSkipping || sync.inGroup || dur <= 60_000) return ms
        val latest = dur - SkipRules.COUNTDOWN_MS - 500
        return if (ms <= latest) ms else maxOf(latest, minOf(ms, activePlayer?.currentPosition ?: 0L))
    }

    fun seekBy(deltaMs: Long) = seekTo((activePlayer?.currentPosition ?: 0L) + deltaMs)
    fun skipBack() = seekBy(-skipBackMs)
    fun skipForward() = seekBy(skipForwardMs)

    @JvmName("applySpeed") fun setSpeed(value: Float) { speed = value; activePlayer?.setPlaybackSpeed(value) }

    // ---- Skip intro and credits, next episode countdown ----

    /** The lookup for the next episode finished (with or without one); false after a network error. */
    private var nextKnown = false

    /** A new video: find its intro and credits, and the episode after it. Neither holds up playback. */
    private fun prepareSkips(target: JfItem) {
        segmentsFor = target.id
        segments = emptyList(); nextUp = null; nextKnown = false
        prompt = null; stayHere = false; autoSkipped.clear()
        countdownMs = SkipRules.COUNTDOWN_MS
        nextJob?.cancel()
        val c = client ?: return
        val uid = userId
        val saved = local
        nextJob = scope.launch {
            launch {
                val cache = Offline.segments(activity)
                if (saved) segments = cache.get(target.id)
                try {
                    segments = c.segments(target.id)
                    if (saved) cache.put(target.id, segments)
                    Log.i(TAG, "segments: ${segments.joinToString { "${it.kind} ${it.startMs / 1000}-${it.endMs / 1000}s" }.ifEmpty { "none" }}")
                } catch (e: CancellationException) { throw e } catch (e: Exception) { Log.i(TAG, "no segments: ${e.message}") }
            }
            if (target.isEpisode && target.seriesId != null && uid != null) {
                try {
                    nextUp = findNext(c, uid, target)
                    nextKnown = true
                    hasNext = nextUp != null
                    Log.i(TAG, "next episode: ${nextUp?.episodeLabel ?: "none"}")
                } catch (e: CancellationException) { throw e } catch (e: Exception) { Log.i(TAG, "next episode lookup failed: ${e.message}") }
            }
        }
        if (promptJob?.isActive != true) promptJob = scope.launch {
            while (isActive) { delay(TICK_MS); updatePrompt() }
        }
    }

    /**
     * The episode after [cur]. Playing a download, the server's answer still decides (so a gap in the downloads
     * isn't jumped over); without a connection it is the next one on the phone.
     */
    private suspend fun findNext(c: JellyfinClient, uid: String, cur: JfItem): JfItem? {
        val sid = cur.seriesId ?: return null
        if (!local) return c.nextEpisode(uid, sid, cur.id)
        val online = kotlinx.coroutines.withTimeoutOrNull(4_000) { runCatching { c.nextEpisode(uid, sid, cur.id) } }
        if (online?.isSuccess == true) return online.getOrNull()
        return Offline.nextDownloaded(cur, uid)?.toItem()
    }

    private fun updatePrompt() {
        val p = activePlayer
        val cur = item
        if (p == null || cur == null || error != null || advancing || !started) { prompt = null; stalledMs = 0; return }
        val pos = p.currentPosition
        val dur = p.duration.takeIf { it > 0 } ?: (cur.runTimeTicks?.div(TICKS_PER_MS) ?: 0L)
        val next = nextUp
        // Some files stop a fraction of a second before their stated end, and the player then waits for ever.
        val stuck = dur > 60_000 && p.playWhenReady && !holdCountdown && dur - pos < 1_500 && pos == lastPos
        stalledMs = if (stuck) stalledMs + TICK_MS else 0
        lastPos = pos
        if (stalledMs >= 2_000 && !sync.inGroup) {
            Log.i(TAG, "stuck at ${pos} of ${dur} ms (state ${p.playbackState}); treating it as the end")
            stalledMs = 0; prompt = null
            onEnded()
            return
        }
        val moving = (p.isPlaying || stuck) && !holdCountdown
        // In a group everyone moves together, so nothing starts by itself there.
        if (next != null && dur > 60_000 && !sync.inGroup) {
            if (pos >= SkipRules.upNextFrom(segments, dur)) {
                if (stayHere) { prompt = null; return }
                if (autoSkipping) {
                    // Without marked credits the episode plays to its real end, and onEnded moves on.
                    prompt = null
                    if (moving && pos >= (SkipRules.finalCredits(segments, dur) ?: Long.MAX_VALUE)) {
                        Log.i(TAG, "auto skip: next episode at ${pos / 1000} of ${dur / 1000} s")
                        playNext()
                    }
                    return
                }
                if (prompt !is SkipPrompt.UpNext) Log.i(TAG, "next episode card at ${pos / 1000} of ${dur / 1000} s")
                if (moving) countdownMs -= TICK_MS
                if (countdownMs <= 0) { playNext(); return }
                prompt = SkipPrompt.UpNext(next, ((countdownMs + 999) / 1000).toInt(), inCredits = dur - pos > SkipRules.COUNTDOWN_MS + 2_000)
                return
            }
            countdownMs = SkipRules.COUNTDOWN_MS
            stayHere = false
        }
        prompt = if (loading) null else SkipRules.skip(segments, pos, dur)
        val offer = prompt as? SkipPrompt.Skip ?: return
        // Final credits close the player, so first be sure that no episode follows.
        val certain = offer.toMs != null || nextKnown
        if (autoSkipping && moving && certain && !sync.inGroup && autoSkipped.add(offer)) {
            Log.i(TAG, "auto skip: ${offer.label} at ${pos / 1000} s")
            toast = offer.label.replace("Skip ", "Skipped ")
            acceptPrompt()
        }
    }

    /** The player's button; remembered for every video, like the switch in Settings. */
    fun toggleAutoSkip() {
        val on = !autoSkip
        autoSkip = on
        if (on) { autoSkipped.clear(); stayHere = false }
        toast = if (on) "Auto skip on: intros, credits, next episode" else "Auto skip off"
        scope.launch { AppGraph.jellyfinStore.current()?.let { AppGraph.jellyfinStore.save(it.copy(autoSkip = on)) } }
    }

    /** The prompt's main button. */
    fun acceptPrompt() {
        when (val pr = prompt) {
            is SkipPrompt.Skip -> {
                prompt = null
                val to = pr.toMs
                if (to != null) seekTo(to)
                else if (sync.inGroup) seekTo((activePlayer?.duration ?: return) - 500)
                else { stopReport(finished = true); activity.finish() }
            }
            is SkipPrompt.UpNext -> playNext()
            null -> Unit
        }
    }

    /** "Watch credits" / "Cancel": no countdown for the rest of this episode. */
    fun dismissPrompt() { if (prompt is SkipPrompt.UpNext) { Log.i(TAG, "next episode card dismissed"); stayHere = true; prompt = null } }

    /** Moves on from the credits. The episode counts as watched, wherever its credits began. */
    private fun playNext() {
        if (advancing) return
        prompt = null
        stopReport(finished = true)
        nextEpisode()
    }

    fun nextEpisode() {
        val cur = item ?: return
        val c = client ?: return
        val uid = userId ?: return
        if (cur.seriesId == null || advancing) return
        advancing = true
        scope.launch {
            try { safely {
                if (local) {
                    val next = nextUp ?: findNext(c, uid, cur)
                        ?: run { toast = "That was the last downloaded episode."; return@safely }
                    triedTranscode = false
                    // The next episode is downloaded too: keep watching offline.
                    val saved = Offline.completed(next.id, uid)
                    if (saved != null) { load(saved.toItem(), saved.positionTicks, prefetched = localPlan(saved)); return@safely }
                    local = false
                    load(next, 0L)
                    return@safely
                }
                val next = nextUp ?: findNext(c, uid, cur) ?: run { toast = "That was the last episode."; return@safely }
                triedTranscode = false
                if (sync.inGroup) syncPlay?.setQueue(next.id, 0L) else load(next, 0L)
            } } finally { advancing = false }
        }
    }

    private fun onEnded() {
        // The old episode can still run out while the next one is being fetched; that must not skip a further one.
        Log.i(TAG, "ended (next: $hasNext, staying: $stayHere, moving on: $advancing, started: $started)")
        if (advancing || !started) return
        stopReport()
        if (sync.inGroup) return // the group decides what's next
        if (hasNext && !stayHere) nextEpisode() else activity.finish()
    }

    // ---- Subtitles ----

    /**
     * The subtitle to turn on by itself: a text track in the chosen language (full ones before forced or SDH).
     * Null keeps Jellyfin's choice. DVD subtitles Jellyfin is already burning in are left alone.
     */
    private fun autoPick(p: JfPlayback): Int? {
        val def = p.subtitleStreams.firstOrNull { it.index == p.subtitleIndex }
        if (def != null && !def.drawn) return null
        if (def == null || def.isText) return autoPick(p, def)
        // The file's own Blu-ray picture track: a text copy is easier to restyle, and one in a language the viewer
        // doesn't read goes off.
        if (!subLanguage.matches(def.language) && !spokenLanguage(p).matches(def.language)) return autoPick(p, null) ?: -1
        return (if (subsOff || seriesSubKind != null) null else textTwin(p, def)?.index) ?: autoPick(p, def)
    }

    private fun autoPick(p: JfPlayback, current: JfMediaStream?): Int? {
        // Subtitles not wanted (setting off, or Off picked for an earlier film): still show the "foreign parts
        // only" track, so lines spoken in another language in an English film aren't left untranslated.
        // Off picked during this film stays fully off until the next one.
        if (subsOff) return forcedPick(p) ?: -1
        // An episode of a show the viewer picked subtitles for before: the same kind of track (full, SDH or forced)
        // in the same language, even when the setting is off.
        seriesSubKind?.let { kind ->
            val same = p.subtitleStreams.filter { subLanguage.matches(it.language) && kindOf(it) == kind }
                .sortedWith(compareByDescending<JfMediaStream> { it.isText }.thenByDescending { it.isDefault }.thenBy { it.isExternal }.thenByDescending { it.index })
                .firstOrNull()
            if (same != null) return same.index
            // Only the foreign-language parts were wanted: never a full track instead.
            if (kind == "forced") return forcedPick(p) ?: -1
        }
        if (!autoSubs && seriesSubKind == null) {
            // Jellyfin may have turned on another language's forced track (Italian "forced" on an English film).
            val wrongForced = current != null && forcedLike(current) && !spokenLanguage(p).matches(current.language)
            return when {
                current == null -> forcedPick(p)
                wrongForced -> forcedPick(p) ?: -1
                else -> null
            }
        }
        if (current != null && subLanguage.matches(current.language) && !current.isForced) return null
        val order = compareBy<JfMediaStream> { forcedLike(it) }.thenBy { hearingImpairedLike(it) }.thenByDescending { it.isDefault }.thenBy { it.isExternal }.thenByDescending { it.index }
        val inLanguage = p.subtitleStreams.filter { subLanguage.matches(it.language) }
        // Text first (instant, no re-encode). Blu-ray rips often only carry picture (PGS) subtitles:
        // then use the full (not forced) picture track.
        return inLanguage.filter { it.isText }.sortedWith(order).firstOrNull()?.index
            ?: inLanguage.filter { !it.isText && !forcedLike(it) }.sortedWith(order).firstOrNull()?.index
            ?: forcedPick(p)
    }

    private fun kindOf(s: JfMediaStream) = when {
        forcedLike(s) -> "forced"
        hearingImpairedLike(s) -> "sdh"
        else -> "full"
    }

    /** Loads this show's remembered picks (see [seriesTracks]) before an episode starts. Films keep the settings. */
    private fun applySeriesMemory(target: JfItem) {
        seriesSubKind = null
        val sid = target.seriesId?.takeIf { target.isEpisode } ?: return
        if (!seriesTracks.contains("audio:$sid") && !seriesTracks.contains("sub:$sid")) return
        seriesTracks.getString("audio:$sid", null)?.let { code ->
            audioLang = code.takeIf { it.isNotBlank() }?.let { SubtitleLanguages.byCode(it) }
        }
        when (val s = seriesTracks.getString("sub:$sid", null)) {
            null -> Unit
            "off" -> subsOff = true
            else -> {
                subLanguage = SubtitleLanguages.byCode(s.substringBefore(':'))
                seriesSubKind = s.substringAfter(':', "full")
                subsOff = false
            }
        }
        Log.i(TAG, "show $sid remembered: audio ${audioLang?.code ?: "file default"}, subtitles " + if (subsOff) "off" else (seriesSubKind?.let { "${subLanguage.code} $it" } ?: "from settings"))
    }

    /** Remembers the viewer's own pick for the rest of this show (episodes only). */
    private fun rememberForSeries(key: String, value: String) {
        val i = item ?: return
        val sid = i.seriesId?.takeIf { i.isEpisode } ?: return
        seriesTracks.edit().putString("$key:$sid", value).apply()
    }

    /** The language the film is being heard in (the playing audio track), else the subtitle language. */
    private fun spokenLanguage(p: JfPlayback): SubLanguage =
        p.audioStreams.firstOrNull { it.index == p.audioIndex }?.language
            ?.let { tag -> SubtitleLanguages.all.firstOrNull { it.matches(tag) } } ?: subLanguage

    /** A forced ("foreign parts only") subtitle in the spoken language: text first, else a picture one (burned in). */
    private fun forcedPick(p: JfPlayback): Int? {
        val lang = spokenLanguage(p)
        val forced = p.subtitleStreams.filter { forcedLike(it) && lang.matches(it.language) }
            .sortedWith(compareByDescending<JfMediaStream> { it.isText }.thenByDescending { namedForced(it) }
                .thenBy { "without formatting" in it.title.lowercase() }.thenByDescending { it.isDefault }.thenBy { it.isExternal })
        return forced.firstOrNull()?.index
    }

    /** A text track with the same language (and forced-ness) as picture track [s], to show instead of burning [s] in. */
    private fun textTwin(p: JfPlayback, s: JfMediaStream): JfMediaStream? {
        val lang = SubtitleLanguages.all.firstOrNull { it.matches(s.language) } ?: return null
        return p.subtitleStreams.filter { it.isText && lang.matches(it.language) && forcedLike(it) == forcedLike(s) }
            .sortedWith(compareBy<JfMediaStream> { hearingImpairedLike(it) != hearingImpairedLike(s) }
                .thenByDescending { it.isDefault }.thenBy { it.isExternal })
            .firstOrNull()
    }

    /** SDH by flag, or named that way ("SDH", "for Deaf", "Hearing impaired"). */
    private fun hearingImpairedLike(s: JfMediaStream): Boolean {
        if (s.isHearingImpaired) return true
        val label = "${s.name.orEmpty()} ${s.title}".lowercase()
        return "sdh" in label || "deaf" in label || "hearing" in label
    }

    /** Forced by flag, or named that way ("Forced", "Foreign parts", "Foreign only"), as many rips only label it. */
    private fun forcedLike(s: JfMediaStream): Boolean {
        if (s.isForced) return true
        val label = "${s.name.orEmpty()} ${s.title} ${s.path.orEmpty().substringAfterLast('/').substringAfterLast('\\')}".lowercase()
        return "forced" in label || "foreign" in label || "signs" in label
    }

    private fun namedForced(s: JfMediaStream): Boolean {
        val label = "${s.name.orEmpty()} ${s.title}".lowercase()
        return "forced" in label || "foreign" in label || "signs" in label
    }

    /** -1 turns subtitles off. Subtitles Plundarr draws switch instantly; DVD ones are burned in by Jellyfin. */
    fun selectSubtitle(index: Int, byViewer: Boolean = true) {
        val p = playback ?: return
        val target = item ?: return
        val stream = p.subtitleStreams.firstOrNull { it.index == index }
        subsOff = index < 0
        stream?.language?.let { tag -> SubtitleLanguages.all.firstOrNull { it.matches(tag) }?.let { subLanguage = it } }
        if (byViewer) {
            val lang = stream?.language?.let { tag -> SubtitleLanguages.all.firstOrNull { it.matches(tag) } }
            when {
                index < 0 -> { seriesSubKind = null; rememberForSeries("sub", "off") }
                stream != null && lang != null -> { seriesSubKind = kindOf(stream); rememberForSeries("sub", "${lang.code}:${kindOf(stream)}") }
            }
        }
        val burnedIn = p.subtitleStreams.firstOrNull { it.index == p.subtitleIndex }?.let { !it.drawn } == true
        val needsReload = casting || burnedIn || (stream != null && !stream.drawn)
        subtitleIndex = index
        if (needsReload) {
            val at = ticks()
            scope.launch { safely { load(target, at, audio = p.audioIndex, subtitle = index, playWhenReady = activePlayer?.playWhenReady ?: true) } }
        } else {
            playback = p.copy(subtitleIndex = index)
            subtitleJob?.cancel()
            subtitleFailures = 0
            subtitleJob = scope.launch { loadSubtitleTrack() }
        }
    }

    private fun delayKey(stream: JfMediaStream): String? =
        item?.id?.let { "delay:$it:" + (stream.path?.substringAfterLast('/')?.substringAfterLast('\\') ?: "#${stream.index}") }

    private fun currentStream(): JfMediaStream? = playback?.subtitleStreams?.firstOrNull { it.index == subtitleIndex }

    private suspend fun loadSubtitleTrack() {
        subtitleTrack = null; pictureTrack = null; pictureStream = null; pictureJob?.cancel(); cues = emptyList(); picture = null
        dropStyled()
        val p = playback ?: return
        val c = client ?: return
        val stream = p.subtitleStreams.firstOrNull { it.index == subtitleIndex } ?: return
        // A delay set earlier for this video's track comes back, so an out-of-sync file only needs fixing once.
        subtitleDelayMs = delayKey(stream)?.let { subMemory.getLong(it, 0L) } ?: 0L
        if (!stream.drawn || casting) return
        if (local) {
            val file = java.io.File(stream.path ?: return)
            if (stream.isBluray) pictureTrack = runCatching { PictureTrack.loadFile(file) }
                .onFailure { Log.w(TAG, "saved subtitle ${stream.index} unreadable: ${it.message}"); toast = "Couldn't read those subtitles." }
                .getOrNull()
            else if (stream.mayBeStyled && !noStyled && useStyled { StyledTrack.loadFile(file) }) return
            else subtitleTrack = runCatching { SubtitleTrack.loadFile(file) }
                .onFailure { Log.w(TAG, "saved subtitle ${stream.index} unreadable: ${it.message}"); toast = "Couldn't read those subtitles." }
                .getOrNull()
            return
        }
        // Jellyfin may need a while to pull a track out of a big file the first time, and the network can drop
        // while the phone sleeps or another app is in front: try a few times before giving up for now.
        val url = c.subtitleUrl(p, stream.index)
        if (stream.isBluray) { pictureStream = PictureStream(url, c.authorization, (item?.runTimeTicks ?: 0L) / 10); return }
        var wait = 2_000L
        for (attempt in 1..4) {
            try {
                if (stream.mayBeStyled && !noStyled && useStyled { StyledTrack.load(c.subtitleUrl(p, stream.index, styled = true), p.fonts, c.authorization) }) { subtitleFailures = 0; return }
                subtitleTrack = SubtitleTrack.load(url, c.authorization)
                subtitleFailures = 0
                return
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "subtitle ${stream.index} load attempt $attempt failed: ${e.message}")
                if (attempt < 4) { delay(wait); wait *= 2 }
            }
        }
        subtitleFailures++
        lastSubtitleTry = System.currentTimeMillis()
        toast = "Couldn't load those subtitles. Plundarr will keep trying."
    }

    private var styledTrack: StyledTrack? = null
    private var styledJob: Job? = null

    private fun dropStyled() {
        styledJob?.cancel(); styledJob = null; styled = null
        // Closing waits for the frame being drawn.
        styledTrack?.let { old -> reportScope.launch { old.close() } }
        styledTrack = null
    }

    /** Draws the track [get] finds, if it needs libass. Without it (or when it fails) the plain lines are shown. */
    private suspend fun useStyled(get: suspend () -> StyledTrack?): Boolean {
        val track = try { get() } catch (e: CancellationException) { throw e } catch (e: Exception) { Log.w(TAG, "styled subtitles not loaded: ${e.message}"); null } ?: return false
        styledTrack = track
        styledJob = scope.launch {
            while (isActive) {
                val started = System.nanoTime()
                val (w, h) = videoOnScreen
                val at = (exo?.currentPosition ?: 0L) - subtitleDelayMs
                val now = try {
                    if (casting || exo == null) null else withContext(Dispatchers.Default) { track.at(at, w, h, subtitleScale, subtitleStyle == SubStyle.YELLOW) }
                } catch (e: CancellationException) { throw e } catch (e: Throwable) {
                    Log.w(TAG, "styled subtitles can't be drawn: $e")
                    noStyled = true; styled = null
                    subtitleJob = scope.launch { loadSubtitleTrack() }
                    return@launch
                }
                if (now !== styled) styled = now
                // A busy sign never takes more than half of the time.
                val took = (System.nanoTime() - started) / 1_000_000
                delay(maxOf(took, 41L - took))
            }
        }
        return true
    }
    /** libass doesn't work on this device. */
    private var noStyled = false

    /** Failed loads of the chosen track in a row; the loop below tries again now and then. */
    private var subtitleFailures = 0
    private var lastSubtitleTry = 0L

    /**
     * A text track is chosen but isn't loaded (the load failed, or was cut off by a reload): load it again.
     * Called when the player comes back to the front, and every so often by the subtitle loop.
     */
    fun ensureSubtitles(force: Boolean = false) {
        if (casting || styledTrack != null || subtitleTrack != null || pictureTrack != null || pictureStream != null || subtitleJob?.isActive == true) return
        val stream = currentStream()?.takeIf { it.drawn } ?: return
        if (!force && (subtitleFailures >= 6 || System.currentTimeMillis() - lastSubtitleTry < 30_000L)) return
        if (force) subtitleFailures = 0
        Log.i(TAG, "subtitle ${stream.index} is chosen but not loaded; loading it again")
        lastSubtitleTry = System.currentTimeMillis()
        subtitleJob = scope.launch { loadSubtitleTrack() }
    }

    /**
     * Loads the next minute of a picture track. The film goes first: only once it plays with two seconds to spare, or
     * after a while anyway on a connection that never gets that far ahead.
     */
    private fun followPictures(stream: PictureStream, player: ExoPlayer, timeUs: Long) {
        if (pictureJob?.isActive == true || stream.enough(timeUs)) return
        if (player.playbackState != Player.STATE_READY) { readySince = 0L; return }
        val now = System.currentTimeMillis()
        if (readySince == 0L) readySince = now
        if (player.totalBufferedDuration < 2_000 && now - readySince < 3_000) return
        if (now < pictureRetryAt) return
        pictureJob = scope.launch {
            try {
                stream.load(timeUs)
                subtitleFailures = 0
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "picture subtitles failed to load: ${e.message}")
                pictureRetryAt = System.currentTimeMillis() + minOf(30_000L, 2_000L shl minOf(subtitleFailures, 4))
                if (++subtitleFailures == 4) toast = "Couldn't load those subtitles. Plundarr will keep trying."
            }
        }
    }
    private var readySince = 0L
    private var pictureRetryAt = 0L

    private fun startSubtitleLoop() {
        scope.launch {
            var ticks = 0
            var shown = -1
            var shownOf: PictureTrack? = null
            while (isActive) {
                val track = subtitleTrack
                val player = exo
                val spot = ((player?.currentPosition ?: 0L) - subtitleDelayMs) * 1000
                val streamed = pictureStream
                if (streamed != null && player != null && !casting) followPictures(streamed, player, spot)
                val pictures = pictureTrack ?: streamed?.takeIf { it.knows(spot) }?.track
                if (track != null && player != null && !casting) {
                    val t = (player.currentPosition - subtitleDelayMs) * 1000
                    val now = track.cuesAt(t)
                    if (now != cues) cues = now
                } else if (cues.isNotEmpty()) cues = emptyList()
                val n = if (pictures != null && player != null && !casting) pictures.at(spot) else -1
                if (n != shown || pictures !== shownOf || (n >= 0 && picture == null)) {
                    shown = n; shownOf = pictures
                    val now = if (n >= 0 && pictures != null) withContext(Dispatchers.Default) { runCatching { pictures.picture(n) }.getOrNull() } else null
                    if (pictureStream === streamed) picture = now
                }
                // Self-repair about every 5 s: a chosen text track must have its cues loaded.
                if (++ticks % 100 == 0 && track == null && styledTrack == null && pictures == null && streamed == null && player != null && !casting) ensureSubtitles()
                delay(50)
            }
        }
    }

    /** Removes the chosen downloaded subtitle file from the server (a wrong or out-of-sync download). */
    fun deleteSubtitle(index: Int) {
        val c = client ?: return
        val uid = userId ?: return
        val target = item ?: return
        scope.launch {
            try {
                val gone = playback?.subtitleStreams?.firstOrNull { it.index == index }
                c.deleteSubtitle(target.id, index)
                gone?.path?.let { path ->
                    // A download the viewer threw away is never picked again automatically.
                    subMemory.getString("dl:${target.id}:$path", null)?.let { remoteId ->
                        val blocked = subMemory.getStringSet("blocked:${target.id}", emptySet()).orEmpty() + remoteId
                        subMemory.edit().putStringSet("blocked:${target.id}", blocked).remove("dl:${target.id}:$path").apply()
                    }
                }
                val p = playback ?: return@launch
                val now = runCatching { c.subtitleStreams(uid, target.id, p.mediaSourceId) }.getOrNull()
                    ?: p.subtitleStreams.filter { it.index != index }
                playback = p.copy(subtitleStreams = now.filter { it.index != index })
                if (subtitleIndex == index) {
                    // Turn on the next best track in the same language, if there is one.
                    val next = playback?.let { autoPickAfterDelete(it) } ?: -1
                    selectSubtitle(next, byViewer = false)
                    subsOff = false
                }
                toast = "Subtitle file removed from the server"
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                toast = if ((e as? JellyfinException)?.code == 403) "Only a Jellyfin admin can remove subtitle files." else "Couldn't remove it: ${e.message}"
            }
        }
    }

    private fun autoPickAfterDelete(p: JfPlayback): Int? =
        p.subtitleStreams.filter { it.isText && subLanguage.matches(it.language) }
            .sortedWith(compareBy<JfMediaStream> { forcedLike(it) }.thenBy { hearingImpairedLike(it) }.thenByDescending { it.index })
            .firstOrNull()?.index

    /** Searches the server's subtitle providers in [subLanguage] (the menu's "Find online"). */
    fun searchOnline() {
        if (local) return
        onlineJob?.cancel()
        onlineJob = scope.launch { findOnline(auto = false) }
    }

    fun downloadOnline(r: RemoteSubtitle) {
        onlineJob?.cancel()
        onlineJob = scope.launch { download(r, auto = false) }
    }

    private suspend fun findOnline(auto: Boolean) {
        val c = client ?: return
        val target = item ?: return
        online = OnlineSubs.Searching
        try {
            // Always search: the plugin list is only used to explain an empty result, never to skip the search.
            val blocked = subMemory.getStringSet("blocked:${target.id}", emptySet()).orEmpty()
            val results = c.searchRemoteSubtitles(target.id, subLanguage.code, playback?.fileName).filter { !auto || it.id !in blocked }
            if (item?.id != target.id) return
            when {
                results.isEmpty() -> online = if (c.subtitleProviders()?.isEmpty() == true) OnlineSubs.NoProvider else OnlineSubs.NoneFound
                // Automatic downloads only take a file Open Subtitles matched to this exact video (by hash):
                // a subtitle made for another cut or frame rate drifts out of sync. Others wait in the menu.
                auto -> results.firstOrNull { it.goodMatch && !it.forced && !it.hearingImpaired }?.let { download(it, auto = true) }
                    // No full file for this release: a matched "foreign parts" one still beats nothing.
                    ?: results.firstOrNull { it.goodMatch && it.forced }?.let { download(it, auto = true, forced = true) }
                    ?: run { online = OnlineSubs.Results(results) }
                else -> online = OnlineSubs.Results(results)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "subtitle search failed: ${e.message}")
            online = if ((e as? JellyfinException)?.code == 403) OnlineSubs.NotAllowed
            else OnlineSubs.Failed(e.message ?: "Couldn't search for subtitles.")
        }
    }

    /**
     * Quietly looks for a "foreign parts only" subtitle in [lang] and downloads it only when Open Subtitles
     * matched it to this exact file (hash or same release). Most films have none, and that is fine: the menu
     * stays as it was, without an error.
     */
    private suspend fun findForcedOnline(lang: SubLanguage) {
        val c = client ?: return
        val target = item ?: return
        try {
            val blocked = subMemory.getStringSet("blocked:${target.id}", emptySet()).orEmpty()
            val results = c.searchRemoteSubtitles(target.id, lang.code, playback?.fileName).filter { it.id !in blocked }
            if (item?.id != target.id) return
            val pick = results.firstOrNull { it.goodMatch && (it.forced || "forced" in it.name.lowercase() || "foreign" in it.name.lowercase()) }
                ?: return
            download(pick, auto = true, forced = true)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "forced subtitle search failed: ${e.message}")
        }
    }

    private suspend fun download(r: RemoteSubtitle, auto: Boolean, forced: Boolean = false) {
        val c = client ?: return
        val uid = userId ?: return
        val target = item ?: return
        // Jellyfin renumbers external files when one is added, so tell the new one apart by its file path.
        val mediaSourceId = playback?.mediaSourceId ?: return
        // Same endpoint as the check below, so both lists carry paths the same way.
        val beforeStreams = runCatching { c.subtitleStreams(uid, target.id, mediaSourceId) }.getOrNull() ?: playback?.subtitleStreams.orEmpty()
        val beforePaths = beforeStreams.mapNotNull { it.path }.toSet()
        val beforeIndexes = beforeStreams.map { it.index }.toSet()
        online = OnlineSubs.Downloading(r.id)
        try {
            c.downloadRemoteSubtitle(target.id, r.id)
            // Jellyfin saves the file next to the video, then rescans the item; wait for the new track to show up.
            repeat(20) {
                delay(1_500)
                val p = playback ?: return
                if (item?.id != target.id) return
                val now = c.subtitleStreams(uid, target.id, p.mediaSourceId)
                val fresh = now.filter { s ->
                    s.isText && if (s.path != null) s.path !in beforePaths
                    else s.index !in beforeIndexes && now.size > beforeStreams.size
                }
                if (fresh.isNotEmpty()) {
                    val pick = fresh.firstOrNull { forced || subLanguage.matches(it.language) } ?: fresh.first()
                    pick.path?.let { subMemory.edit().putString("dl:${target.id}:$it", r.id).apply() }
                    playback = p.copy(subtitleStreams = now)
                    online = OnlineSubs.Idle
                    if (forced) {
                        // Not via selectSubtitle: that would also change the subtitle language setting for this film.
                        subtitleIndex = pick.index
                        playback = playback?.copy(subtitleIndex = pick.index)
                        subtitleJob?.cancel(); subtitleJob = scope.launch { loadSubtitleTrack() }
                        toast = "Subtitles for the foreign-language parts turned on"
                        return
                    }
                    selectSubtitle(pick.index, byViewer = !auto)
                    toast = "${subLanguage.name} subtitles downloaded" + (if (auto) " and turned on" else "")
                    return
                }
            }
            online = OnlineSubs.Failed("Saved on the server, but Jellyfin hasn't listed them yet. Try again in a minute.")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "subtitle download failed: ${e.message}")
            online = if ((e as? JellyfinException)?.code == 403) OnlineSubs.NotAllowed
            else OnlineSubs.Failed(e.message ?: "Couldn't download those subtitles.")
        }
    }

    fun nudgeSubtitleDelay(deltaMs: Long) = setSubtitleDelay(subtitleDelayMs + deltaMs)

    fun setSubtitleDelay(ms: Long) {
        subtitleDelayMs = ms.coerceIn(-60_000, 60_000)
        val key = currentStream()?.let { delayKey(it) } ?: return
        subMemory.edit().apply { if (subtitleDelayMs == 0L) remove(key) else putLong(key, subtitleDelayMs) }.apply()
    }

    // ---- Audio ----

    /** The audio track in [audioLang]: the file's default if it's in that language, else the first, skipping commentary. */
    private fun preferredAudio(p: JfPlayback): Int? {
        val lang = audioLang ?: return null
        val current = p.audioStreams.firstOrNull { it.index == p.audioIndex }
        if (current != null && lang.matches(current.language) && !isCommentary(current)) return null
        return p.audioStreams.filter { lang.matches(it.language) && !isCommentary(it) }
            .sortedWith(compareByDescending<JfMediaStream> { it.isDefault }.thenBy { it.index })
            .firstOrNull()?.index
    }

    private fun isCommentary(s: JfMediaStream) =
        (s.name ?: s.title).contains("commentary", ignoreCase = true) || s.title.contains("commentary", ignoreCase = true)

    private fun applyPendingAudio() {
        val want = pendingAudio ?: return
        val p = playback ?: return
        val player = exo ?: return
        val groups = player.currentTracks.groups.filter { it.type == C.TRACK_TYPE_AUDIO }
        if (groups.isEmpty()) return
        pendingAudio = null
        val i = p.audioStreams.indexOfFirst { it.index == want }
        // Only when the player sees the same tracks Jellyfin lists; otherwise keep the file's default.
        if (groups.size != p.audioStreams.size && i >= 0) {
            // The player sees a different number of tracks than Jellyfin lists: find the wanted one by language.
            val lang = SubtitleLanguages.all.firstOrNull { it.matches(p.audioStreams[i].language) }
            val g = lang?.let { l -> groups.firstOrNull { l.matches(it.getTrackFormat(0).language?.substringBefore('-')) && it.isSupported } }
            if (g != null) {
                player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                    .setOverrideForType(TrackSelectionOverride(g.mediaTrackGroup, 0)).build()
                return
            }
        }
        if (groups.size != p.audioStreams.size || i < 0) {
            // Can't tell the tracks apart: keep what the player chose, which is the file's default.
            playback = p.copy(audioIndex = (p.audioStreams.firstOrNull { it.isDefault } ?: p.audioStreams.firstOrNull())?.index)
            refreshAudioOptions()
            return
        }
        if (!groups[i].isSupported) {
            // This phone can't decode that track (TrueHD, DTS and so on): let Jellyfin convert it instead.
            val target = item ?: return
            val at = ticks()
            scope.launch { safely { load(target, at, forceTranscode = true, audio = want, subtitle = subtitleIndex, playWhenReady = player.playWhenReady) } }
            return
        }
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setOverrideForType(TrackSelectionOverride(groups[i].mediaTrackGroup, 0)).build()
    }

    private fun refreshAudioOptions() {
        val p = playback ?: return
        val player = exo
        val groups = player?.currentTracks?.groups.orEmpty().filter { it.type == C.TRACK_TYPE_AUDIO }
        // Direct play: the file's audio tracks are inside the player, so switch there (instant).
        // Jellyfin lists them in the same order as the file, which gives nicer names.
        audioOptions = if (!casting && p.playMethod != "Transcode" && groups.size > 1) {
            groups.mapIndexed { i, g ->
                val name = if (groups.size == p.audioStreams.size) p.audioStreams[i].title
                else g.getTrackFormat(0).let { f -> listOfNotNull(f.label, f.language, f.channelCount.takeIf { it > 0 }?.let { "${it}ch" }).joinToString(" · ").ifBlank { "Track ${i + 1}" } }
                AudioOption(name, g.isSelected, jfIndex = p.audioStreams.getOrNull(i)?.index, exoGroup = i)
            }
        } else {
            p.audioStreams.map { AudioOption(it.title, it.index == p.audioIndex, it.index, null) }
        }
    }

    fun selectAudio(option: AudioOption) {
        val p = playback ?: return
        p.audioStreams.firstOrNull { it.index == option.jfIndex }?.language?.let { tag ->
            SubtitleLanguages.all.firstOrNull { it.matches(tag) }?.let { audioLang = it; rememberForSeries("audio", it.code) }
        }
        val target = item ?: return
        val player = exo
        val groupIndex = option.exoGroup
        if (groupIndex != null && player != null) {
            val group = player.currentTracks.groups.filter { it.type == C.TRACK_TYPE_AUDIO }.getOrNull(groupIndex) ?: return
            player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, 0)).build()
            playback = p.copy(audioIndex = option.jfIndex ?: p.audioIndex)
        } else if (option.jfIndex != null && option.jfIndex != p.audioIndex) {
            // Transcoding or casting: Jellyfin has to restart the stream with the other track.
            val at = ticks()
            scope.launch { safely { load(target, at, audio = option.jfIndex, subtitle = subtitleIndex, playWhenReady = activePlayer?.playWhenReady ?: true) } }
        }
    }

    // ---- Progress reports to Jellyfin ----

    private fun report(block: suspend (JellyfinClient, JfPlayback) -> Unit) {
        val c = client ?: return
        val p = playback ?: return
        reportScope.launch { runCatching { block(c, p) } }
    }

    private fun startProgressLoop() {
        progressJob?.cancel()
        progressJob = scope.launch {
            while (isActive) {
                delay(10_000)
                val player = activePlayer ?: break
                val pos = ticks(); val paused = !player.isPlaying
                if (local) {
                    // Also kept on the phone, so an offline session resumes in the right place and reaches Jellyfin later.
                    val c = client; val p = playback
                    if (c != null && p != null) reportScope.launch {
                        val saved = Offline.savePosition(p.itemId, pos)
                        if (runCatching { c.reportProgress(p, pos, paused) }.isSuccess) Offline.confirmSynced(p.itemId, saved)
                    }
                } else report { c, p -> c.reportProgress(p, pos, paused) }
            }
        }
    }

    /** Saves the resume point in Jellyfin and lets it stop any transcode. [finished]: only credits were left. */
    fun stopReport(finished: Boolean = false) {
        if (!started) return
        started = false
        progressJob?.cancel()
        val c = client ?: return
        val p = playback ?: return
        val at = if (finished) item?.runTimeTicks ?: ticks() else ticks()
        val wasLocal = local
        val notes = playbackNotes(p)
        reportScope.launch {
            if (notes != null) runCatching { c.sendPlaybackReport(notes) }
            withContext(NonCancellable) {
                val saved = if (wasLocal) Offline.savePosition(p.itemId, at) else null
                val ok = runCatching { c.reportStopped(p, at) }.isSuccess
                if (wasLocal) { if (ok) Offline.confirmSynced(p.itemId, saved) else Offline.syncLater() }
            }
            refreshAfterWatching()
        }
    }

    /** On a TV: how smoothly the video ran, for the report in Jellyfin's log folder. Nothing for a quick look. */
    private fun playbackNotes(p: JfPlayback): String? {
        val player = exo?.takeIf { !casting && activity.isTv() } ?: return null
        val n = player.videoDecoderCounters ?: return null
        n.ensureUpdated()
        val shown = n.renderedOutputBufferCount
        if (shown < 1_000) return null
        val f = player.videoFormat
        return buildString {
            appendLine("Plundarr playback report")
            appendLine("item: ${p.itemId}, ${p.playMethod}")
            appendLine("video: ${f?.sampleMimeType} ${f?.codecs} ${f?.width}x${f?.height}, ${p.frameRate} fps")
            appendLine("screen: ${FrameRate.describe(activity)}")
            appendLine("frames shown: $shown, dropped: ${n.droppedBufferCount}, longest run dropped: ${n.maxConsecutiveDroppedBufferCount}, skipped: ${n.skippedOutputBufferCount}")
        }.also { Log.i(TAG, it) }
    }

    fun reportPausedNow() {
        if (started) { val pos = ticks(); report { c, p -> c.reportProgress(p, pos, true) } }
    }

    // ---- Chromecast ----

    private val castListener = object : SessionAvailabilityListener {
        override fun onCastSessionAvailable() {
            val target = item ?: return
            val at = ticks()
            exo?.pause()
            if (sync.inGroup) leaveGroup()
            // The TV fetches the video from Jellyfin itself, even when this phone has it downloaded.
            local = false
            casting = true; playerVersion++
            cues = emptyList(); picture = null; styled = null
            scope.launch { safely { load(target, at, audio = playback?.audioIndex, subtitle = subtitleIndex) } }
        }

        override fun onCastSessionUnavailable() {
            val target = item ?: return
            val at = ticks()
            casting = false; playerVersion++
            scope.launch { safely { load(target, at, audio = playback?.audioIndex, subtitle = subtitleIndex, playWhenReady = false) } }
        }
    }

    // ---- SyncPlay (watch together) ----

    private fun syncClient(): SyncPlay? {
        if (!sync.available) return null
        val c = client ?: return null
        return syncPlay ?: SyncPlay(c, this).also { syncPlay = it }
    }

    suspend fun groups(): List<SyncGroup> = syncClient()?.groups().orEmpty()

    fun createGroup(name: String) {
        val s = syncClient() ?: return
        queueOnJoin = true
        scope.launch { runCatching { s.create(name) }.onFailure { toast = it.message ?: "Couldn't start a group." } }
    }

    fun joinGroup(group: SyncGroup) {
        val s = syncClient() ?: return
        queueOnJoin = false
        scope.launch { runCatching { s.join(group.id) }.onFailure { toast = it.message ?: "Couldn't join." } }
    }

    fun leaveGroup() {
        val s = syncPlay ?: return
        scope.launch { s.leave() }
        sync = sync.copy(inGroup = false, groupName = null, people = emptyList())
    }

    override fun onJoined(group: SyncGroup) {
        sync = sync.copy(inGroup = true, groupName = group.name, people = group.participants)
        toast = "Joined ${group.name}"
        val target = item ?: return
        if (queueOnJoin) {
            queueOnJoin = false
            // Everyone in the group starts this video from where we are.
            val at = ticks()
            scope.launch { runCatching { syncPlay?.setQueue(target.id, at) } }
        }
    }

    override fun onLeft(reason: String?) {
        sync = sync.copy(inGroup = false, groupName = null, people = emptyList())
        toast = reason ?: "Left the group."
    }

    override fun onMessage(text: String) { toast = text }

    override fun onQueue(queue: SyncQueue) {
        val c = client ?: return
        val uid = userId ?: return
        syncWaitingReady = true
        activePlayer?.pause()
        scope.launch {
            safely {
                if (queue.itemId != item?.id) {
                    triedTranscode = false
                    load(c.item(uid, queue.itemId), queue.startTicks, playWhenReady = false)
                } else {
                    activePlayer?.seekTo(queue.startTicks / TICKS_PER_MS)
                    if (activePlayer?.playbackState == Player.STATE_READY) {
                        syncWaitingReady = false
                        syncPlay?.ready(queue.startTicks, false)
                    }
                }
            }
        }
    }

    override fun onCommand(command: SyncCommand) {
        scope.launch {
            val wait = command.atLocalMs - System.currentTimeMillis()
            if (wait > 0) delay(wait)
            val player = activePlayer ?: return@launch
            val posMs = command.positionTicks?.div(TICKS_PER_MS)
            when (command) {
                is SyncCommand.Unpause -> {
                    if (posMs != null && kotlin.math.abs(player.currentPosition - posMs) > 750) player.seekTo(posMs)
                    player.play()
                }
                is SyncCommand.Pause -> {
                    player.pause()
                    if (posMs != null) player.seekTo(posMs)
                }
                is SyncCommand.Seek -> {
                    player.pause()
                    syncWaitingReady = true
                    if (posMs != null) player.seekTo(posMs)
                    if (player.playbackState == Player.STATE_READY && posMs == null) {
                        syncWaitingReady = false
                        runCatching { syncPlay?.ready(ticks(), false) }
                    }
                }
                is SyncCommand.Stop -> { player.pause(); toast = "The group stopped playback." }
            }
        }
    }

    // ---- Lifecycle ----

    fun release() {
        stopReport()
        syncPlay?.close(); syncPlay = null
        castPlayer?.setSessionAvailabilityListener(null)
        castPlayer?.release(); castPlayer = null
        exo?.release(); exo = null
        scope.coroutineContext[Job]?.cancel()
    }
}

/** Material has numbered icons for 5, 10 and 30 seconds; other amounts use the plain arrows (the label says the time). */
fun skipIcon(back: Boolean, ms: Long): ImageVector = when ((ms / 1000).toInt()) {
    5 -> if (back) androidx.compose.material.icons.Icons.Filled.Replay5 else androidx.compose.material.icons.Icons.Filled.Forward5
    10 -> if (back) androidx.compose.material.icons.Icons.Filled.Replay10 else androidx.compose.material.icons.Icons.Filled.Forward10
    30 -> if (back) androidx.compose.material.icons.Icons.Filled.Replay30 else androidx.compose.material.icons.Icons.Filled.Forward30
    else -> if (back) dev.arrhub.ui.Glyph.Restart else Icons.Filled.FastForward
}
