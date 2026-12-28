package com.jetsetslow.omniterm.data

import java.util.Locale

actual fun formatUsDecimal(value: Double, decimals: Int): String =
    String.format(Locale.US, "%.${decimals}f", value)

actual fun formatUsGroupedWhole(value: Long): String =
    "%,d".format(Locale.US, value)
