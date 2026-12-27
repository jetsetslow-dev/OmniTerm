package com.jetsetslow.omniterm

import com.jetsetslow.omniterm.data.CredentialProfileEntity
import com.jetsetslow.omniterm.data.ProxmoxServerEntity
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.data.SnmpDeviceEntity
import com.jetsetslow.omniterm.ui.HostDisplay
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/**
 * Guards the "Hide sensitive info" contract. Screens must render addresses through [HostDisplay];
 * rendering a raw `.host`/`.address` bypasses the toggle and leaks an IP on a shared screen. Four
 * such leaks shipped in #47 (backup host list, duplicate-host dialog, trusted host-key list and its
 * remove-confirm dialog), so these assertions pin the masking primitives those call sites now use.
 */
class HostDisplayMaskingTest {

    private val server = ServerEntity(
        id = 1,
        name = "prod-web",
        host = "192.168.1.50",
        username = "root",
    )

    @After
    fun reset() {
        HostDisplay.hideSensitiveInfo = false
    }

    @Test
    fun addressesAreVisibleWhenHidingIsOff() {
        HostDisplay.hideSensitiveInfo = false
        assertEquals("192.168.1.50", HostDisplay.host(server))
        assertEquals("root@192.168.1.50", HostDisplay.userAtHost(server, emptyList()))
        assertEquals("10.0.0.9", HostDisplay.sensitive("10.0.0.9"))
    }

    @Test
    fun serverAddressesFallBackToTheUserGivenName() {
        HostDisplay.hideSensitiveInfo = true
        assertEquals("prod-web", HostDisplay.host(server))
        assertEquals("root@prod-web", HostDisplay.userAtHost(server, emptyList()))
    }

    /**
     * The displayed user is the login user ([com.jetsetslow.omniterm.data.HostCredentials.loginName]):
     * a profile host's profile user, never its stale stored username; a missing or mismatched
     * profile (or no profile auth) falls back to the stored username.
     */
    @Test
    fun userAtHostShowsTheLoginUser() {
        val profile = CredentialProfileEntity(
            id = 7,
            profileName = "fixture-profile",
            username = "profile-user",
            authType = "password",
        )
        val otherProfile = profile.copy(id = 8, username = "other-user")
        val profileServer = server.copy(authType = "profile", authProfileId = 7, username = "stored-user")
        // (server, profiles handed to the display, hide-sensitive, expected)
        val cases = listOf(
            Quad(server, emptyList(), false, "root@192.168.1.50"),
            Quad(server, listOf(profile), false, "root@192.168.1.50"),
            Quad(profileServer, listOf(profile), false, "profile-user@192.168.1.50"),
            Quad(profileServer.copy(authProfileId = 99), listOf(profile), false, "stored-user@192.168.1.50"),
            Quad(profileServer, emptyList(), false, "stored-user@192.168.1.50"),
            Quad(profileServer, listOf(otherProfile), false, "stored-user@192.168.1.50"),
            Quad(profileServer, listOf(profile), true, "profile-user@prod-web"),
        )
        for ((srv, givenProfiles, hide, expected) in cases) {
            HostDisplay.hideSensitiveInfo = hide
            assertEquals(expected, HostDisplay.userAtHost(srv, givenProfiles))
        }
    }

    private data class Quad(
        val srv: ServerEntity,
        val profiles: List<CredentialProfileEntity>,
        val hide: Boolean,
        val expected: String,
    )

    /** The duplicate-host dialog interpolates both of these; neither may reveal the address. */
    @Test
    fun duplicateHostDialogTextLeaksNothing() {
        HostDisplay.hideSensitiveInfo = true
        val rendered = "Host ${HostDisplay.name(server)} already uses ${HostDisplay.host(server)}."
        assertFalse("Raw address leaked: $rendered", rendered.contains("192.168.1.50"))
    }

    /**
     * Trusted host keys and backup host rows have no name to substitute in address position (a
     * KnownHost carries only host/keyType/fingerprint), so they mask outright instead.
     */
    @Test
    fun valuesWithoutANameAreMaskedOutright() {
        HostDisplay.hideSensitiveInfo = true
        assertEquals("•••", HostDisplay.sensitive("192.168.1.50"))
        assertFalse(HostDisplay.sensitive("192.168.1.50").contains("192.168"))
    }

    /** A server saved without a name must still never fall back to showing its address. */
    @Test
    fun blankNamesDoNotFallBackToTheAddress() {
        HostDisplay.hideSensitiveInfo = true
        val unnamed = server.copy(name = "")
        assertFalse(HostDisplay.host(unnamed).contains("192.168.1.50"))
        assertFalse(HostDisplay.name(unnamed).contains("192.168.1.50"))
    }

    /** The port between two colons was taken for an IPv6 address, and the name put in its place too. */
    @Test
    fun aHiddenProblemKeepsItsPortTimesAndPunctuation() {
        HostDisplay.hideSensitiveInfo = true
        val byAddress = ProxmoxServerEntity(name = "Rack", host = "192.0.2.4")
        listOf(
            "Could not reach 192.0.2.4:8006: Failed to connect to /192.0.2.4:8006" to "Could not reach Rack:8006: Failed to connect to Rack:8006",
            "Failed to connect to /192.0.2.40:8006" to "Failed to connect to Rack:8006",
            "to 2001:db8::4: timeout" to "to Rack: timeout",
            "to 2001:db8:0:0:0:0:0:4: timeout" to "to Rack: timeout",
            "to ::ffff:192.0.2.4 (port 8006)" to "to Rack (port 8006)",
            "to [::1]:8006" to "to Rack:8006",
            "at 12:30:45: timeout" to "at 12:30:45: timeout",
        ).forEach { (text, shown) -> assertEquals(shown, HostDisplay.problem(byAddress, text)) }
    }

    @Test
    fun aChangedAddressIsNamedOnlyWhileNothingIsHidden() {
        assertEquals("Host address changed from a:22 to b:22.", HostDisplay.addressChanged("a:22", "b:22"))
        HostDisplay.hideSensitiveInfo = true
        assertEquals("Host address changed.", HostDisplay.addressChanged("a:22", "b:22"))
    }

    @Test
    fun aDeviceProblemNamesNoAddressWhileHidden() {
        val proxmox = ProxmoxServerEntity(name = "Rack \$1", host = "pve.lan.example")
        val snmp = SnmpDeviceEntity(name = "Core switch", host = "switch.lan.example")
        val v4 = "Failed to connect to pve.lan.example/192.0.2.4:8006"
        val v6 = "Failed to connect to pve.lan.example/[2001:db8::4]:8006"
        assertEquals("shown as it is while nothing is hidden", v4, HostDisplay.problem(proxmox, v4))

        HostDisplay.hideSensitiveInfo = true
        listOf(v4, v6).forEach { text ->
            val shown = HostDisplay.problem(proxmox, text)
            listOf("pve.lan", "192.0.2.4", "2001").forEach { assertFalse("$it in: $shown", shown.contains(it)) }
            assertEquals("the reason and port stay", true, shown.startsWith("Failed to connect to Rack \$1") && shown.endsWith(":8006"))
        }
        assertEquals("Failed to connect to Rack \$1:8006", HostDisplay.problem(proxmox, v4))
        assertEquals("Failed to connect to Rack \$1:8006", HostDisplay.problem(proxmox, v6))
        assertEquals("Core switch could not be resolved", HostDisplay.problem(snmp, "switch.lan.example could not be resolved"))
    }
}
