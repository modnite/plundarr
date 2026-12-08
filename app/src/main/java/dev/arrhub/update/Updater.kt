package dev.arrhub.update

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.provider.Settings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/** A newer Plundarr release on GitHub. */
data class Release(
    val version: String,
    val apkUrl: String,
    val size: Long,
    /** GitHub's SHA-256 of the APK, when it gives one. */
    val sha256: String?,
    val notes: String,
    val pageUrl: String,
)

/**
 * Updates from the project's GitHub releases. Checks the latest release, downloads its APK and hands it
 * to Android's installer, which asks the user to confirm. Android only installs it over this app if it
 * is signed with the same key, so a tampered APK can't replace Plundarr.
 */
object Updater {
    private const val LATEST = "https://api.github.com/repos/modnite/plundarr/releases/latest"
    private val json = Json { ignoreUnknownKeys = true }
    private val http by lazy {
        OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS).build()
    }

    fun installedVersion(context: Context): String =
        runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull().orEmpty()

    /** "1.10.0" > "1.9.2"; a leading "v" is ignored. */
    fun isNewer(candidate: String, current: String): Boolean {
        fun parts(v: String) = v.trim().removePrefix("v").substringBefore('-').split('.').map { it.toIntOrNull() ?: 0 }
        val a = parts(candidate); val b = parts(current)
        for (i in 0 until maxOf(a.size, b.size)) {
            val x = a.getOrElse(i) { 0 }; val y = b.getOrElse(i) { 0 }
            if (x != y) return x > y
        }
        return false
    }

    /** The latest release if it's newer than what's installed, else null. Throws on network errors. */
    suspend fun check(context: Context): Release? = withContext(Dispatchers.IO) {
        val request = Request.Builder().url(LATEST).header("Accept", "application/vnd.github+json").build()
        val body = http.newCall(request).execute().use { r ->
            if (!r.isSuccessful) error("GitHub answered ${r.code}")
            r.body!!.string()
        }
        val o = json.parseToJsonElement(body) as JsonObject
        val tag = o["tag_name"]?.jsonPrimitive?.contentOrNull ?: return@withContext null
        val asset = (o["assets"] as? JsonArray)?.map { it as JsonObject }
            ?.firstOrNull { it["name"]?.jsonPrimitive?.contentOrNull?.endsWith(".apk") == true } ?: return@withContext null
        val release = Release(
            version = tag.removePrefix("v"),
            apkUrl = asset["browser_download_url"]!!.jsonPrimitive.content,
            size = asset["size"]?.jsonPrimitive?.longOrNull ?: 0,
            sha256 = asset["digest"]?.jsonPrimitive?.contentOrNull?.takeIf { it.startsWith("sha256:") }?.removePrefix("sha256:"),
            notes = o["body"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            pageUrl = o["html_url"]?.jsonPrimitive?.contentOrNull.orEmpty(),
        )
        release.takeIf { isNewer(it.version, installedVersion(context)) }
    }

    /** True if Android lets Plundarr install updates; otherwise [installPermissionIntent] opens the switch. */
    fun canInstall(context: Context): Boolean =
        Build.VERSION.SDK_INT < 26 || context.packageManager.canRequestPackageInstalls()

    fun installPermissionIntent(context: Context): Intent =
        Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    /** Downloads the APK (checking GitHub's SHA-256 when given) and starts the install. [progress] gets 0..1. */
    suspend fun downloadAndInstall(context: Context, release: Release, progress: (Float) -> Unit) = withContext(Dispatchers.IO) {
        val dir = File(context.cacheDir, "updates").apply { deleteRecursively(); mkdirs() }
        val file = File(dir, "plundarr-${release.version}.apk")
        val digest = MessageDigest.getInstance("SHA-256")
        http.newCall(Request.Builder().url(release.apkUrl).build()).execute().use { r ->
            if (!r.isSuccessful) error("Download failed (${r.code})")
            val total = r.body!!.contentLength().takeIf { it > 0 } ?: release.size
            r.body!!.byteStream().use { input ->
                file.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    var done = 0L
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n); digest.update(buf, 0, n)
                        done += n
                        if (total > 0) progress((done.toFloat() / total).coerceIn(0f, 1f))
                    }
                }
            }
        }
        val sha = digest.digest().joinToString("") { "%02x".format(it) }
        if (release.sha256 != null && !release.sha256.equals(sha, ignoreCase = true)) {
            file.delete()
            error("The download didn't match the release. Try again.")
        }
        install(context, file)
    }

    private fun install(context: Context, apk: File) {
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(context.packageName)
            if (Build.VERSION.SDK_INT >= 31) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        val id = installer.createSession(params)
        installer.openSession(id).use { session ->
            apk.inputStream().use { input ->
                session.openWrite("plundarr.apk", 0, apk.length()).use { out ->
                    input.copyTo(out)
                    session.fsync(out)
                }
            }
            val intent = Intent(context, InstallResultReceiver::class.java)
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
            session.commit(PendingIntent.getBroadcast(context, id, intent, flags).intentSender)
        }
    }
}

/** Shows Android's "Update Plundarr?" confirmation when the installer asks for it. */
class InstallResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val confirm = (if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                    else intent.getParcelableExtra(Intent.EXTRA_INTENT)) ?: return
                context.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            else -> Unit
        }
    }
}
