package dev.arrhub.api

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.os.Build
import okhttp3.Dns
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.UnknownHostException
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import kotlin.random.Random

/**
 * Finds servers by name, and keeps what it found for as long as the phone stays on the same network. A skip opens a new
 * connection, so without this every skip waits for a lookup.
 *
 * Home networks often hand out two name servers, one that knows the names at home and a public one that does not. After
 * one lost packet Android asks the second, hears that the name does not exist, and can believe that for a day. So when
 * Android finds nothing, or takes long, this asks each of the network's name servers itself.
 */
object ServerNames : Dns {
    private const val FRESH_MS = 5 * 60_000L
    private const val PATIENCE_MS = 700L
    private const val ANSWER_MS = 1_500

    private class Found(val addresses: List<InetAddress>, val at: Long)

    private var connectivity: ConnectivityManager? = null
    private val found = ConcurrentHashMap<String, Found>()
    private val refreshing = ConcurrentHashMap.newKeySet<String>()
    private val threads = Executors.newCachedThreadPool { r -> Thread(r, "server-names").apply { isDaemon = true } }

    fun init(context: Context) { connectivity = context.applicationContext.getSystemService(ConnectivityManager::class.java) }

    override fun lookup(hostname: String): List<InetAddress> {
        if (isAddress(hostname)) return Dns.SYSTEM.lookup(hostname)
        val network = runCatching { connectivity?.activeNetwork }.getOrNull()
        val key = "${network?.networkHandle}/$hostname"
        found[key]?.let { known ->
            if (now() - known.at > FRESH_MS && refreshing.add(key)) {
                threads.execute { try { runCatching { keep(key, search(hostname, network)) } } finally { refreshing.remove(key) } }
            }
            return known.addresses
        }
        return search(hostname, network).also { keep(key, it) }
    }

    private fun now() = System.nanoTime() / 1_000_000

    private fun keep(key: String, addresses: List<InetAddress>) {
        if (found.size > 200) found.clear()
        found[key] = Found(addresses, now())
    }

    private fun search(name: String, network: Network?): List<InetAddress> {
        val android = threads.submit(Callable { Dns.SYSTEM.lookup(name) })
        val failure = try {
            return android.get(PATIENCE_MS, TimeUnit.MILLISECONDS)
        } catch (e: TimeoutException) {
            null
        } catch (e: ExecutionException) {
            e.cause
        }
        askNameServers(name, network).takeIf { it.isNotEmpty() }?.let { return it }
        if (failure != null) throw failure.asUnknown(name)
        return try { android.get() } catch (e: ExecutionException) { throw (e.cause ?: e).asUnknown(name) }
    }

    private fun Throwable.asUnknown(name: String) = this as? UnknownHostException ?: UnknownHostException(name).also { it.initCause(this) }

    private fun askNameServers(name: String, network: Network?): List<InetAddress> {
        val link = runCatching { network?.let { connectivity?.getLinkProperties(it) } }.getOrNull() ?: return emptyList()
        // Someone who encrypts their lookups does not want this one in the open.
        if (Build.VERSION.SDK_INT >= 28 && link.isPrivateDnsActive) return emptyList()
        val asked: List<Future<List<InetAddress>>> = link.dnsServers.map { server ->
            threads.submit(Callable { runCatching { ask(name, server, network) }.getOrDefault(emptyList()) })
        }
        return asked.firstNotNullOfOrNull { a -> a.get().takeIf { it.isNotEmpty() } } ?: emptyList()
    }

    private fun ask(name: String, server: InetAddress, network: Network?, port: Int = 53): List<InetAddress> {
        val id = Random.nextInt(0x10000)
        val question = question(id, name)
        DatagramSocket().use { socket ->
            network?.bindSocket(socket)
            socket.connect(server, port)
            socket.soTimeout = ANSWER_MS / 2
            // Asked twice: the first packet after the phone has been idle is the one that gets lost.
            repeat(2) {
                socket.send(DatagramPacket(question, question.size))
                val answer = DatagramPacket(ByteArray(1500), 1500)
                val came = runCatching { socket.receive(answer) }.isSuccess
                if (came) return addresses(id, name, answer.data.copyOf(answer.length))
            }
        }
        return emptyList()
    }

    internal fun isAddress(host: String) = ':' in host || host.all { it.isDigit() || it == '.' }

    /** A question for the IPv4 addresses of [name], as it goes over the network. */
    internal fun question(id: Int, name: String): ByteArray {
        val labels = name.trimEnd('.').split('.').map { it.encodeToByteArray() }
        require(labels.all { it.size in 1..63 })
        val header = byteArrayOf((id shr 8).toByte(), id.toByte(), 1, 0, 0, 1, 0, 0, 0, 0, 0, 0)
        return labels.fold(header) { all, l -> all + l.size.toByte() + l } + byteArrayOf(0, 0, 1, 0, 1)
    }

    /** The IPv4 addresses in [answer]; empty when it is not a good answer to question [id]. */
    internal fun addresses(id: Int, name: String, answer: ByteArray): List<InetAddress> = runCatching {
        fun two(at: Int) = ((answer[at].toInt() and 0xff) shl 8) or (answer[at + 1].toInt() and 0xff)
        fun afterName(from: Int): Int {
            var at = from
            while (true) {
                val length = answer[at].toInt() and 0xff
                if (length == 0) return at + 1
                if (length >= 0xc0) return at + 2
                at += length + 1
            }
        }
        // An answer, without an error, to this very question.
        if (two(0) != id || two(2) and 0x8000 == 0 || two(2) and 0xf != 0 || two(4) != 1) return emptyList()
        var at = afterName(12) + 4
        if (!answer.copyOfRange(12, at).contentEquals(question(id, name).drop(12).toByteArray())) return emptyList()
        buildList {
            repeat(two(6)) {
                at = afterName(at)
                val length = two(at + 8)
                if (two(at) == 1 && two(at + 2) == 1 && length == 4) add(InetAddress.getByAddress(name, answer.copyOfRange(at + 10, at + 14)))
                at += 10 + length
            }
        }
    }.getOrDefault(emptyList())
}
