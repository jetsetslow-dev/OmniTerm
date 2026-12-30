package com.jetsetslow.omniterm.data

import kotlin.time.Clock

/** The time now, as `System.currentTimeMillis()` gives it. */
fun wallClockMs(): Long = Clock.System.now().toEpochMilliseconds()
