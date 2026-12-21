package com.jetsetslow.omniterm

import com.jetsetslow.omniterm.ui.uptimeLine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The dashboard's 24 h uptime line for one host. */
class FleetUptimeLineTest {
    @Test
    fun aHostBootedLessThanAnHourAgoStillHasData() {
        // Twenty minutes up: the floored hour count is 0, but the metrics are there.
        assertEquals("24H UPTIME · booted 20m ago", uptimeLine(online = true, uptimeSeconds = 1_200L))
    }

    @Test
    fun theLineNamesTheBootOrTheWholeDay() {
        assertEquals("24H UPTIME · booted 3h ago", uptimeLine(online = true, uptimeSeconds = 3 * 3_600L))
        assertEquals("24H UPTIME · up >24h", uptimeLine(online = true, uptimeSeconds = 25 * 3_600L))
    }

    @Test
    fun noMetricsOrAnOfflineHostIsNoData() {
        assertNull(uptimeLine(online = true, uptimeSeconds = null))
        assertNull(uptimeLine(online = false, uptimeSeconds = 1_200L))
    }
}
