package dev.arrhub.api

import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

class StraightRouteTest {
    private val asked = CopyOnWriteArrayList<String>()
    private var broken = false

    /** A tiny server: writes down what it was asked and answers with [answer]. */
    private fun server(name: String, answer: () -> String) = ServerSocket(0, 9, InetAddress.getByName("127.0.0.1")).also { s ->
        thread(isDaemon = true) {
            while (!s.isClosed) runCatching {
                s.accept().use { c ->
                    val lines = generateSequence(c.getInputStream().bufferedReader()::readLine).takeWhile { it.isNotEmpty() }.toList()
                    asked += name + lines.filter { it.startsWith("Range") || it.startsWith("Authorization") }.joinToString("") { " " + it.substringAfter(": ") }
                    c.getOutputStream().run { write((answer() + "\r\nConnection: close\r\nContent-Length: 0\r\n\r\n").toByteArray()); flush() }
                }
            }
        }
    }
    private val films = server("film") { if (broken) "HTTP/1.1 503 Busy" else "HTTP/1.1 206 Partial" }
    private val door = server("door") { "HTTP/1.1 302 Found\r\nLocation: http://127.0.0.1:${films.localPort}/film?ApiKey=x" }
    private val client = OkHttpClient.Builder().addInterceptor(StraightRoute()).build()
    private fun get(from: Int) = client.newCall(
        Request.Builder().url("http://localhost:${door.localPort}/film").header("Range", "bytes=$from-").header("Authorization", "secret").build(),
    ).execute().use { it.code }

    @After fun stop() { door.close(); films.close() }

    @Test fun asksTheWayOnce() {
        assertEquals(listOf(206, 206, 206), listOf(get(0), get(5), get(9)))
        assertEquals(1, asked.count { it.startsWith("door") })
        assertEquals(listOf("film bytes=0-", "film bytes=5-", "film bytes=9-"), asked.filter { it.startsWith("film") })
        assertFalse(asked.any { it.startsWith("film") && "secret" in it })
    }

    @Test fun asksAgainWhenTheWayIsGone() {
        get(0); broken = true
        assertEquals(503, get(5))
        assertEquals(2, asked.count { it.startsWith("door") })
    }
}
