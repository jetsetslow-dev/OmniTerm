package com.jetsetslow.omniterm.data

import kotlin.math.abs

/**
 * [value] with [decimals] decimals and a point, as `String.format(Locale.US, "%.2f", value)` writes
 * it on Android: a half is rounded up from the digits [value] prints with, so 2.675 gives "2.68".
 */
fun formatUsDecimal(value: Double, decimals: Int): String {
    if (!value.isFinite()) return value.toString()
    val text = abs(value).toString().lowercase()
    val mantissa = text.substringBefore('e')
    val whole = mantissa.substringBefore('.')
    val digits = whole + mantissa.substringAfter('.', "")
    // How many of the digits stay; below zero when the value is too small to show any.
    val stay = whole.length + text.substringAfter('e', "0").toInt() + decimals
    val cut = if (stay > 0) digits.take(stay).padEnd(stay, '0') else ""
    val rounded = (if (digits.getOrElse(stay) { '0' } >= '5') plusOne(cut) else cut).padStart(decimals + 1, '0')
    val sign = if (value < 0 || 1 / value < 0) "-" else ""
    return sign + if (decimals == 0) rounded else rounded.dropLast(decimals) + "." + rounded.takeLast(decimals)
}

/** [value] with a comma between each three digits: "1,234,567". */
fun formatUsGroupedWhole(value: Long): String {
    val digits = value.toString().removePrefix("-")
    return (if (value < 0) "-" else "") + digits.reversed().chunked(3).joinToString(",").reversed()
}

private fun plusOne(digits: String): String {
    val head = digits.trimEnd('9')
    val raised = if (head.isEmpty()) "1" else head.dropLast(1) + (head.last() + 1)
    return raised + "0".repeat(digits.length - head.length)
}
