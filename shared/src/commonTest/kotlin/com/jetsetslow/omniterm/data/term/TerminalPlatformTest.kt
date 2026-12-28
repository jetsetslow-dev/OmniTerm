package com.jetsetslow.omniterm.data.term

import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.test.assertContentEquals

class TerminalPlatformTest {
    @Test
    fun codePointsHandlesPairsLoneSurrogateAndEmpty() {
        assertContentEquals(intArrayOf(), codePoints(""))
        assertContentEquals(intArrayOf(0x1F600), codePoints("\uD83D\uDE00"))
        assertContentEquals(intArrayOf(0xD800, 'a'.code), codePoints("\uD800a"))
        assertContentEquals(intArrayOf('A'.code, 0x1F4A9, 'Z'.code), codePoints("A\uD83D\uDCA9Z"))
    }
}
