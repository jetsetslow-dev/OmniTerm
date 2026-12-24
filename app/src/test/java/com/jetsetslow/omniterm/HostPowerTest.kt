package com.jetsetslow.omniterm

import com.jetsetslow.omniterm.data.HostPowerOutcome
import com.jetsetslow.omniterm.data.ShutDownHosts
import com.jetsetslow.omniterm.data.SudoFailure
import com.jetsetslow.omniterm.data.hostPowerOutcome
import com.jetsetslow.omniterm.data.sudoFailure
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What a power command's result means, and how long a host counts as shut down from this app. */
class HostPowerTest {
    @Test
    fun onlyACommandTheHostTookCountsAsAccepted() {
        assertEquals(HostPowerOutcome.Accepted, hostPowerOutcome(""))
        assertEquals(HostPowerOutcome.Accepted, hostPowerOutcome("Shutdown NOW!"))
        assertEquals(
            HostPowerOutcome.Refused("sudo: 1 incorrect password attempt\npoweroff: Operation not permitted"),
            hostPowerOutcome("SSH Error: command failed (1): sudo: 1 incorrect password attempt\npoweroff: Operation not permitted\n"),
        )
        assertEquals("127 is a missing command, not a signal", HostPowerOutcome.Refused(""), hostPowerOutcome("SSH Error: command failed (127): Command exited with status 127"))
    }

    @Test
    fun aConnectionThatClosesOnTheWayDownIsNeitherAFailureNorProof() {
        for (result in listOf(
            "SSH Error: connection lost before the command finished",
            "SSH Error: command timed out",
            "SSH Error: command failed (-1): Command exited with status -1",
            "SSH Error: command failed (143): Terminated",
            "SSH Error: session is down",
            "SSH Error: java.net.SocketException: Connection reset",
        )) assertEquals(result, HostPowerOutcome.Unconfirmed, hostPowerOutcome(result))
    }

    @Test
    fun aHostThatWasNeverReachedIsSaidNotToHaveBeenAsked() {
        for (result in listOf(
            "SSH Error: Auth fail",
            "SSH Error: java.net.ConnectException: Connection refused",
            "SSH Error: timeout: socket is not established",
            "SSH Error: java.net.UnknownHostException: nas.invalid",
        )) assertEquals(result, HostPowerOutcome.NotSent(result), hostPowerOutcome(result))
    }

    @Test
    fun sudosReasonIsReadFromItsOutput() {
        assertEquals(SudoFailure.PasswordNeeded, sudoFailure("sudo: a password is required"))
        assertEquals(SudoFailure.PasswordNeeded, sudoFailure("sudo: interactive authentication is required"))
        assertEquals(
            "a wrong password is that, though sudo then asks for one again",
            SudoFailure.WrongPassword,
            sudoFailure("Sorry, try again.\nsudo: no password was provided\nsudo: 1 incorrect password attempt"),
        )
        assertEquals(SudoFailure.WrongPassword, sudoFailure("sudo: Authentication failed, try again.\nsudo: 1 incorrect authentication attempt"))
        assertEquals(SudoFailure.NotAllowed, sudoFailure("ops is not in the sudoers file."))
        assertEquals(SudoFailure.NotAllowed, sudoFailure("Sorry, user ops is not allowed to execute '/usr/sbin/poweroff' as root on nas."))
        assertNull("systemd's refusal is not sudo's", sudoFailure("Call to PowerOff failed: Interactive authentication required."))
        assertNull(sudoFailure("sh: sudo: not found"))
    }

    @Test
    fun aHostShutDownHereCountsAsSuchUntilItHasBeenBack() = runBlocking {
        val hosts = stored()
        assertFalse(hosts.checked(1, online = false, now = 0))
        hosts.add(1, now = 1_000)
        assertTrue("still stopping its services", hosts.checked(1, online = true, now = 31_000))
        assertTrue(hosts.checked(1, online = false, now = 61_000))
        assertTrue("off for days", hosts.checked(1, online = false, now = 900_000_000))
        assertFalse("another host is not covered", hosts.checked(2, online = false, now = 61_000))
        assertFalse("back on", hosts.checked(1, online = true, now = 900_100_000))
        assertFalse("and offline again by itself", hosts.checked(1, online = false, now = 900_200_000))
    }

    @Test
    fun aHostStillUpLongAfterTheCommandWasNotShutDown() = runBlocking {
        val hosts = stored()
        hosts.add(1, now = 0)
        assertFalse(hosts.checked(1, online = true, now = ShutDownHosts.STILL_GOING_DOWN_MS + 1))
        assertFalse(hosts.contains(1))
    }

    @Test
    fun aRestartOfTheAppKeepsTheMark() = runBlocking {
        stored().apply { add(1, now = 5); add(2, now = 6); checked(1, online = false, now = 7); remove(2) }
        val afterRestart = stored()
        assertTrue(afterRestart.contains(1))
        assertFalse(afterRestart.contains(2))
        assertFalse("seen offline before the restart, so this is its return", afterRestart.checked(1, online = true, now = 8))
    }

    private var setting: String? = null
    private fun stored() = ShutDownHosts(read = { setting }, write = { setting = it })
}
