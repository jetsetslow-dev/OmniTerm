package com.jetsetslow.omniterm.data.telnet

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals

class TelnetBufferTest {

    @Test
    fun itGrowsKeepsEveryByteAndStartsOver() {
        val wanted = ByteArray(1_000) { it.toByte() }
        val buffer = TelnetBuffer()

        wanted.take(63).forEach { buffer.write(it.toInt()) }
        buffer.write(wanted.copyOfRange(63, 900))
        for (i in 900 until 1_000) buffer.write(wanted[i].toInt() and 0xFF)

        assertEquals(1_000, buffer.size())
        assertContentEquals(wanted, buffer.toByteArray())

        buffer.reset()
        assertEquals(0, buffer.size())
        buffer.write(255)
        assertContentEquals(byteArrayOf(-1), buffer.toByteArray())
    }
}
