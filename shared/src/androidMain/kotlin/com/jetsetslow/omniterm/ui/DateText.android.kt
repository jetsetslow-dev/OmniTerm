package com.jetsetslow.omniterm.ui

import java.text.DateFormat
import java.text.DateFormatSymbols
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

actual fun formatDateTime(timeMs: Long): String =
    DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(timeMs))

actual fun formatShortDateTime(timeMs: Long): String =
    SimpleDateFormat("MMM d, HH:mm", Locale.getDefault()).format(Date(timeMs))

actual fun formatNumericDateTime(timeMs: Long): String =
    DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(timeMs))

actual fun formatTimeOfDay(timeMs: Long): String = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(timeMs))

// DateFormatSymbols counts from Sunday, 1.
actual fun weekdayName(day: Int, short: Boolean): String {
    val symbols = DateFormatSymbols.getInstance(Locale.getDefault())
    return (if (short) symbols.shortWeekdays else symbols.weekdays)[day.coerceIn(1, 7) % 7 + 1]
}

actual fun formatLocalDecimal(value: Double, decimals: Int): String =
    String.format(Locale.getDefault(), "%.${decimals}f", value)
