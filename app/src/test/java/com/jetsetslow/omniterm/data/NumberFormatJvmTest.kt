package com.jetsetslow.omniterm.data

import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Test

class NumberFormatJvmTest {
    @Test
    fun decimalMatchesJavaStringFormatOverGeneratedValues() {
        var count = 0
        for (i in 0..20000) {
            val value = i / 1000.0
            val expected = String.format(Locale.US, "%.2f", value)
            val actual = formatUsDecimal(value, 2)
            assertEquals("value=$value", expected, actual)
            count++
        }
        var v = -10000
        while (v <= 10000) {
            val value = v / 100.0
            val expected = String.format(Locale.US, "%.3f", value)
            val actual = formatUsDecimal(value, 3)
            assertEquals("value=$value", expected, actual)
            v++
            count++
        }
        assertEquals(true, count >= 20000)
    }
}
