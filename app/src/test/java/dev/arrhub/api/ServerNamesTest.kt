package dev.arrhub.api

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ServerNamesTest {
    private val name = "films.home"
    private fun answer(id: Int, flags: Int, vararg records: ByteArray): ByteArray {
        val q = ServerNames.question(id, name)
        q[2] = (flags shr 8).toByte(); q[3] = flags.toByte(); q[7] = records.size.toByte()
        return records.fold(q) { all, r -> all + r }
    }
    private fun record(type: Int, data: ByteArray) = byteArrayOf(0xc0.toByte(), 12, 0, type.toByte(), 0, 1, 0, 0, 0, 60, 0, data.size.toByte()) + data
    private val home = record(1, byteArrayOf(10, 0, 0, 7))

    @Test fun readsTheAddress() =
        assertEquals(listOf("10.0.0.7"), ServerNames.addresses(5, name, answer(5, 0x8180, home)).map { it.hostAddress })

    @Test fun readsPastAnotherName() =
        assertEquals(listOf("10.0.0.7"), ServerNames.addresses(5, name, answer(5, 0x8180, record(5, byteArrayOf(1, 97, 0)), home)).map { it.hostAddress })

    @Test fun refusesWhatIsNoAnswer() {
        assertTrue(ServerNames.addresses(5, name, answer(5, 0x8183)).isEmpty())
        assertTrue(ServerNames.addresses(6, name, answer(5, 0x8180, home)).isEmpty())
        assertTrue(ServerNames.addresses(5, "other.home", answer(5, 0x8180, home)).isEmpty())
        assertTrue(ServerNames.addresses(5, name, answer(5, 0x8180, home).copyOf(35)).isEmpty())
        assertTrue(ServerNames.addresses(5, name, ByteArray(0)).isEmpty())
    }

    @Test fun knowsAnAddressFromAName() {
        assertTrue(ServerNames.isAddress("10.0.0.7")); assertTrue(ServerNames.isAddress("fe80::1")); assertFalse(ServerNames.isAddress("a.wg"))
    }
}
