package com.jetsetslow.omniterm.ui

/** [timeMs] as a date and time in the user's own order: "Dec 30, 2026, 2:05 AM". */
expect fun formatDateTime(timeMs: Long): String

/** [timeMs] as "Dec 30, 02:05". */
expect fun formatShortDateTime(timeMs: Long): String

/** [timeMs] as "12/30/26, 2:05 AM", in the user's own order. */
expect fun formatNumericDateTime(timeMs: Long): String

/** [timeMs]'s time of day: "2:05 AM". */
expect fun formatTimeOfDay(timeMs: Long): String

/** Day [day], 1 Monday to 7 Sunday, in the phone's language: "Monday", or "Mon" when [short]. */
expect fun weekdayName(day: Int, short: Boolean): String

/** [value] with [decimals] decimals and the phone's own decimal sign. */
expect fun formatLocalDecimal(value: Double, decimals: Int): String
