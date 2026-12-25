package dev.arrhub.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ButtonRowTest {
    @Test fun `equal widths when every label fits`() {
        assertEquals(listOf(listOf(0, 1, 2)), splitRow(listOf(90, 80, 70), 320, 10))
        assertEquals(listOf(100, 100, 100), shareRow(listOf(90, 80, 70), 320, 10))
    }

    @Test fun `a long label takes room from the short ones`() {
        val need = listOf(110, 130, 60)
        assertEquals(listOf(listOf(0, 1, 2)), splitRow(need, 320, 10))
        val widths = shareRow(need, 320, 10)
        assertEquals(listOf(110, 130, 60), widths)
    }

    @Test fun `buttons that do not fit take the next line`() {
        assertEquals(listOf(listOf(0, 1), listOf(2)), splitRow(listOf(120, 150, 80), 320, 10))
        assertEquals(listOf(listOf(0), listOf(1), listOf(2)), splitRow(listOf(200, 200, 200), 320, 10))
    }

    @Test fun `a line never gets wider than its room`() {
        for (room in 200..420 step 7) for (a in 40..200 step 13) for (b in 40..200 step 17) {
            val need = listOf(a, b, 90)
            for (line in splitRow(need, room, 8)) {
                val widths = shareRow(line.map { need[it] }, room, 8)
                assertTrue(widths.sum() + 8 * (line.size - 1) <= room)
                line.forEachIndexed { i, at -> assertTrue(widths[i] >= minOf(need[at], room)) }
            }
        }
    }
}
