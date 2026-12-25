package dev.arrhub.notify

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import dev.arrhub.AppGraph
import dev.arrhub.MainActivity
import dev.arrhub.R
import dev.arrhub.api.ArrClient
import dev.arrhub.api.ArrHttp
import dev.arrhub.api.QueuePhase
import dev.arrhub.api.int
import dev.arrhub.api.long
import dev.arrhub.api.obj
import dev.arrhub.api.str
import dev.arrhub.auth.ArrService
import dev.arrhub.auth.ServerConfig
import dev.arrhub.jellyfin.JellyfinConfig
import dev.arrhub.jellyfin.PlundarrServer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.util.concurrent.TimeUnit

/**
 * Checks Radarr, Sonarr (and Jellyfin) for things worth telling the user about and posts Android notifications.
 * Runs from WorkManager every 15 minutes, and every minute while the app is open.
 */
object Notifier {
    private const val WORK_NAME = "plundarr-notifications"
    private const val JELLYFIN_PACKAGE = "org.jellyfin.mobile"
    private const val PENDING_TTL_MS = 48L * 3600 * 1000      // stop waiting for Jellyfin after 2 days
    private const val UNREACHABLE_AFTER = 2                    // failed checks in a row before we say so
    private const val LOW_DISK_SHARE = 0.05                    // warn below 5% free
    private val lock = Mutex()
    /** The Radarr/Sonarr servers of the check that is running, so artwork from them gets their API key. */
    @Volatile private var servers: List<ServerConfig> = emptyList()

    fun createChannels(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = context.getSystemService(NotificationManager::class.java)
        NotifyKind.entries.forEach { k ->
            val ch = NotificationChannel(
                k.channelId, k.title,
                if (k.important) NotificationManager.IMPORTANCE_HIGH else NotificationManager.IMPORTANCE_DEFAULT,
            ).apply { description = k.description }
            nm.createNotificationChannel(ch)
        }
        // The old single "health" channel; health alerts are now split into the HEALTH_* kinds.
        nm.deleteNotificationChannel("health")
    }

    /** Starts or stops the background check to match the settings. */
    fun schedule(context: Context) {
        val wm = WorkManager.getInstance(context)
        wm.cancelUniqueWork("sodarr-notifications")   // name used before the app became Plundarr
        if (!NotifyPrefs(context).masterEnabled) {
            wm.cancelUniqueWork(WORK_NAME); return
        }
        val req = PeriodicWorkRequestBuilder<NotifyWorker>(15, TimeUnit.MINUTES)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        wm.enqueueUniquePeriodicWork(WORK_NAME, ExistingPeriodicWorkPolicy.KEEP, req)
    }

    fun canPost(context: Context): Boolean =
        NotificationManagerCompat.from(context).areNotificationsEnabled() &&
            (Build.VERSION.SDK_INT < 33 || ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED)

    /** One full check. Safe to call from several places; runs one at a time. */
    suspend fun runCheck(context: Context): Unit = lock.withLock {
        val ctx = context.applicationContext
        val prefs = NotifyPrefs(ctx)
        if (!prefs.masterEnabled) return@withLock
        AppGraph.init(ctx)
        val configs = AppGraph.credentialStore.configs.first()
        val jellyfin = runCatching { AppGraph.jellyfinStore.current() }.getOrNull()?.takeIf { it.isReady }
        servers = configs.values.toList()

        for ((service, cfg) in configs) {
            try {
                checkHistory(ctx, prefs, service, cfg, jellyfin != null)
                checkQueue(ctx, prefs, service, cfg)
                markReachable(ctx, prefs, service, true)
                runCatching { checkHealth(ctx, prefs, service, cfg) }
                runCatching { checkDisk(ctx, prefs, service, cfg) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                markReachable(ctx, prefs, service, false, e.message)
            }
        }
        AppGraph.credentialStore.prowlarr.first()?.let { cfg -> runCatching { checkHealth(ctx, prefs, ArrService.PROWLARR, cfg) } }
        runCatching { checkUpcoming(ctx, prefs, configs) }
        runCatching { checkAppUpdate(ctx, prefs) }
        if (jellyfin != null) runCatching { checkJellyfin(ctx, prefs, jellyfin) }
        Unit
    }

    // ---- Radarr/Sonarr history: grabbed, imported, failed ----

    private suspend fun checkHistory(ctx: Context, prefs: NotifyPrefs, service: ArrService, cfg: ServerConfig, trackJellyfin: Boolean) {
        val key = service.name
        val last = prefs.lastSeen(key)
        if (last == null) { prefs.setLastSeen(key, Instant.now()); return }   // first run: no backlog
        val include = if (service == ArrService.RADARR) mapOf("includeMovie" to "true")
        else mapOf("includeSeries" to "true", "includeEpisode" to "true")
        val records = (ArrHttp.get(cfg, "history/since", mapOf("date" to last.toString()) + include) as? JsonArray).orEmpty().plus(PlundarrServer.history(cfg, last))
            .mapNotNull { r -> r as? JsonObject }
            .mapNotNull { r -> r.str("date")?.let { d -> runCatching { Instant.parse(d) }.getOrNull() }?.let { it to r } }
            .filter { (at, _) -> at.isAfter(last) }
            .sortedBy { it.first }
        if (records.isEmpty()) return
        prefs.setLastSeen(key, records.last().first)

        val byType = records.map { it.second }.groupBy { it.str("eventType")?.lowercase().orEmpty() }
        val newPending = mutableListOf<PendingWatch>()

        byType["grabbed"]?.let { list ->
            if (prefs.isOn(NotifyKind.GRABBED)) describe(service, list).forEach { l ->
                postMedia(ctx, NotifyKind.GRABBED, "grab:${l.id}", "Grabbed: ${l.title}", l.body, NotifyArt.of(l.media, cfg))
            }
        }
        val imported = byType["downloadfolderimported"].orEmpty()
        if (imported.isNotEmpty()) {
            if (prefs.isOn(NotifyKind.IMPORTED)) describe(service, imported).forEach { l ->
                postMedia(ctx, NotifyKind.IMPORTED, "imp:${l.id}", "Downloaded: ${l.title}", l.body, NotifyArt.of(l.media, cfg))
            }
            if (trackJellyfin && prefs.isOn(NotifyKind.READY_JELLYFIN)) imported.mapNotNullTo(newPending) { toPending(service, cfg, it) }
        }
        byType["downloadfailed"]?.let { list ->
            if (prefs.isOn(NotifyKind.DOWNLOAD_FAILED)) list.forEach { r ->
                val title = mediaTitle(service, r)
                val why = r.obj("data")?.str("message") ?: r.str("sourceTitle")
                postMedia(ctx, NotifyKind.DOWNLOAD_FAILED, "fail:${r.int("id")}", "Download failed: $title", why, NotifyArt.of(mediaOf(r), cfg))
            }
        }
        if (newPending.isNotEmpty()) {
            prefs.pending = (prefs.pending + newPending).distinctBy { it.key }
        }
    }

    private fun mediaTitle(service: ArrService, r: JsonObject): String = when (service) {
        ArrService.RADARR -> r.obj("movie")?.let { m -> (m.str("title") ?: "Movie") + (m.int("year")?.takeIf { it > 0 }?.let { " ($it)" } ?: "") }
            ?: r.str("sourceTitle") ?: "Movie"
        ArrService.SONARR -> {
            val s = r.obj("series")?.str("title") ?: "Series"
            val e = r.obj("episode")
            if (e != null) "$s " + "S%02dE%02d".format(e.int("seasonNumber") ?: 0, e.int("episodeNumber") ?: 0) else s
        }
        ArrService.PROWLARR -> r.str("sourceTitle") ?: "Release"
    }

    /** The movie or series object a history or queue record carries, for its artwork. */
    private fun mediaOf(r: JsonObject): JsonObject? = r.obj("movie") ?: r.obj("series")

    private class Line(val id: String, val title: String, val body: String?, val media: JsonObject?)

    /** One line per movie; Sonarr episodes of the same series are grouped into one notification. */
    private fun describe(service: ArrService, records: List<JsonObject>): List<Line> = when (service) {
        ArrService.RADARR -> records.map { r ->
            Line("${r.int("movieId") ?: r.int("id")}", mediaTitle(service, r), r.obj("quality")?.obj("quality")?.str("name"), mediaOf(r))
        }
        ArrService.SONARR -> records.groupBy { it.int("seriesId") ?: -1 }.map { (sid, list) ->
            val series = list.first().obj("series")?.str("title") ?: "Series"
            val eps = list.mapNotNull { it.obj("episode") }.distinctBy { it.int("id") }
            if (eps.size <= 1) {
                val e = eps.firstOrNull()
                Line("$sid:${e?.int("id")}", mediaTitle(service, list.first()), e?.str("title"), mediaOf(list.first()))
            } else {
                Line(
                    "$sid:${eps.joinToString(",") { "${it.int("id")}" }}",
                    "$series · ${eps.size} episodes",
                    eps.joinToString(", ") { "S%02dE%02d".format(it.int("seasonNumber") ?: 0, it.int("episodeNumber") ?: 0) },
                    mediaOf(list.first()),
                )
            }
        }
        ArrService.PROWLARR -> emptyList()
    }

    private fun toPending(service: ArrService, cfg: ServerConfig, r: JsonObject): PendingWatch? = when (service) {
        ArrService.RADARR -> r.obj("movie")?.let { m ->
            val title = m.str("title") ?: return null
            val art = NotifyArt.of(m, cfg)
            PendingWatch(
                "movie:${m.int("tmdbId") ?: title}", "movie", title, m.int("year"), tmdbId = m.int("tmdbId"), since = System.currentTimeMillis(),
                poster = art?.poster.orEmpty(), backdrop = art?.backdrop.orEmpty(),
            )
        }
        ArrService.SONARR -> {
            val s = r.obj("series") ?: return null
            val e = r.obj("episode") ?: return null
            val title = s.str("title") ?: return null
            val art = NotifyArt.of(s, cfg)
            PendingWatch(
                "ep:${s.int("tvdbId") ?: title}:${e.int("seasonNumber")}:${e.int("episodeNumber")}", "episode", title,
                tvdbId = s.int("tvdbId"), season = e.int("seasonNumber"), episode = e.int("episodeNumber"),
                episodeTitle = e.str("title"), since = System.currentTimeMillis(),
                poster = art?.poster.orEmpty(), backdrop = art?.backdrop.orEmpty(),
            )
        }
        ArrService.PROWLARR -> null
    }

    // ---- Queue: import blocked, failed pending, warnings ----

    private suspend fun checkQueue(ctx: Context, prefs: NotifyPrefs, service: ArrService, cfg: ServerConfig) {
        val queue = ArrClient.forConfig(cfg).queue()
        val name = "seen_queue_${service.name}"
        val seen = prefs.stringSet(name)
        val attention = queue.filter { it.phase.needsAttention && it.phase != QueuePhase.DOWNLOAD_CLIENT_UNAVAILABLE }
        val now = attention.associateBy { "${it.id}:${it.phase}" }
        if (prefs.isOn(NotifyKind.NEEDS_ATTENTION)) {
            now.filterKeys { it !in seen }.forEach { (k, e) ->
                postMedia(
                    ctx, NotifyKind.NEEDS_ATTENTION, "q:${service.name}:$k",
                    "${e.phase.label}: ${e.title}",
                    (listOf(e.detail).filter { it.isNotBlank() } + e.messages.take(2)).joinToString("\n").ifBlank { null },
                    NotifyArt.of(mediaOf(e.raw), cfg),
                )
            }
        }
        prefs.setStringSet(name, now.keys)
    }

    // ---- Reachability ----

    private fun markReachable(ctx: Context, prefs: NotifyPrefs, service: ArrService, ok: Boolean, error: String? = null) {
        val name = "fail_${service.name}"
        val count = prefs.int(name)
        val id = "down:${service.name}"
        if (ok) {
            if (count >= UNREACHABLE_AFTER && prefs.isOn(NotifyKind.UNREACHABLE)) {
                cancel(ctx, NotifyKind.UNREACHABLE, id)
                post(ctx, NotifyKind.UNREACHABLE, "up:${service.name}", "${service.displayName} is back online", null)
            }
            prefs.setInt(name, 0)
        } else {
            prefs.setInt(name, count + 1)
            if (count + 1 == UNREACHABLE_AFTER && prefs.isOn(NotifyKind.UNREACHABLE)) {
                cancel(ctx, NotifyKind.UNREACHABLE, "up:${service.name}")
                post(ctx, NotifyKind.UNREACHABLE, id, "Can't reach ${service.displayName}", error ?: "The server isn't answering.")
            }
        }
    }

    // ---- Server health (System > Status) and disk space ----

    /** Which switch a health check from Radarr/Sonarr/Prowlarr belongs to, by its source name. */
    private fun healthKind(source: String, type: String): NotifyKind? {
        val s = source.lowercase()
        return when {
            "update" in s -> NotifyKind.HEALTH_UPDATE
            type == "notice" -> null                       // only warnings and errors from here on
            "indexer" in s -> NotifyKind.HEALTH_INDEXERS
            "downloadclient" in s || "importmechanism" in s || "remotepath" in s -> NotifyKind.HEALTH_DOWNLOAD_CLIENT
            "rootfolder" in s || "mount" in s || "diskspace" in s || "recyclebin" in s -> NotifyKind.HEALTH_DISK
            else -> NotifyKind.HEALTH_OTHER
        }
    }

    /**
     * Posts each new warning once. A warning that goes away is cleared from the shade, and is told
     * again only if it comes back later, so the same problem doesn't repeat on every check.
     */
    private suspend fun checkHealth(ctx: Context, prefs: NotifyPrefs, service: ArrService, cfg: ServerConfig) {
        val items = (ArrHttp.get(cfg, "health") as? JsonArray)?.mapNotNull { it as? JsonObject }.orEmpty()
        val now = mutableMapOf<String, Pair<NotifyKind, String>>()
        for (o in items) {
            val type = o.str("type")?.lowercase() ?: "warning"
            if (type == "ok") continue
            val msg = o.str("message")?.trim().orEmpty()
            if (msg.isEmpty()) continue
            val kind = healthKind(o.str("source").orEmpty(), type) ?: continue
            now["h:${service.name}:${o.str("source").orEmpty()}:${msg.hashCode()}"] = kind to msg
        }
        reportOnce(ctx, prefs, "seen_health_${service.name}", now) { kind ->
            when (kind) {
                NotifyKind.HEALTH_INDEXERS -> "${service.displayName}: indexer problem"
                NotifyKind.HEALTH_DOWNLOAD_CLIENT -> "${service.displayName}: download client problem"
                NotifyKind.HEALTH_DISK -> "${service.displayName}: folder problem"
                NotifyKind.HEALTH_UPDATE -> "${service.displayName} update available"
                else -> "${service.displayName} warning"
            }
        }
    }

    /** Radarr's and Sonarr's own health page doesn't warn about a nearly full disk, so check it here. */
    private suspend fun checkDisk(ctx: Context, prefs: NotifyPrefs, service: ArrService, cfg: ServerConfig) {
        val disks = (ArrHttp.get(cfg, "diskspace") as? JsonArray)?.mapNotNull { it as? JsonObject }.orEmpty()
        val now = mutableMapOf<String, Pair<NotifyKind, String>>()
        for (d in disks) {
            val free = d.long("freeSpace") ?: continue
            val total = d.long("totalSpace")?.takeIf { it > 0 } ?: continue
            val path = d.str("path") ?: d.str("label") ?: continue
            if (free.toDouble() / total >= LOW_DISK_SHARE) continue
            val pct = (free * 100.0 / total)
            now["disk:${service.name}:$path"] = NotifyKind.HEALTH_DISK to
                "Only ${dev.arrhub.api.formatBytes(free)} free (${"%.1f".format(pct)}%) on $path"
        }
        reportOnce(ctx, prefs, "seen_disk_${service.name}", now) { "${service.displayName}: disk almost full" }
    }

    private fun reportOnce(ctx: Context, prefs: NotifyPrefs, seenName: String, now: Map<String, Pair<NotifyKind, String>>, title: (NotifyKind) -> String) {
        val seen = prefs.stringSet(seenName)
        now.filterKeys { it !in seen }.forEach { (key, v) ->
            val (kind, msg) = v
            if (prefs.isOn(kind)) post(ctx, kind, key, title(kind), msg)
        }
        // Gone since last time: clear it, so the shade only shows what's still wrong.
        (seen - now.keys).forEach { key -> NotifyKind.entries.forEach { cancel(ctx, it, key) } }
        prefs.setStringSet(seenName, now.keys)
    }

    // ---- Daily "releasing today" ----

    private suspend fun checkUpcoming(ctx: Context, prefs: NotifyPrefs, configs: Map<ArrService, ServerConfig>) {
        if (!prefs.isOn(NotifyKind.UPCOMING)) return
        val today = LocalDate.now()
        if (LocalTime.now().isBefore(LocalTime.of(8, 0)) || prefs.string("upcoming_day") == today.toString()) return
        val lines = mutableListOf<String>()
        for ((_, cfg) in configs) {
            ArrClient.forConfig(cfg).calendar(today, today).forEach { lines += "${it.title} · ${it.detail}" }
        }
        prefs.setString("upcoming_day", today.toString())
        if (lines.isEmpty()) return
        post(ctx, NotifyKind.UPCOMING, "today:$today", "Releasing today: ${lines.size}", lines.joinToString("\n"))
    }

    // ---- New Plundarr release on GitHub (once a day, once per version) ----

    private suspend fun checkAppUpdate(ctx: Context, prefs: NotifyPrefs) {
        if (!prefs.isOn(NotifyKind.APP_UPDATE)) return
        val today = LocalDate.now().toString()
        if (prefs.string("update_day") == today) return
        prefs.setString("update_day", today)
        val release = dev.arrhub.update.Updater.check(ctx) ?: return
        if (prefs.string("update_told") == release.version) return
        prefs.setString("update_told", release.version)
        post(ctx, NotifyKind.APP_UPDATE, "update", "Plundarr ${release.version} is out",
            "Open Settings in Plundarr to update.", Intent(ctx, MainActivity::class.java).putExtra(EXTRA_OPEN_SETTINGS, true))
    }

    const val EXTRA_OPEN_SETTINGS = "open_settings"

    // ---- Jellyfin "ready to watch" ----

    private suspend fun checkJellyfin(ctx: Context, prefs: NotifyPrefs, jf: JellyfinConfig) {
        val pending = prefs.pending
        if (pending.isEmpty()) return
        val lib = JellyfinLibrary(jf)
        val keep = mutableListOf<PendingWatch>()
        val ready = mutableListOf<Pair<PendingWatch, JfLibraryItem>>()
        val now = System.currentTimeMillis()
        for (w in pending) {
            if (now - w.since > PENDING_TTL_MS) continue
            val hit = runCatching { if (w.kind == "movie") lib.findMovie(w) else lib.findEpisode(w) }.getOrNull()
            if (hit != null) ready += w to hit else keep += w
        }
        prefs.pending = keep
        if (!prefs.isOn(NotifyKind.READY_JELLYFIN)) return
        ready.groupBy { it.first.kind + ":" + it.first.title }.forEach { (_, group) ->
            val (w, item) = group.first()
            val title = when {
                w.kind == "movie" -> w.title + (w.year?.let { " ($it)" } ?: "")
                group.size == 1 -> "${w.title} " + "S%02dE%02d".format(w.season ?: 0, w.episode ?: 0)
                else -> "${w.title} · ${group.size} episodes"
            }
            val body = if (w.kind == "episode" && group.size == 1) w.episodeTitle else null
            val art = NotifyArt(w.poster, w.backdrop).takeUnless { it.isEmpty }
            postMedia(ctx, NotifyKind.READY_JELLYFIN, "jf:${w.key}", "Ready to watch: $title", body ?: "It's in your Jellyfin library now.", art, jellyfinIntent(ctx, jf, item.id))
        }
    }

    /** Plays it in Plundarr's own player when playback is on; otherwise just opens Plundarr. */
    private fun jellyfinIntent(ctx: Context, jf: JellyfinConfig, itemId: String): Intent? =
        if (jf.playbackEnabled) dev.arrhub.jellyfin.JellyfinPlayerActivity.intent(ctx, itemId) else null

    // ---- Posting ----

    /** The Settings test: uses the artwork of the latest movie or show in the history, so it looks like the real thing. */
    suspend fun postTest(context: Context) {
        val ctx = context.applicationContext
        val art = runCatching {
            AppGraph.init(ctx)
            val configs = AppGraph.credentialStore.configs.first()
            servers = configs.values.toList()
            configs.values.firstNotNullOfOrNull { cfg ->
                val include = if (cfg.service == ArrService.RADARR) mapOf("includeMovie" to "true") else mapOf("includeSeries" to "true")
                val page = ArrHttp.get(cfg, "history", mapOf("page" to "1", "pageSize" to "10", "sortKey" to "date", "sortDirection" to "descending") + include)
                ((page as? JsonObject)?.get("records") as? JsonArray).orEmpty()
                    .firstNotNullOfOrNull { r -> (r as? JsonObject)?.let { NotifyArt.of(mediaOf(it), cfg) } }
            }
        }.getOrNull()
        postMedia(ctx, NotifyKind.IMPORTED, "test", "Plundarr test notification", "If you can read this, notifications work.", art)
    }

    /** Posts a movie or show notification with its poster and backdrop; without them if they can't be loaded. */
    private suspend fun postMedia(ctx: Context, kind: NotifyKind, key: String, title: String, body: String?, art: NotifyArt?, target: Intent? = null) {
        if (!canPost(ctx)) return
        val loaded = runCatching { NotifyArtLoader.load(ctx, art, servers) }.getOrNull()
        post(ctx, kind, key, title, body, target, loaded)
    }

    @SuppressLint("MissingPermission")
    fun post(ctx: Context, kind: NotifyKind, key: String, title: String, body: String?, target: Intent? = null, art: NotifyArtLoader.Loaded? = null) {
        if (!canPost(ctx)) return
        // Every tap opens Plundarr. A target screen (the player) sits on top of the app, so Back lands in Plundarr.
        val main = Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val id = (kind.channelId + key).hashCode()
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val pi = when {
            target == null -> PendingIntent.getActivity(ctx, id, main, flags)
            target.component?.className == MainActivity::class.java.name ->
                PendingIntent.getActivity(ctx, id, target.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP), flags)
            else -> PendingIntent.getActivities(ctx, id, arrayOf(main, target), flags)
        }
        val n = NotificationCompat.Builder(ctx, kind.channelId)
            .setSmallIcon(R.drawable.ic_notification)
            .apply { (art?.poster ?: appIcon(ctx))?.let { setLargeIcon(it) } }
            .setContentTitle(title)
            .apply { if (!body.isNullOrBlank()) setContentText(body.lineSequence().first()) }
            .apply {
                val backdrop = art?.backdrop
                when {
                    // Expanded: the backdrop across the card, the text under the title, and the poster tucked away.
                    backdrop != null -> setStyle(
                        NotificationCompat.BigPictureStyle().bigPicture(backdrop).bigLargeIcon(null as android.graphics.Bitmap?)
                            .also { s -> if (!body.isNullOrBlank()) s.setSummaryText(body.replace('\n', ' ')) },
                    )
                    !body.isNullOrBlank() -> setStyle(NotificationCompat.BigTextStyle().bigText(body))
                }
            }
            .setGroup(kind.channelId)
            .setAutoCancel(true)
            .setContentIntent(pi)
            .setPriority(if (kind.important) NotificationCompat.PRIORITY_HIGH else NotificationCompat.PRIORITY_DEFAULT)
            .build()
        NotificationManagerCompat.from(ctx).notify(id, n)
    }

    /** The full-colour app icon (its safe-zone square), shown beside the text in the shade and in pop-ups. */
    @Volatile private var cachedAppIcon: android.graphics.Bitmap? = null
    private fun appIcon(ctx: Context): android.graphics.Bitmap? = cachedAppIcon ?: runCatching {
        val src = android.graphics.BitmapFactory.decodeResource(ctx.resources, R.mipmap.ic_launcher_foreground) ?: return null
        // Adaptive icon art is 108dp with the visible 72dp in the middle: keep that centre square.
        val inset = src.width / 6
        val side = src.width - 2 * inset
        // The foreground is a white silhouette on transparent, so lay it on the icon's dark background.
        val crop = android.graphics.Bitmap.createBitmap(side, side, android.graphics.Bitmap.Config.ARGB_8888)
        android.graphics.Canvas(crop).apply {
            drawColor(ctx.getColor(R.color.ic_launcher_background))
            drawBitmap(src, -inset.toFloat(), -inset.toFloat(), null)
        }
        val px = (64 * ctx.resources.displayMetrics.density).toInt().coerceAtLeast(64)
        android.graphics.Bitmap.createScaledBitmap(crop, px, px, true)
    }.getOrNull()?.also { cachedAppIcon = it }

    private fun cancel(ctx: Context, kind: NotifyKind, key: String) {
        NotificationManagerCompat.from(ctx).cancel((kind.channelId + key).hashCode())
    }
}
