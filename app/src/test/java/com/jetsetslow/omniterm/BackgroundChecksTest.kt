package com.jetsetslow.omniterm

import com.jetsetslow.omniterm.background.BackgroundChecks
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The background check's opt-in gate: off until the user turns it on after the warning. */
class BackgroundChecksTest {
    @Test
    fun offOnFreshInstallAndUpgrade() {
        // No stored row is both a fresh install and an upgrade from a version without the switch.
        assertFalse(BackgroundChecks.isEnabled(null))
        assertFalse(BackgroundChecks.isEnabled(""))
        assertFalse(BackgroundChecks.isEnabled("false"))
        assertTrue(BackgroundChecks.isEnabled("true"))
    }

    @Test
    fun enablingWithoutTheWarningLeavesItOff() {
        assertNull(BackgroundChecks.storedValue(enabled = true, warningConfirmed = false))
        assertEquals("true", BackgroundChecks.storedValue(enabled = true, warningConfirmed = true))
        assertEquals("false", BackgroundChecks.storedValue(enabled = false, warningConfirmed = false))
    }
}
