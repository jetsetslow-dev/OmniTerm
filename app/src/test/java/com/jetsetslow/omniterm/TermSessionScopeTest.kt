package com.jetsetslow.omniterm

import com.jetsetslow.omniterm.ui.DEVICE_LOCAL_SETTINGS
import com.jetsetslow.omniterm.ui.TermSessionScope
import com.jetsetslow.omniterm.ui.inTermScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/**
 * Term's session list shows every host's sessions by default, and the shown host's alone when the
 * user picks This host (owner, 2026-12-01).
 */
class TermSessionScopeTest {
    private data class Session(val name: String, val serverId: Int)

    private val onA = listOf(Session("a-1", HOST_A), Session("a-2", HOST_A))

    @Test
    fun allHostsIsTheDefaultSoAnotherHostsTermListsHostAsSessions() {
        val scope = TermSessionScope.fromSetting(null)
        assertEquals(TermSessionScope.All, scope)
        assertEquals(
            "host B, with no session of its own, lists host A's",
            listOf("a-1", "a-2"),
            onA.inTermScope(scope, HOST_B) { it.serverId }.map { it.name },
        )
    }

    @Test
    fun thisHostListsOnlyTheShownHostsSessions() {
        assertEquals(
            "host B has none, so it shows its connect card",
            emptyList<Session>(),
            onA.inTermScope(TermSessionScope.ThisHost, HOST_B) { it.serverId },
        )
        assertEquals(onA, onA.inTermScope(TermSessionScope.ThisHost, HOST_A) { it.serverId })
    }

    @Test
    fun theChoiceIsRememberedAsASettingABackupCarries() {
        assertEquals(TermSessionScope.ThisHost, TermSessionScope.fromSetting(TermSessionScope.ThisHost.settingValue))
        assertEquals(TermSessionScope.All, TermSessionScope.fromSetting("bogus"))
        assertFalse("term_session_scope" in DEVICE_LOCAL_SETTINGS)
    }

    private companion object {
        const val HOST_A = 1
        const val HOST_B = 2
    }
}
