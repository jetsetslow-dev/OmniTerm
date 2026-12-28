package com.jetsetslow.omniterm.data

import kotlin.math.abs

actual fun formatUsDecimal(value: Double, decimals: Int): String {
    val negative = value < 0.0 || (value.toRawBits() and (1L shl 63)) != 0L
    val absValue = abs(value)
    val expanded = expandPlain(absValue)
    val rounded = roundHalfUp(expanded, decimals)
    return if (negative) "-$rounded" else rounded
}

actual fun formatUsGroupedWhole(value: Long): String {
    val negative = value < 0
    val digits = if (negative) {
        if (value == Long.MIN_VALUE) "9223372036854775808" else (-value).toString()
    } else {
        value.toString()
    }
    val grouped = buildString {
        digits.forEachIndexed { index, c ->
            if (index > 0 && (digits.length - index) % 3 == 0) append(',')
            append(c)
        }
    }
    return if (negative) "-$grouped" else grouped
}

private fun expandPlain(value: Double): String {
    val raw = value.toString()
    val eIndex = raw.indexOf('E').let { if (it >= 0) it else raw.indexOf('e') }
    if (eIndex < 0) return raw.trimStart('+')
    val mantissa = raw.substring(0, eIndex)
    val exp = raw.substring(eIndex + 1).toInt()
    val sign = mantissa.startsWith('-')
    val mant = mantissa.removePrefix("-").removePrefix("+")
    val dot = mant.indexOf('.')
    val digits = mant.replace(".", "")
    val dotPos = if (dot >= 0) dot else digits.length
    val newDot = dotPos + exp
    val body = if (newDot <= 0) {
        "0." + "0".repeat(-newDot) + digits
    } else if (newDot >= digits.length) {
        digits + "0".repeat(newDot - digits.length)
    } else {
        digits.substring(0, newDot) + "." + digits.substring(newDot)
    }
    return if (sign) "-$body" else body
}

private fun roundHalfUp(plain: String, decimals: Int): String {
    val s = plain.removePrefix("-")
    val dot = s.indexOf('.')
    val intPart = if (dot >= 0) s.substring(0, dot) else s
    val fracPart = if (dot >= 0) s.substring(dot + 1) else ""
    if (decimals == 0) {
        val roundUp = fracPart.firstOrNull()?.let { it >= '5' } ?: false
        val roundedInt = if (roundUp) addOne(intPart) else intPart.ifEmpty { "0" }
        return roundedInt
    }
    val padded = fracPart + "0".repeat((decimals + 1 - fracPart.length).coerceAtLeast(0))
    val kept = padded.substring(0, decimals)
    val next = padded[decimals]
    val roundUp = next >= '5'
    return if (roundUp) {
        val combined = intPart + kept
        val bumped = addOne(combined)
        val split = bumped.length - decimals
        val outInt = if (split > 0) bumped.substring(0, split) else "0"
        val outFrac = if (split >= 0) bumped.substring(split.coerceAtLeast(0)) else "0".repeat(decimals)
        val fixedFrac = outFrac.padStart(decimals, '0')
        outInt + "." + fixedFrac
    } else {
        intPart.ifEmpty { "0" } + "." + kept
    }
}

private fun addOne(digits: String): String {
    val chars = digits.toCharArray()
    var i = chars.lastIndex
    while (i >= 0) {
        if (chars[i] == '9') {
            chars[i] = '0'
            i--
        } else {
            chars[i] = chars[i] + 1
            return chars.concatToString()
        }
    }
    return "1" + chars.concatToString()
}
