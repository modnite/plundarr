package dev.arrhub.jellyfin

import org.junit.Assert.assertEquals
import org.junit.Test

class PictureTrackTest {
    private fun segment(seconds: Int, type: Int, vararg data: Int): ByteArray {
        val t = seconds * 90000
        return (listOf(0x50, 0x47, t ushr 24, t ushr 16, t ushr 8, t, 0, 0, 0, 0, type, data.size shr 8, data.size) + data.toList()).map { it.toByte() }.toByteArray()
    }
    private fun show(seconds: Int, state: Int, vararg place: Int) =
        segment(seconds, 0x16, 0x07, 0x80, 0x04, 0x38, 0x10, 0, 0, state, 0, 0, if (place.isEmpty()) 0 else 1, *place)
    private val end = segment(0, 0x80)

    // A 4 by 2 picture at 100, 900: the first line white, the second one see-through but for its last pixel.
    private val track = PictureTrack(
        show(2, 0x80, 0, 5, 0, 0, 0, 100, 3, 132) + segment(2, 0x14, 0, 0, 1, 235, 128, 128, 255) +
            segment(2, 0x15, 0, 5, 0, 0x80, 0, 0, 0, 0, 4, 0, 2, 0, 0x84, 1) + segment(2, 0x15, 0, 5, 0, 0x40, 0, 0, 0, 3, 1, 0, 0) + end +
            show(4, 0) + end +
            // The same picture again, moved, without being sent again.
            show(6, 0, 0, 5, 0, 0, 0, 100, 0, 10) + end,
    )

    @Test fun findsWhatIsOn() {
        assertEquals(3, track.size)
        assertEquals(listOf(-1, 0, -1, 2), listOf(1L, 3L, 5L, 60L).map { track.at(it * 1_000_000) })
    }

    @Test fun unpacksPictures() {
        for (n in listOf(2, 0, 2)) {
            val p = track.picture(n)
            assertEquals(1920 to 1080, p.width to p.height)
            val one = p.pieces.single()
            assertEquals(listOf(100, if (n == 0) 900 else 10, 4, 2), listOf(one.x, one.y, one.width, one.height))
            val white = 0xFFFFFFFF.toInt()
            assertEquals(listOf(white, white, white, white, 0, 0, 0, white), one.pixels.toList())
        }
    }

    /** A track of two hours with a picture every 6 seconds, some large, served in parts by a real server. */
    @Test fun readsALongTrackInParts() = kotlinx.coroutines.runBlocking {
        val file = (0 until 1200).map { n ->
            val t = n * 6 + 10
            show(t, 0x80, 0, 5, 0, 0, 0, 100, 3, 132) + segment(t, 0x14, 0, 0, 1, 235, 128, 128, 255) +
                segment(t, 0x15, 0, 5, 0, 0xC0, 0, 0, 0, 0, 4, 0, 2, *IntArray(1000 + n * 7919 % 50000) { 1 }) + segment(t, 0x80) +
                show(t + 3, 0) + segment(t + 3, 0x80)
        }.fold(java.io.ByteArrayOutputStream()) { o, b -> o.apply { write(b) } }.toByteArray()
        var sent = 0L; var requests = 0
        val server = java.net.ServerSocket(0, 50, java.net.InetAddress.getLoopbackAddress())
        kotlin.concurrent.thread(isDaemon = true) {
            while (!server.isClosed) runCatching {
                server.accept().use { x ->
                    val asked = x.getInputStream().bufferedReader().lineSequence().takeWhile { it.isNotEmpty() }.toList()
                    val (a, b) = asked.first { it.startsWith("Range: ") }.removePrefix("Range: bytes=").split("-").map { it.toInt() }
                    val part = file.copyOfRange(a, minOf(b + 1, file.size))
                    requests++; sent += part.size
                    x.getOutputStream().apply {
                        write("HTTP/1.1 206 OK\r\nConnection: close\r\nContent-Length: ${part.size}\r\nContent-Range: bytes $a-${a + part.size - 1}/${file.size}\r\n\r\n".toByteArray())
                        write(part); flush()
                    }
                }
            }
        }
        try {
            val s = PictureStream("http://127.0.0.1:${server.localPort}/", "", 7_300_000_000)
            for (at in listOf(4000, 4020, 4055, 4100, 700, 13, 7208, 0, 5000)) {
                sent = 0; requests = 0
                s.load(at * 1_000_000L)
                assertEquals("known at $at", true, s.enough(at * 1_000_000L))
                val t = s.track!!
                assertEquals("on at $at", at >= 10 && (at - 10) % 6 < 3, t.at(at * 1_000_000L) >= 0)
                assertEquals("$sent bytes in $requests requests for $at", true, sent < 1_500_000 && requests < 20)
            }
        } finally { server.close() }
    }
}
