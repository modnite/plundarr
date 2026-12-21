package dev.arrhub.notify

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Rect
import dev.arrhub.api.ArrHttp
import dev.arrhub.api.sizedImageUrl
import dev.arrhub.api.str
import dev.arrhub.auth.ServerConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import java.util.concurrent.TimeUnit

/**
 * Artwork for a movie or show notification. Each list holds the places to try in order: the public
 * TMDB/TheTVDB copy first, then the server's own cached copy (which needs the API key).
 */
data class NotifyArt(val poster: List<String>, val backdrop: List<String>) {
    val isEmpty get() = poster.isEmpty() && backdrop.isEmpty()

    companion object {
        /** Reads the "images" of a Radarr movie or Sonarr series object. */
        fun of(media: JsonObject?, cfg: ServerConfig): NotifyArt? {
            val images = (media?.get("images") as? JsonArray)?.mapNotNull { it as? JsonObject } ?: return null
            fun sources(type: String, width: Int): List<String> {
                val img = images.firstOrNull { it.str("coverType") == type } ?: return emptyList()
                val out = mutableListOf<String>()
                img.str("remoteUrl")?.takeIf { it.startsWith("http") }?.let { out += sizedImageUrl(it, width) }
                img.str("url")?.let { u ->
                    if (u.startsWith("http")) out += u
                    else {
                        // "/MediaCover/12/poster.jpg" already carries any URL base, so join it to the server's root,
                        // and to the full base address too in case a proxy adds the path instead.
                        val base = cfg.baseUrl.trimEnd('/')
                        base.toHttpUrlOrNull()?.let { root -> out += root.newBuilder().encodedPath("/").build().toString().trimEnd('/') + "/" + u.trimStart('/') }
                        out += "$base/${u.trimStart('/')}"
                    }
                }
                return out.distinct()
            }
            return NotifyArt(sources("poster", 342), sources("fanart", 780)).takeUnless { it.isEmpty }
        }
    }
}

/** Downloads notification artwork. Anything that fails just comes back null, so the notification still goes out. */
object NotifyArtLoader {
    private const val MAX_BYTES = 8L * 1024 * 1024
    private val http by lazy { ArrHttp.client.newBuilder().callTimeout(15, TimeUnit.SECONDS).build() }

    class Loaded(val poster: Bitmap?, val backdrop: Bitmap?)

    /** [posterFile]: a poster already saved on the phone (offline downloads), tried before [art]'s addresses. */
    suspend fun load(ctx: Context, art: NotifyArt?, servers: Collection<ServerConfig>, posterFile: java.io.File? = null): Loaded? {
        if ((art == null || art.isEmpty) && posterFile == null) return null
        return withContext(Dispatchers.IO) {
            val density = ctx.resources.displayMetrics.density
            val iconPx = (64 * density).toInt().coerceIn(96, 256)
            val poster = (posterFile?.let { decodeFile(it, iconPx * 2) } ?: art?.poster?.firstNotNullOfOrNull { fetch(it, servers, iconPx * 2) })
                ?.let { squarePoster(it, iconPx) }
            val backdrop = art?.backdrop?.firstNotNullOfOrNull { fetch(it, servers, 1024) }?.let { fitWidth(it, 1024) }
            if (poster == null && backdrop == null) null else Loaded(poster, backdrop)
        }
    }

    private fun fetch(url: String, servers: Collection<ServerConfig>, maxSide: Int): Bitmap? = runCatching {
        val req = Request.Builder().url(url)
        // Only the server the address belongs to gets its API key; TMDB and TheTVDB get none.
        servers.firstOrNull { sameOrigin(url, it.baseUrl) }?.let { req.header("X-Api-Key", it.apiKey) }
        http.newCall(req.build()).execute().use { resp ->
            if (!resp.isSuccessful) return null
            val body = resp.body ?: return null
            if (body.contentLength() > MAX_BYTES) return null
            val source = body.source()
            source.request(MAX_BYTES + 1)
            if (source.buffer.size > MAX_BYTES) return null
            val bytes = source.readByteArray()
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            var sample = 1
            while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxSide) sample *= 2
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
        }
    }.getOrNull()

    private fun decodeFile(file: java.io.File, maxSide: Int): Bitmap? = runCatching {
        if (!file.isFile || file.length() > MAX_BYTES) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxSide) sample *= 2
        BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })
    }.getOrNull()

    private fun sameOrigin(url: String, base: String): Boolean {
        val a = url.toHttpUrlOrNull() ?: return false
        val b = base.toHttpUrlOrNull() ?: return false
        return a.scheme == b.scheme && a.host.equals(b.host, ignoreCase = true) && a.port == b.port
    }

    /** The whole poster, centred in a square, so the shade's square icon doesn't cut off its top and bottom. */
    private fun squarePoster(src: Bitmap, side: Int): Bitmap {
        val out = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
        val scale = minOf(side.toFloat() / src.width, side.toFloat() / src.height)
        val w = (src.width * scale).toInt()
        val h = (src.height * scale).toInt()
        val left = (side - w) / 2
        val top = (side - h) / 2
        Canvas(out).drawBitmap(src, null, Rect(left, top, left + w, top + h), android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG))
        return out
    }

    private fun fitWidth(src: Bitmap, maxW: Int): Bitmap =
        if (src.width <= maxW) src else Bitmap.createScaledBitmap(src, maxW, (src.height * maxW.toFloat() / src.width).toInt().coerceAtLeast(1), true)
}
