package com.jetsetslow.omniterm

import com.jetsetslow.omniterm.data.EndpointChecks
import com.jetsetslow.omniterm.data.PingTally
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EndpointChecksHelpersTest {
    @Test
    fun onlyReplyTimeMetricsAreTimed() {
        for (metric in listOf(EndpointChecks.URL_CHECK, EndpointChecks.PING, EndpointChecks.TCP_PORT, EndpointChecks.DNS_CHECK)) {
            assertTrue(metric, EndpointChecks.isTimed(metric))
        }
        assertFalse(EndpointChecks.isTimed(EndpointChecks.TLS_EXPIRY))
        assertFalse(EndpointChecks.isTimed("CPU"))
    }

    @Test
    fun pingSummariesIncludeTheProblemAndMultiPingLossExactly() {
        assertEquals(
            "0.4 ms",
            EndpointChecks.pingSummary(
                EndpointChecks.PingSeen(0.44f, null, PingTally(count = 1, answered = 1, received = 1)),
            ),
        )
        assertEquals(
            "no reply: timed out",
            EndpointChecks.pingSummary(
                EndpointChecks.PingSeen(EndpointChecks.URL_NO_RESPONSE, "timed out", PingTally(count = 1)),
            ),
        )
        assertEquals(
            "12 ms average, 25% lost (3 of 4 replied)",
            EndpointChecks.pingSummary(
                EndpointChecks.PingSeen(12.2f, null, PingTally(count = 4, answered = 4, received = 3)),
            ),
        )
        assertEquals(
            "no reply: timed out, 100% lost (0 of 3 replied)",
            EndpointChecks.pingSummary(
                EndpointChecks.PingSeen(
                    EndpointChecks.URL_NO_RESPONSE,
                    "timed out",
                    PingTally(count = 3, answered = 3),
                ),
            ),
        )
    }
}
