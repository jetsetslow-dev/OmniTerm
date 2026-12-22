package com.jetsetslow.omniterm

import com.jetsetslow.omniterm.data.Automation
import com.jetsetslow.omniterm.data.RunNotify
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AutomationHelpersTest {
    @Test
    fun notificationPoliciesControlProgressAndKeptResults() {
        assertFalse(RunNotify.showsProgress(RunNotify.OFF))
        assertTrue(RunNotify.showsProgress(RunNotify.FAILURES))
        assertTrue(RunNotify.showsProgress(RunNotify.ALWAYS))
        assertTrue(RunNotify.showsProgress("unknown"))

        assertFalse(RunNotify.keepsResult(RunNotify.OFF, succeeded = false))
        assertFalse(RunNotify.keepsResult(RunNotify.OFF, succeeded = true))
        assertTrue(RunNotify.keepsResult(RunNotify.FAILURES, succeeded = false))
        assertFalse(RunNotify.keepsResult(RunNotify.FAILURES, succeeded = true))
        assertTrue(RunNotify.keepsResult(RunNotify.ALWAYS, succeeded = false))
        assertTrue(RunNotify.keepsResult(RunNotify.ALWAYS, succeeded = true))
        assertTrue(RunNotify.keepsResult("unknown", succeeded = false))
        assertFalse(RunNotify.keepsResult("unknown", succeeded = true))
    }

    @Test
    fun runKeysHaveTheAutomationPrefixAndDistinctUuids() {
        val first = Automation.newRunKey()
        val second = Automation.newRunKey()

        assertTrue(first.startsWith("automation-"))
        val uuid = first.removePrefix("automation-")
        assertEquals(uuid, UUID.fromString(uuid).toString())
        assertNotEquals(first, second)
    }

    @Test
    fun useDetailsNameSuccessfulHostsFailuresRefusalsAndKeepTheCharacterLimit() {
        assertEquals(
            "nas, pi",
            Automation.RunResult(
                listOf(
                    Automation.HostResult(1, "nas", 0, "fine"),
                    Automation.HostResult(2, "pi", 0, "fine"),
                ),
            ).useDetail(),
        )
        assertEquals(
            "pi: Exited with status 3.",
            Automation.RunResult(
                listOf(Automation.HostResult(2, "pi", 3, "", "Exited with status 3.")),
            ).useDetail(),
        )
        assertEquals("Automation is off", Automation.RunResult(emptyList(), "Automation is off").useDetail())
        assertEquals(
            "x".repeat(Automation.USE_DETAIL_CHARS),
            Automation.RunResult(emptyList(), "x".repeat(Automation.USE_DETAIL_CHARS + 1)).useDetail(),
        )
    }
}
