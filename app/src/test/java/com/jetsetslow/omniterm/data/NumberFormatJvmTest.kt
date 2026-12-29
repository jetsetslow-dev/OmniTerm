package com.jetsetslow.omniterm.data

import java.util.Locale
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Test

/** The shared number formats write what `String.format` wrote before they replaced it. */
class NumberFormatJvmTest {
    @Test
    fun decimalsMatchStringFormat() {
        val random = Random(20261229)
        val values = (0..20_000).map { it / 1000.0 } +
            // Of every size a double has, not only everyday ones.
            List(20_000) { Double.fromBits(random.nextLong()) } +
            List(20_000) { random.nextDouble(-1e7, 1e7) } +
            listOf(0.0, -0.0, 0.005, -0.005, 0.5, 9.5, 99.995, Double.MIN_VALUE, Double.MAX_VALUE, Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY)
        for (value in values) for (decimals in 0..3) {
            assertEquals("$value, $decimals decimals", String.format(Locale.US, "%.${decimals}f", value), formatUsDecimal(value, decimals))
        }
    }

    @Test
    fun groupedWholesMatchStringFormat() {
        val random = Random(20261229)
        for (value in List(20_000) { random.nextLong() shr random.nextInt(64) } + listOf(0L, Long.MIN_VALUE, Long.MAX_VALUE)) {
            assertEquals(String.format(Locale.US, "%,d", value), formatUsGroupedWhole(value))
        }
    }
}
