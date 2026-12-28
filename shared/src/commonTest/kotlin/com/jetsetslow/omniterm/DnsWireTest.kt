package com.jetsetslow.omniterm

import com.jetsetslow.omniterm.data.serializeDnsQuery
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertFailsWith

class DnsWireTest {
    @Test
    fun queryHasStandardHeaderAndLabels() {
        val expected = byteArrayOf(
            0x12, 0x34, 0x01, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00,
            7, 'e'.code.toByte(), 'x'.code.toByte(), 'a'.code.toByte(), 'm'.code.toByte(),
            'p'.code.toByte(), 'l'.code.toByte(), 'e'.code.toByte(),
            3, 'c'.code.toByte(), 'o'.code.toByte(), 'm'.code.toByte(),
            0, 0x00, 0x01, 0x00, 0x01,
        )
        assertContentEquals(expected, serializeDnsQuery("example.com", 1, 0x1234))
    }

    @Test
    fun trailingDotAndSurroundingSpaceAreIgnored() {
        assertContentEquals(
            serializeDnsQuery("example.com", 28, 0xABCD),
            serializeDnsQuery("  example.com.  ", 28, 0xABCD),
        )
    }

    @Test
    fun nonAsciiLabelBytesBecomeQuestionMarks() {
        val query = serializeDnsQuery("é.com", 1, 1)
        assertContentEquals(byteArrayOf(1, '?'.code.toByte(), 3, 'c'.code.toByte(), 'o'.code.toByte(), 'm'.code.toByte(), 0), query.copyOfRange(12, 19))
    }

    @Test
    fun labelLongerThan63IsRejected() {
        assertFailsWith<IllegalArgumentException> { serializeDnsQuery("a".repeat(64) + ".com", 1, 1) }
    }
}
