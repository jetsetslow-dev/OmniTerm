package com.jetsetslow.omniterm.data.term

import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.test.assertFalse
import kotlin.test.assertContentEquals

class TerminalPlatformTest {
    @Test
    fun codePointsHandlesPairsLoneSurrogateAndEmpty() {
        assertContentEquals(intArrayOf(), codePoints(""))
        assertContentEquals(intArrayOf(0x1F600), codePoints("\uD83D\uDE00"))
        assertContentEquals(intArrayOf(0xD800, 'a'.code), codePoints("\uD800a"))
        assertContentEquals(intArrayOf('A'.code, 0x1F4A9, 'Z'.code), codePoints("A\uD83D\uDCA9Z"))
    }

    @Test
    fun isCombiningMarkFixedRanges() {
        assertTrue(isCombiningMark(0x00AD))
        assertTrue(isCombiningMark(0x061C))
        assertTrue(isCombiningMark(0x1160))
        assertTrue(isCombiningMark(0x11FF))
        assertTrue(isCombiningMark(0x200B))
        assertTrue(isCombiningMark(0x200F))
        assertTrue(isCombiningMark(0x202A))
        assertTrue(isCombiningMark(0x202E))
        assertTrue(isCombiningMark(0x2060))
        assertTrue(isCombiningMark(0x206F))
        assertTrue(isCombiningMark(0xFEFF))
        assertTrue(isCombiningMark(0x200D))
        assertTrue(isCombiningMark(0x1F3FB))
        assertTrue(isCombiningMark(0x1F3FF))
        assertTrue(isCombiningMark(0xE0020))
        assertTrue(isCombiningMark(0xE007F))
        assertTrue(isCombiningMark(0xFE00))
        assertTrue(isCombiningMark(0xFE0F))
        assertTrue(isCombiningMark(0xE0100))
        assertTrue(isCombiningMark(0xE01EF))
        assertFalse(isCombiningMark('A'.code))
        assertFalse(isCombiningMark(0x20))
    }
}
