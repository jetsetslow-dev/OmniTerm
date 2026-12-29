package com.jetsetslow.omniterm

import com.jetsetslow.omniterm.data.AlertRuleEntity
import com.jetsetslow.omniterm.data.EndpointChecks
import com.jetsetslow.omniterm.data.PhoneEndpointChecks
import com.jetsetslow.omniterm.data.PingEvent
import com.jetsetslow.omniterm.data.PingTally
import com.jetsetslow.omniterm.data.SystemPingEngine
import com.jetsetslow.omniterm.data.TracerouteHop
import com.jetsetslow.omniterm.data.pingLine
import com.jetsetslow.omniterm.data.tracerouteHop
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * The phone's ping engine and the ping checks on it (owner, 2026-11-23, item 2): a count of
 * pings, each loss as it happens, loss in a check's line, and a stopped ping leaves nothing
 * running on the phone.
 */
class PingEngineTest {
    @get:Rule val tmp = TemporaryFolder()

    /** `-O` reports a lost request as it goes; the closing count accounts for the last ones. */
    @Test
    fun everyRequestEndsAsAReplyOrALoss() {
        val events = SystemPingEngine.parse(
            """
            PING nas (10.0.0.5) 56(84) bytes of data.
            64 bytes from 10.0.0.5: icmp_seq=1 ttl=64 time=0.42 ms
            no answer yet for icmp_seq=2
            From 10.0.0.1 icmp_seq=3 Destination Host Unreachable

            --- nas ping statistics ---
            4 packets transmitted, 1 received, +1 errors, 75% packet loss, time 3004ms
            """.trimIndent(),
        )
        assertEquals(
            listOf(
                PingEvent.Started("nas", "10.0.0.5"),
                PingEvent.Reply(1, "10.0.0.5", 0.42f, ttl = 64, bytes = 64),
                PingEvent.Lost(2),
                PingEvent.Lost(3, "Destination Host Unreachable from 10.0.0.1"),
                PingEvent.Lost(4),
            ),
            events,
        )
        val tally = events.fold(PingTally(4)) { t, e -> t.with(e) }
        assertEquals(4, tally.answered)
        assertEquals(1, tally.received)
        assertEquals(75, tally.lossPercent)
        assertEquals(
            listOf("PING nas (10.0.0.5)", "64 bytes from 10.0.0.5: icmp_seq=1 ttl=64 time=0.420 ms", "No reply for icmp_seq=2"),
            events.take(3).mapNotNull(::pingLine),
        )
    }

    @Test
    fun pingLineFormatsReplyTimes() {
        assertEquals("64 bytes from 10.0.0.5: icmp_seq=1 ttl=64 time=0.000 ms", pingLine(PingEvent.Reply(1, "10.0.0.5", 0f, ttl = 64, bytes = 64)))
        assertEquals("64 bytes from 10.0.0.5: icmp_seq=2 ttl=64 time=12.35 ms", pingLine(PingEvent.Reply(2, "10.0.0.5", 12.345f, ttl = 64, bytes = 64)))
        assertEquals("64 bytes from 10.0.0.5: icmp_seq=3 ttl=64 time=123.5 ms", pingLine(PingEvent.Reply(3, "10.0.0.5", 123.456f, ttl = 64, bytes = 64)))
    }

    @Test
    fun tracerouteHopFormatsLines() {
        assertEquals(TracerouteHop(" 1  10.0.0.1  26.4 ms", true), tracerouteHop(1, listOf(PingEvent.Reply(1, "10.0.0.1", 26.4f)), 0.0))
        assertEquals(TracerouteHop(" 2  10.0.0.1  ~15 ms", false), tracerouteHop(2, listOf(PingEvent.Expired(1, "10.0.0.1")), 15.0))
        assertEquals(TracerouteHop(" 3  *", false), tracerouteHop(3, emptyList(), 0.0))
    }

    /**
     * Until stopped (0): no `-c`, so it runs on. Stopping it while it waits for a reply ends the
     * process at once, and nothing is left running.
     */
    @Test
    fun aPingUntilStoppedStopsItsProcessWhenStopped() = runBlocking {
        assumeTrue("needs a POSIX shell", File("/bin/sh").canExecute())
        val pid = File(tmp.root, "pid")
        val args = File(tmp.root, "args")
        // Three replies, then a wait for the next that never comes.
        val waiting = File(tmp.root, "ping-waiting").apply {
            writeText(
                "#!/bin/sh\necho \"\$@\" > '$args'\necho \$\$ > '$pid'\necho 'PING nas (10.0.0.5) 56(84) bytes of data.'\n" +
                    "for i in 1 2 3; do echo \"64 bytes from 10.0.0.5: icmp_seq=\$i ttl=64 time=0.4 ms\"; done\nexec sleep 60\n",
            )
            setExecutable(true)
        }
        val started = System.nanoTime()
        val seen = SystemPingEngine(waiting.path).echo("nas", count = 0, timeoutMs = 3_000).take(4).toList()
        assertTrue("stopped at once, not when the wait ends", (System.nanoTime() - started) / 1_000_000 < 10_000)
        assertEquals(PingEvent.Started("nas", "10.0.0.5"), seen.first())
        assertEquals(listOf(1, 2, 3), seen.drop(1).map { (it as PingEvent.Reply).seq })
        assertEquals("no count, each loss as it goes", "-W 3 -O nas", args.readText().trim())

        val process = File("/proc/${pid.readText().trim()}")
        val deadline = System.currentTimeMillis() + 5_000
        while (process.exists() && System.currentTimeMillis() < deadline) Thread.sleep(50)
        assertFalse("the stopped ping is still running", process.exists())
    }

    /** A check sends its rule's count, shows the loss with more than one, and alerts on the average. */
    @Test
    fun aPingCheckSendsItsCountAndShowsTheLoss() {
        val engine = FakePingEngine(intervalMs = 1) { seq ->
            if (seq == 2) PingEvent.Lost(seq) else PingEvent.Reply(seq, "192.0.2.5", seq * 10f)
        }
        val rule = AlertRuleEntity(serverId = 1, metricName = EndpointChecks.PING, thresholdValue = 200f, severity = "WARNING", target = "192.0.2.5", pingCount = 3)
        val three = PhoneEndpointChecks.run(rule, "nas.lan", pings = engine)
        assertEquals(listOf("192.0.2.5" to 3), engine.asked)
        assertEquals("the average of the replies", 20f, three.value)
        assertEquals("20 ms average, 33% lost (2 of 3 replied)", three.summary)

        val one = PhoneEndpointChecks.run(rule.copy(pingCount = 1), "nas.lan", pings = engine)
        assertEquals("one ping, as before: no loss line", "10 ms", one.summary)

        val lost = PhoneEndpointChecks.run(rule.copy(pingCount = 2), "nas.lan", pings = FakePingEngine(intervalMs = 1) { PingEvent.Lost(it) })
        assertEquals(EndpointChecks.URL_NO_RESPONSE, lost.value)
        assertEquals("no reply, 100% lost (0 of 2 replied)", lost.summary)
    }

    /** A check runs by itself, so it never pings until stopped, nor more than ten times. */
    @Test
    fun aPingCheckRefusesACountItCannotUse() {
        val engine = FakePingEngine(intervalMs = 1)
        val rule = AlertRuleEntity(serverId = 1, metricName = EndpointChecks.PING, thresholdValue = 200f, severity = "WARNING", target = "192.0.2.5")
        val forever = PhoneEndpointChecks.run(rule.copy(pingCount = 0), "nas.lan", pings = engine)
        assertNull(forever.value)
        assertEquals("Not checked: A check runs by itself, so it cannot ping until stopped: pick 1 to 10.", forever.summary)
        val many = PhoneEndpointChecks.run(rule.copy(pingCount = 11), "nas.lan", pings = engine)
        assertNull(many.value)
        assertEquals("Not checked: Pick 1 to 10 pings.", many.summary)
        assertTrue("nothing was pinged", engine.asked.isEmpty())
        assertEquals("the default is today's one ping", 1, rule.pingCount)
        assertNull(EndpointChecks.pingCountProblem(10))
    }

    /** A ping that never ends (a hung name lookup) ends the check near its limit, as "timed out". */
    @Test
    fun aHungPingCheckEndsNearItsLimit() {
        val hung = FakePingEngine(intervalMs = 60_000)
        val started = System.nanoTime()
        val seen = PhoneEndpointChecks.ping("192.0.2.5", 500, count = 2, engine = hung)
        assertEquals(EndpointChecks.URL_NO_RESPONSE, seen.value)
        assertEquals("timed out", seen.problem)
        assertTrue("stopped near its limit", (System.nanoTime() - started) / 1_000_000 < 10_000)
        assertEquals("nothing left running", 0, hung.running.get())
    }
}
