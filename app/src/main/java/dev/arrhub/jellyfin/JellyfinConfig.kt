package dev.arrhub.jellyfin

import kotlinx.serialization.Serializable
import java.util.UUID

/** How Plundarr signs in to Jellyfin. */
enum class JellyfinAuth { API_KEY, USER }

/**
 * Optional Jellyfin server for the player remote. Off unless the user sets it up.
 *
 * [token] is either an API key (Dashboard > API Keys) or the access token returned by signing in
 * with a username and password. The password itself is never stored.
 * A config with a blank [token] is an address-only draft (e.g. restored from a backup without keys):
 * the remote stays hidden until the user signs in again.
 */
@Serializable
data class JellyfinConfig(
    val host: String,
    val port: Int = 8096,
    val useHttps: Boolean = false,
    val urlBase: String = "",
    val auth: JellyfinAuth = JellyfinAuth.API_KEY,
    val token: String = "",
    /** Set when signed in as a user: limits the remote to that user's controllable sessions. */
    val userId: String? = null,
    val userName: String? = null,
    /** Legacy: older builds sent this as the DeviceId and copied it between devices. Kept only so old data
     *  still reads; the DeviceId actually sent is [JellyfinDevice.id], which never leaves this install. */
    val deviceId: String = newDeviceId(),
    val serverName: String? = null,
    /** Watch movies and shows inside Plundarr. On by default once Jellyfin is set up; can be turned off. */
    val playbackEnabled: Boolean = true,
    /** Max streaming bitrate in bits/s; null = original quality (direct play whenever possible). */
    val maxBitrate: Int? = null,
    /** Double-tap and skip-button amounts in seconds, 5 to 30. */
    val skipBackSec: Int = 10,
    val skipForwardSec: Int = 30,
    /** Turn on subtitles in [subtitleLanguage] when a video has them. */
    val autoSubtitles: Boolean = true,
    /** ISO 639-2 code, as Jellyfin labels subtitle streams (eng, spa, fre...). */
    val subtitleLanguage: String = "eng",
    /** When a video has none in [subtitleLanguage], fetch them through Jellyfin's subtitle downloader plugin. */
    val downloadSubtitles: Boolean = true,
    /** ISO 639-2 code of the audio track to start with; blank = the file's own default track. */
    val audioLanguage: String = "eng",
    /** Shows only: skip intros, recaps and credits and start the next episode by itself, without a countdown. Also toggled in the player. */
    val autoSkip: Boolean = false,
    /** Phone only: keep playing (sound) when the screen turns off or you switch apps. */
    val backgroundPlay: Boolean = false,
    /** Phone only: turn the screen to full brightness while the player is open. Also toggled in the player. */
    val fullBrightness: Boolean = true,
    /** Phone only: swipe up and down on the left for brightness, on the right for volume. */
    val swipeBrightnessVolume: Boolean = true,
    /** Phone only: swipe left and right to seek. */
    val swipeSeek: Boolean = true,
    /** Phone only: downloads for offline viewing wait for Wi-Fi (or any unmetered network). */
    val downloadWifiOnly: Boolean = true,
) {
    val isReady: Boolean get() = token.isNotBlank()

    /** Keeps this device's playback choices when the sign-in is replaced (new token, user or address). */
    fun withPlaybackPrefsFrom(old: JellyfinConfig?): JellyfinConfig = if (old == null) copy(playbackEnabled = true) else copy(
        playbackEnabled = old.playbackEnabled, maxBitrate = old.maxBitrate,
        skipBackSec = old.skipBackSec, skipForwardSec = old.skipForwardSec,
        autoSubtitles = old.autoSubtitles, subtitleLanguage = old.subtitleLanguage, downloadSubtitles = old.downloadSubtitles,
        audioLanguage = old.audioLanguage, autoSkip = old.autoSkip,
        backgroundPlay = old.backgroundPlay, fullBrightness = old.fullBrightness,
        swipeBrightnessVolume = old.swipeBrightnessVolume, swipeSeek = old.swipeSeek,
        downloadWifiOnly = old.downloadWifiOnly,
    )

    /** e.g. https://jf.example.com:8920/jellyfin (no trailing slash). */
    val baseUrl: String
        get() {
            val scheme = if (useHttps) "https" else "http"
            val h = if (host.contains(':') && !host.startsWith("[")) "[$host]" else host
            val base = urlBase.trim().trim('/').let { if (it.isEmpty()) "" else "/$it" }
            return "$scheme://$h:$port$base"
        }

    override fun toString(): String = "JellyfinConfig(baseUrl=$baseUrl, auth=$auth, user=$userName, token=***)"

    companion object {
        fun newDeviceId(): String = "plundarr-" + UUID.randomUUID().toString()
    }
}
