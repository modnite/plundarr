package dev.arrhub.auth

import android.content.Context
import android.net.ConnectivityManager
import android.net.Uri
import android.util.Base64
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.QrCode2
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.common.BitMatrix
import com.google.zxing.qrcode.QRCodeWriter
import dev.arrhub.AppGraph
import dev.arrhub.ui.ButtonLabel
import dev.arrhub.ui.TextButtonPadding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.first
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.InputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.SecureRandom
import java.util.concurrent.TimeUnit

/**
 * Copy servers, Jellyfin and app settings from a phone to another phone or a TV with a QR code.
 * The new device always shows the code and the phone that is already set up scans it (Settings >
 * Copy between devices > Send).
 *
 * An Android device (phone or TV) opens a one-time listener on the local network and shows a QR code holding its address and a
 * random 256-bit key. The sending phone scans it, seals the same contents a backup holds with that key
 * (AES-GCM, see [BackupCodec.seal]) and posts them to it. Nothing leaves the local network, and
 * the key only exists on the receiving screen, so anything not sealed with it is rejected.
 */
object QrSync {
    data class Ticket(val host: String, val port: Int, val key: ByteArray) {
        fun uri(): String = "plundarr://sync?h=$host&p=$port&k=" +
            Base64.encodeToString(key, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
    }

    fun parse(text: String?): Ticket? = runCatching {
        val u = Uri.parse(text ?: return null)
        if (u.scheme != "plundarr" || u.host != "sync") return null
        val key = Base64.decode(u.getQueryParameter("k")!!, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
        if (key.size != 32) return null
        Ticket(u.getQueryParameter("h")!!, u.getQueryParameter("p")!!.toInt(), key)
    }.getOrNull()

    /** This device's IPv4 address on its current Wi-Fi or Ethernet network. */
    fun lanAddress(context: Context): Inet4Address? {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return null
        val props = cm.getLinkProperties(cm.activeNetwork) ?: return null
        return props.linkAddresses.map { it.address }
            .filterIsInstance<Inet4Address>()
            .firstOrNull { !it.isLoopbackAddress && !it.isLinkLocalAddress }
    }

    /** Receiving side (phone or TV): a listener on [address] and the ticket to show as a QR code. Close the socket to stop. */
    fun open(address: InetAddress): Pair<ServerSocket, Ticket> {
        val server = ServerSocket(0, 4, address)
        val key = ByteArray(32).also(SecureRandom()::nextBytes)
        return server to Ticket(address.hostAddress!!, server.localPort, key)
    }

    /**
     * Receiving side: waits for the sending phone and returns what it sent. Requests that weren't sealed with the
     * ticket's key are answered with an error and ignored, so a stray request can't end the wait.
     */
    suspend fun receive(
        server: ServerSocket,
        ticket: Ticket,
        /** The answer to send the phone once the data checks out, e.g. a Jellyfin Quick Connect code. */
        respond: suspend (BackupContents) -> String = { "OK" },
    ): BackupContents = withContext(Dispatchers.IO) {
        while (isActive) {
            val socket = server.accept()
            val contents = socket.use { s ->
                s.soTimeout = 15_000
                val body = runCatching { readPost(s.getInputStream()) }.getOrNull()
                val result = body?.let { runCatching { BackupCodec.open(ticket.key, it) }.getOrNull() }
                val (status, text) = if (result != null) "200 OK" to runCatching { respond(result) }.getOrDefault("OK")
                    else "400 Bad Request" to "Rejected"
                runCatching {
                    s.getOutputStream().apply {
                        write("HTTP/1.1 $status\r\nContent-Type: text/plain\r\nContent-Length: ${text.length}\r\nConnection: close\r\n\r\n$text".encodeToByteArray())
                        flush()
                    }
                }
                result
            }
            if (contents != null) return@withContext contents
        }
        throw kotlinx.coroutines.CancellationException()
    }

    /** Reads one small HTTP POST and returns its body. */
    private fun readPost(input: InputStream): ByteArray {
        val head = StringBuilder()
        while (!head.endsWith("\r\n\r\n")) {
            val b = input.read()
            require(b >= 0 && head.length < 8_192)
            head.append(b.toChar())
        }
        val lines = head.lines()
        require(lines.first().startsWith("POST /sync "))
        val length = lines.firstNotNullOfOrNull { line ->
            line.substringAfter(':', "").takeIf { line.substringBefore(':').trim().equals("Content-Length", ignoreCase = true) }?.trim()?.toIntOrNull()
        } ?: error("no length")
        require(length in 1..1_000_000)
        val body = ByteArray(length)
        var read = 0
        while (read < length) {
            val n = input.read(body, read, length - read)
            require(n > 0)
            read += n
        }
        return body
    }

    /** Phone side: seals this phone's servers, Jellyfin and settings for the device in [ticket] and sends them. */
    suspend fun send(context: Context, ticket: Ticket): String = withContext(Dispatchers.IO) {
        val servers = AppGraph.credentialStore.allConfigs.first().values.toList()
        val jellyfin = AppGraph.jellyfinStore.current()
        val sealed = BackupCodec.seal(ticket.key, servers, jellyfin, AppSettings.snapshot(context))
        val client = OkHttpClient.Builder().connectTimeout(8, TimeUnit.SECONDS).readTimeout(15, TimeUnit.SECONDS).build()
        val host = if (':' in ticket.host) "[${ticket.host}]" else ticket.host
        val request = Request.Builder()
            .url("http://$host:${ticket.port}/sync")
            .post(sealed.toRequestBody("application/octet-stream".toMediaType()))
            .build()
        val answer = client.newCall(request).execute().use { r ->
            if (!r.isSuccessful) throw BackupException("The other device didn't accept it. Show a new code on it and scan again.")
            r.body?.string().orEmpty()
        }
        // The other device asked Jellyfin for its own sign-in (Quick Connect); approve it with this phone's sign-in,
        // so it gets a token of its own instead of sharing this phone's.
        var jellyfinOk = jellyfin != null
        if (answer.startsWith("QC:") && jellyfin != null) {
            jellyfinOk = runCatching { dev.arrhub.jellyfin.JellyfinClient(jellyfin).authorizeQuickConnect(answer.removePrefix("QC:").trim()) }.isSuccess
        }
        (servers.map { it.service.displayName } + listOfNotNull(
            jellyfin?.let { if (jellyfinOk) "Jellyfin" else "Jellyfin's address (sign in on that device)" }, "app settings",
        )).joinToString(", ")
    }

    // ---- Samsung TVs (sync v2) ----
    //
    // A Samsung TV app can't accept connections, so its code works the other way round: it holds a session
    // id, the key and the TV's address (plundarr://sync?v=2&s=…&k=…&t=…). The phone opens a short-lived
    // listener on PULL_PORT and the TV looks for it on its own /24 network:
    //   GET  /sync/<s>        -> base64(sealBytes(key, payload, "plundarr-sync-1"))
    //   POST /sync/<s>/reply  <- base64(sealBytes(key, "OK" or "QC:<code>", "plundarr-sync-1-reply"))
    // Answers carry Access-Control-Allow-Origin: * because the TV app is a web page. Only someone with the
    // key from the TV's screen can open the payload or send a reply that's accepted.

    const val PULL_PORT = 47870
    private val SYNC_AAD = "plundarr-sync-1".encodeToByteArray()
    private val REPLY_AAD = "plundarr-sync-1-reply".encodeToByteArray()

    data class PullTicket(val session: String, val key: ByteArray, val tvHost: String)

    fun parsePull(text: String?): PullTicket? = runCatching {
        val u = Uri.parse(text ?: return null)
        if (u.scheme != "plundarr" || u.host != "sync" || u.getQueryParameter("v") != "2") return null
        val key = Base64.decode(u.getQueryParameter("k")!!, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
        val session = u.getQueryParameter("s")!!
        if (key.size != 32 || !session.matches(Regex("[A-Za-z0-9_-]{8,64}"))) return null
        PullTicket(session, key, u.getQueryParameter("t").orEmpty())
    }.getOrNull()

    /**
     * Phone side for a Samsung TV: serves this phone's setup until the TV has fetched it and replied, or
     * [timeoutMs] passes. [onFetched] runs when the TV has the data. Returns what was sent, for the status line.
     */
    suspend fun serve(context: Context, ticket: PullTicket, timeoutMs: Long = 3 * 60_000L, onFetched: () -> Unit = {}): String =
        withContext(Dispatchers.IO) {
            val mine = lanAddress(context)
                ?: throw BackupException("This phone isn't on Wi-Fi. Connect it to the same network as the TV.")
            val tv = ticket.tvHost.split('.')
            val me = mine.hostAddress.orEmpty().split('.')
            if (tv.size == 4 && me.size == 4 && tv.take(3) != me.take(3)) {
                throw BackupException("The phone and the TV are on different networks (${mine.hostAddress} and ${ticket.tvHost}). Connect both to the same Wi-Fi.")
            }
            val servers = AppGraph.credentialStore.allConfigs.first().values.toList()
            val jellyfin = AppGraph.jellyfinStore.current()
            val body = Base64.encodeToString(
                BackupCodec.sealBytes(ticket.key, BackupCodec.syncPayload(servers, jellyfin, AppSettings.snapshot(context)), SYNC_AAD),
                Base64.NO_WRAP,
            )
            val server = runCatching { ServerSocket().apply { reuseAddress = true; bind(java.net.InetSocketAddress(PULL_PORT), 8) } }
                .getOrElse { throw BackupException("Couldn't open port $PULL_PORT on this phone. Close other copies of Plundarr and try again.") }
            val until = System.currentTimeMillis() + timeoutMs
            var jellyfinOk = jellyfin != null
            var fetched = false
            try {
                while (isActive) {
                    val left = until - System.currentTimeMillis()
                    if (left <= 0) throw BackupException(
                        if (fetched) "The TV didn't finish. Show a new code on the TV and scan again."
                        else "The TV didn't find this phone. Check that both are on the same Wi-Fi, then scan a new code.")
                    server.soTimeout = left.toInt().coerceAtMost(5_000)
                    val socket = try { server.accept() } catch (_: java.net.SocketTimeoutException) { continue }
                    val reply = socket.use { s ->
                        s.soTimeout = 15_000
                        val req = runCatching { readRequest(s.getInputStream()) }.getOrNull()
                        val out = s.getOutputStream()
                        when {
                            req == null -> { respond(out, "400 Bad Request", "Bad request"); null }
                            req.method == "OPTIONS" -> { respond(out, "204 No Content", ""); null }
                            req.method == "GET" && req.path == "/sync/${ticket.session}" -> {
                                respond(out, "200 OK", body)
                                if (!fetched) { fetched = true; withContext(Dispatchers.Main) { onFetched() } }
                                null
                            }
                            req.method == "POST" && req.path == "/sync/${ticket.session}/reply" -> {
                                val text = runCatching {
                                    BackupCodec.openBytes(ticket.key, Base64.decode(req.body.decodeToString().trim(), Base64.NO_WRAP), REPLY_AAD).decodeToString()
                                }.getOrNull()
                                if (text == null) { respond(out, "400 Bad Request", "Rejected"); null }
                                else {
                                    // The TV asked Jellyfin for its own sign-in; approve it with this phone's.
                                    if (text.startsWith("QC:") && jellyfin != null) {
                                        jellyfinOk = runCatching {
                                            dev.arrhub.jellyfin.JellyfinClient(jellyfin).authorizeQuickConnect(text.removePrefix("QC:").trim())
                                        }.isSuccess
                                    }
                                    respond(out, "200 OK", "OK")
                                    text
                                }
                            }
                            else -> { respond(out, "404 Not Found", "Not found"); null }
                        }
                    }
                    if (reply != null) break
                }
            } finally {
                runCatching { server.close() }
            }
            (servers.map { it.service.displayName } + listOfNotNull(
                jellyfin?.let { if (jellyfinOk) "Jellyfin" else "Jellyfin's address (sign in on the TV)" },
            )).joinToString(", ")
        }

    private class HttpRequest(val method: String, val path: String, val body: ByteArray)

    private fun readRequest(input: InputStream): HttpRequest {
        val head = StringBuilder()
        while (!head.endsWith("\r\n\r\n")) {
            val b = input.read()
            require(b >= 0 && head.length < 8_192)
            head.append(b.toChar())
        }
        val lines = head.lines()
        val first = lines.first().split(' ')
        require(first.size >= 2)
        val length = lines.firstNotNullOfOrNull { line ->
            line.substringAfter(':', "").takeIf { line.substringBefore(':').trim().equals("Content-Length", ignoreCase = true) }?.trim()?.toIntOrNull()
        } ?: 0
        require(length in 0..100_000)
        val body = ByteArray(length)
        var read = 0
        while (read < length) {
            val n = input.read(body, read, length - read)
            require(n > 0)
            read += n
        }
        return HttpRequest(first[0], first[1].substringBefore('?'), body)
    }

    private fun respond(out: java.io.OutputStream, status: String, text: String) {
        val bytes = text.encodeToByteArray()
        runCatching {
            out.write(("HTTP/1.1 $status\r\nContent-Type: text/plain\r\nAccess-Control-Allow-Origin: *\r\n" +
                "Access-Control-Allow-Methods: GET, POST, OPTIONS\r\nAccess-Control-Allow-Headers: Content-Type\r\n" +
                "Cache-Control: no-store\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n").encodeToByteArray())
            out.write(bytes)
            out.flush()
        }
    }
}

/** Draws [text] as a QR code: black modules on white with a quiet zone, so phones read it off a dark TV screen. */
@Composable
fun QrCode(text: String, modifier: Modifier = Modifier) {
    val matrix: BitMatrix = remember(text) {
        QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 0, 0, mapOf(EncodeHintType.MARGIN to 0))
    }
    Box(modifier.clip(RoundedCornerShape(12.dp)).background(Color.White).padding(16.dp)) {
        Canvas(Modifier.size(220.dp)) {
            val cell = size.width / matrix.width
            for (y in 0 until matrix.height) for (x in 0 until matrix.width) {
                if (matrix[x, y]) drawRect(Color.Black, Offset(x * cell, y * cell), Size(cell + 0.5f, cell + 0.5f))
            }
        }
    }
}

/**
 * "Copy from another device", the same on phones and TVs: shows this device's QR code and waits until a
 * phone that is set up sends its servers, Jellyfin and settings, then hands them to [onReceived] (the same
 * path as restoring a backup).
 */
@Composable
fun CopyFromDeviceDialog(onReceived: (BackupContents) -> Unit, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val here = if (dev.arrhub.tv.LocalIsTv.current) "TV" else "phone"
    var ticket by remember { mutableStateOf<QrSync.Ticket?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var status by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) {
        val address = QrSync.lanAddress(context)
        val opened = address?.let { runCatching { withContext(Dispatchers.IO) { QrSync.open(it) } }.getOrNull() }
        if (opened == null) { error = "This $here isn't on a local network. Connect it to Wi-Fi and try again."; return@LaunchedEffect }
        val (server, t) = opened
        // accept() blocks, so closing the dialog closes the listener to end the wait.
        kotlinx.coroutines.currentCoroutineContext()[kotlinx.coroutines.Job]?.invokeOnCompletion { runCatching { server.close() } }
        ticket = t
        try {
            // A Jellyfin user sign-in isn't copied: this device gets its own through Quick Connect, approved by the sender.
            var qc: Pair<dev.arrhub.jellyfin.JellyfinConfig, String>? = null
            val received = QrSync.receive(server, t) { contents ->
                val jf = contents.jellyfin?.takeIf { it.auth == dev.arrhub.jellyfin.JellyfinAuth.USER && it.isReady }
                    ?: return@receive "OK"
                val own = jf.copy(token = "", deviceId = dev.arrhub.jellyfin.JellyfinConfig.newDeviceId())
                val (code, secret) = dev.arrhub.jellyfin.JellyfinClient.quickConnectStart(own)
                qc = own to secret
                "QC:$code"
            }
            val pending = qc
            val jellyfin = when {
                pending != null -> {
                    status = "Signing in to Jellyfin…"
                    runCatching { dev.arrhub.jellyfin.JellyfinClient.quickConnectFinish(pending.first, pending.second, 60_000) }.getOrNull()
                        ?: pending.first   // not approved: address only, sign in on this device
                }
                // API keys aren't tied to a device; only the device ID is made this device's own.
                else -> received.jellyfin?.let {
                    if (it.auth == dev.arrhub.jellyfin.JellyfinAuth.USER) it.copy(token = "", deviceId = dev.arrhub.jellyfin.JellyfinConfig.newDeviceId())
                    else it.copy(deviceId = dev.arrhub.jellyfin.JellyfinConfig.newDeviceId())
                }
            }
            onReceived(received.copy(jellyfin = jellyfin))
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            error = "Lost the connection. Close this and try again."
        } finally {
            runCatching { server.close() }
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Copy from another device") },
        text = {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    "On a phone where Plundarr is set up, go to Settings > Copy between devices > Send, and scan this code. " +
                        "Both need to be on the same Wi-Fi. This replaces the servers on this $here.",
                    textAlign = TextAlign.Center,
                )
                if (status != null) Text(status!!, textAlign = TextAlign.Center) else ticket?.let { QrCode(it.uri()) }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error, textAlign = TextAlign.Center) }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss, contentPadding = TextButtonPadding) { ButtonLabel("Cancel") } },
    )
}

/**
 * Settings row "Copy between devices", on phones and TVs alike. A TV (no camera) goes straight to showing
 * its code through [onCopyHere]. A phone asks which way: Send scans another phone's or TV's code and sends
 * this phone's setup to it; Copy here shows this phone's code through [onCopyHere].
 */
@Composable
fun CopyBetweenDevicesRow(onCopyHere: () -> Unit) {
    val context = LocalContext.current
    val isTv = dev.arrhub.tv.LocalIsTv.current
    val scope = rememberCoroutineScope()
    var status by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var choosing by remember { mutableStateOf(false) }

    fun scan() {
        if (busy) return
        status = null
        val options = GmsBarcodeScannerOptions.Builder().setBarcodeFormats(Barcode.FORMAT_QR_CODE).build()
        GmsBarcodeScanning.getClient(context, options).startScan()
            .addOnSuccessListener { barcode ->
                val pull = QrSync.parsePull(barcode.rawValue)
                if (pull != null) {
                    // A Samsung TV: it comes to fetch the setup from this phone.
                    busy = true
                    status = "Waiting for the TV to pick it up… Keep Plundarr open."
                    scope.launch {
                        status = runCatching {
                            "Sent ${QrSync.serve(context, pull, onFetched = { status = "The TV has it. Finishing up…" })} to the TV."
                        }.getOrElse { e -> (e as? BackupException)?.message ?: "Couldn't reach the TV. Check that both are on the same network." }
                        busy = false
                    }
                    return@addOnSuccessListener
                }
                val ticket = QrSync.parse(barcode.rawValue)
                if (ticket == null) { status = "That isn't a Plundarr code. On the other device, open Copy from another device."; return@addOnSuccessListener }
                busy = true
                status = "Sending…"
                scope.launch {
                    status = runCatching { "Sent ${QrSync.send(context, ticket)}." }
                        .getOrElse { e -> (e as? BackupException)?.message ?: "Couldn't reach the other device. Check that both are on the same network." }
                    busy = false
                }
            }
            .addOnFailureListener { status = "The scanner couldn't start. Google Play services may still be downloading it; try again in a minute." }
    }

    ListItem(
        modifier = Modifier.clickable { if (isTv) onCopyHere() else choosing = true },
        leadingContent = { Icon(if (isTv) Icons.Filled.QrCode2 else Icons.Filled.QrCodeScanner, null) },
        headlineContent = { Text("Copy between devices") },
        supportingContent = {
            Text(status ?: if (isTv) "Show a code to scan with Plundarr on your phone"
                else "Send this phone's servers, Jellyfin and settings to another phone or TV, or copy them here")
        },
    )
    if (choosing) {
        AlertDialog(
            onDismissRequest = { choosing = false },
            title = { Text("Copy between devices") },
            text = {
                Text(
                    "Send: scan the code a new phone or TV shows under Copy from another device, to copy this phone's " +
                        "setup to it.\n\nCopy here: show a code on this phone, and scan it with a phone that's already set up.",
                )
            },
            confirmButton = {
                TextButton(onClick = { choosing = false; scan() }, contentPadding = TextButtonPadding) { ButtonLabel("Send") }
            },
            dismissButton = {
                TextButton(onClick = { choosing = false; onCopyHere() }, contentPadding = TextButtonPadding) { ButtonLabel("Copy here") }
            },
        )
    }
}
