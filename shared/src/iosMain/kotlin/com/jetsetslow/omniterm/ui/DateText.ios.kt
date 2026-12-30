package com.jetsetslow.omniterm.ui

import platform.Foundation.NSDate
import platform.Foundation.NSDateFormatter
import platform.Foundation.NSDateFormatterMediumStyle
import platform.Foundation.NSDateFormatterShortStyle
import platform.Foundation.NSNumber
import platform.Foundation.NSNumberFormatter
import platform.Foundation.NSNumberFormatterDecimalStyle
import platform.Foundation.NSNumberFormatterRoundHalfUp
import platform.Foundation.dateWithTimeIntervalSince1970

actual fun formatDateTime(timeMs: Long): String = text(timeMs) {
    dateStyle = NSDateFormatterMediumStyle
    timeStyle = NSDateFormatterShortStyle
}

actual fun formatShortDateTime(timeMs: Long): String = text(timeMs) { dateFormat = "MMM d, HH:mm" }

actual fun formatNumericDateTime(timeMs: Long): String = text(timeMs) {
    dateStyle = NSDateFormatterShortStyle
    timeStyle = NSDateFormatterShortStyle
}

actual fun formatTimeOfDay(timeMs: Long): String = text(timeMs) { timeStyle = NSDateFormatterShortStyle }

// Both lists start with Sunday.
actual fun weekdayName(day: Int, short: Boolean): String {
    val names = NSDateFormatter().run { if (short) shortWeekdaySymbols else weekdaySymbols }
    return names[day.coerceIn(1, 7) % 7] as String
}

actual fun formatLocalDecimal(value: Double, decimals: Int): String = NSNumberFormatter().run {
    numberStyle = NSNumberFormatterDecimalStyle
    usesGroupingSeparator = false
    minimumFractionDigits = decimals.toULong()
    maximumFractionDigits = decimals.toULong()
    roundingMode = NSNumberFormatterRoundHalfUp
    stringFromNumber(NSNumber(double = value)).orEmpty()
}

private fun text(timeMs: Long, style: NSDateFormatter.() -> Unit): String =
    NSDateFormatter().apply(style).stringFromDate(NSDate.dateWithTimeIntervalSince1970(timeMs / 1000.0))
