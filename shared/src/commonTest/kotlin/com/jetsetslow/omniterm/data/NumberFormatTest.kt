package com.jetsetslow.omniterm.data

import kotlin.test.Test
import kotlin.test.assertEquals

class NumberFormatTest {
    @Test
    fun decimalFormatsHalfWayAndEdgeCases() {
        assertEquals("0.13", formatUsDecimal(0.125, 2))
        assertEquals("0.14", formatUsDecimal(0.135, 2))
        assertEquals("2.68", formatUsDecimal(2.675, 2))
        assertEquals("0.00", formatUsDecimal(0.0, 2))
        assertEquals("-0.00", formatUsDecimal(-0.001, 2))
        assertEquals("1000.00", formatUsDecimal(999.995, 2))
    }

    @Test
    fun decimalFormatsNegativeLargeAndSmall() {
        assertEquals("-1.50", formatUsDecimal(-1.5, 2))
        assertEquals("-123456789.10", formatUsDecimal(-123456789.1, 2))
        assertEquals("1000000000000000.00", formatUsDecimal(1e15, 2))
        assertEquals("0.00", formatUsDecimal(0.00001, 2))
    }

    @Test
    fun groupedWholeFormatsUsGrouping() {
        assertEquals("0", formatUsGroupedWhole(0))
        assertEquals("999", formatUsGroupedWhole(999))
        assertEquals("1,000", formatUsGroupedWhole(1_000))
        assertEquals("-1,234,567", formatUsGroupedWhole(-1_234_567))
        assertEquals("9,223,372,036,854,775,807", formatUsGroupedWhole(Long.MAX_VALUE))
    }
}
