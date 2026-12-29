package dev.arrhub.api

import android.content.Context
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import java.io.ByteArrayInputStream
import java.net.Socket
import java.security.KeyStore
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509ExtendedTrustManager
import javax.net.ssl.X509TrustManager

/**
 * Private certificate authorities this device trusts, each for one address only.
 *
 * A Plundarr Server at a home name such as https://plundarr.lan has a certificate Android doesn't know. The code
 * scanned from its page carries the fingerprint of the authority behind it, so the right one can be told from a
 * fake. Every other address is still checked against Android's own list, and so is this one first.
 */
object ServerTrust {
    /** SharedPreferences file: "ca:<host>" is a PEM certificate, "tv:<host>" the address a Chromecast should use. */
    const val PREFS = "server_trust"

    @Volatile private var authorities: Map<String, X509ExtendedTrustManager> = emptyMap()
    @Volatile private var tvAddresses: Map<String, HttpUrl> = emptyMap()

    /** Reads what is saved. Called at start and whenever a backup or another device brought new settings. */
    fun load(context: Context) {
        val all = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).all
        fun of(prefix: String) = all.filterKeys { it.startsWith(prefix) }.mapNotNull { (k, v) -> (v as? String)?.let { k.removePrefix(prefix).lowercase() to it } }
        authorities = of("ca:").mapNotNull { (host, pem) -> runCatching { host to managerFor(parse(pem.encodeToByteArray())) }.getOrNull() }.toMap()
        tvAddresses = of("tv:").mapNotNull { (host, url) -> url.toHttpUrlOrNull()?.let { host to it } }.toMap()
    }

    fun save(context: Context, host: String, certificate: X509Certificate) {
        val pem = "-----BEGIN CERTIFICATE-----\n" + android.util.Base64.encodeToString(certificate.encoded, android.util.Base64.DEFAULT) + "-----END CERTIFICATE-----\n"
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("ca:" + host.lowercase(), pem).commit()
        load(context)
    }

    fun parse(bytes: ByteArray): X509Certificate =
        CertificateFactory.getInstance("X.509").generateCertificate(ByteArrayInputStream(bytes)) as X509Certificate

    /** The plain address other devices can use instead of [url] when this phone trusts its host privately. */
    fun forOthers(url: String): String {
        val from = url.toHttpUrlOrNull() ?: return url
        val to = plainAddress(from.host) ?: return url
        return if (!from.isHttps) url else from.newBuilder().scheme(to.scheme).host(to.host).port(to.port).build().toString()
    }

    /** Where a TV that can't trust a private authority finds [host], or null when it can use the name itself. */
    fun plainAddress(host: String): HttpUrl? = tvAddresses[host.lowercase()]?.takeIf { host.lowercase() in authorities }

    /**
     * Fetches the authority of the server at [address] and returns it only if it matches [fingerprint] from the
     * scanned code. The connection itself isn't checked yet, so nothing private is sent over it.
     */
    fun fetch(address: String, fingerprint: ByteArray): X509Certificate? {
        val unchecked = object : X509ExtendedTrustManager() {
            override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) = throw CertificateException()
            override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String, socket: Socket) = throw CertificateException()
            override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String, engine: SSLEngine) = throw CertificateException()
            override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) = Unit
            override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String, socket: Socket) = Unit
            override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String, engine: SSLEngine) = Unit
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        }
        val client = OkHttpClient.Builder().dns(ServerNames).connectTimeout(8, TimeUnit.SECONDS).readTimeout(8, TimeUnit.SECONDS)
            .followRedirects(false).sslSocketFactory(factory(unchecked), unchecked).build()
        val body = client.newCall(okhttp3.Request.Builder().url("$address/plundarr/v1/certificate").build()).execute().use { r ->
            if (!r.isSuccessful) return null
            r.peekBody(64_000).bytes()
        }
        val certificate = runCatching { parse(body) }.getOrNull() ?: return null
        val got = MessageDigest.getInstance("SHA-256").digest(certificate.encoded)
        return certificate.takeIf { MessageDigest.isEqual(got, fingerprint) }
    }

    private fun managerFor(certificate: X509Certificate?): X509ExtendedTrustManager {
        val store = certificate?.let { KeyStore.getInstance(KeyStore.getDefaultType()).apply { load(null, null); setCertificateEntry("server", it) } }
        val f = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(store) }
        return f.trustManagers.first { it is X509ExtendedTrustManager } as X509ExtendedTrustManager
    }

    private fun factory(manager: X509TrustManager) = SSLContext.getInstance("TLS").apply { init(null, arrayOf(manager), null) }.socketFactory

    private val system by lazy { managerFor(null) }

    /** Android's own check first. Only when that fails, the authority saved for exactly this host. */
    private val manager = object : X509ExtendedTrustManager() {
        private fun orOwn(host: String?, normal: () -> Unit, own: (X509ExtendedTrustManager) -> Unit) {
            try { normal() } catch (e: CertificateException) {
                own(authorities[host?.lowercase()] ?: throw e)
            }
        }
        override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) = system.checkServerTrusted(chain, authType)
        override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String, socket: Socket) =
            orOwn((socket as? SSLSocket)?.handshakeSession?.peerHost, { system.checkServerTrusted(chain, authType, socket) }) { it.checkServerTrusted(chain, authType, socket) }
        override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String, engine: SSLEngine) =
            orOwn(engine.handshakeSession?.peerHost, { system.checkServerTrusted(chain, authType, engine) }) { it.checkServerTrusted(chain, authType, engine) }
        override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) = system.checkClientTrusted(chain, authType)
        override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String, socket: Socket) = system.checkClientTrusted(chain, authType, socket)
        override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String, engine: SSLEngine) = system.checkClientTrusted(chain, authType, engine)
        override fun getAcceptedIssuers(): Array<X509Certificate> = system.acceptedIssuers
    }
    private val sockets by lazy { factory(manager) }

    /** For every client that talks to the person's own servers. The name in the certificate is still checked. */
    fun OkHttpClient.Builder.trustOwnServers(): OkHttpClient.Builder = sslSocketFactory(sockets, manager)
}
