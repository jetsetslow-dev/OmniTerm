package com.jetsetslow.omniterm.data.tunnel

import com.google.common.truth.Truth.assertThat
import com.jetsetslow.omniterm.data.TunnelKinds
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.IOException

/** What each tunnel kind carries, and where a host is dialled inside it: the one rule every caller asks. */
class TunnelRulesTest {
    private val access = TunnelKinds.CLOUDFLARE_ACCESS

    @Test
    fun onlyAccessIsSshOnlyAndEveryKindCarriesSsh() {
        assertThat(TunnelRules.sshOnly(access)).isTrue()
        for (kind in listOf(TunnelKinds.WIREGUARD, TunnelKinds.TAILSCALE, TunnelKinds.NEBULA, null)) {
            assertThat(TunnelRules.sshOnly(kind)).isFalse()
            assertThat(TunnelRules.carries(kind, TunnelUse.OTHER)).isTrue()
        }
        assertThat(TunnelRules.carries(access, TunnelUse.SSH)).isTrue()
        assertThat(TunnelRules.carries(access, TunnelUse.OTHER)).isFalse()
    }

    @Test
    fun theRefusalNamesTheTunnelAndWhatCannotGoThroughIt() {
        assertThat(TunnelRules.cannotCarry(TunnelKinds.WIREGUARD, TunnelUse.OTHER, "Home", "Proxmox VE")).isNull()
        assertThat(TunnelRules.cannotCarry(access, TunnelUse.SSH, "Edge", "an SFTP share")).isNull()
        assertThat(TunnelRules.cannotCarry(access, TunnelUse.OTHER, "Edge", "Proxmox VE")).isEqualTo(
            "\"Edge\" is a Cloudflare Access tunnel: it carries SSH only, so Proxmox VE cannot go through it. Pick another tunnel, or None (direct).",
        )
    }

    private val several = listOf("ssh.example.com", "nas.example.com")
    private fun dial(dialled: String, own: String, through: String, hosts: List<String> = several, kind: String = access) =
        TunnelRules.dialHost(kind, dialled, own, through, hosts, "Edge")

    @Test
    fun otherKindsDialTheTunnelAddressForTheHostsOwnNameOnly() {
        val wg = TunnelKinds.WIREGUARD
        assertThat(dial("NAS.lan", "nas.lan", " 100.64.0.7 ", emptyList(), wg)).isEqualTo("100.64.0.7")
        assertThat(dial("nas.lan", "nas.lan", "", emptyList(), wg)).isEqualTo("nas.lan")
        assertThat(dial("bastion.example", "nas.lan", "100.64.0.7", emptyList(), wg)).isEqualTo("bastion.example")
    }

    @Test
    fun anAccessHostIsDialledAtAHostnameOfTheTunnel() {
        assertThat(dial("nas.lan", "nas.lan", " NAS.Example.com ")).isEqualTo("nas.example.com")
        assertThat(dial("NAS.example.com", "nas.example.com", "")).isEqualTo("nas.example.com")
        // The only hostname there is needs no choosing.
        assertThat(dial("nas.lan", "nas.lan", "", listOf("ssh.example.com"))).isEqualTo("ssh.example.com")
        val unchosen = assertThrows(IOException::class.java) { dial("nas.lan", "nas.lan", " ") }
        assertThat(unchosen.message).contains("choose which one it uses")
    }

    // The token's destinations are the tunnel's alone: a typo or an imported host adds none.
    @Test
    fun anAccessTokenNeverGoesToAHostnameTheTunnelDoesNotList() {
        for (hosts in listOf(several, listOf("ssh.example.com"), emptyList())) {
            for (wrong in listOf("evil.example.org", "ssh.exmaple.com", "a.ssh.example.com", "ssh.example.com.evil.example", "nas.lan")) {
                val e = assertThrows(IOException::class.java) { dial("nas.lan", "nas.lan", wrong, hosts) }
                assertThat(e.message).contains("\"$wrong\" is not one of the Access hostnames of tunnel \"Edge\"")
            }
        }
        assertThrows(IOException::class.java) { dial("nas.lan", "nas.lan", "", emptyList()) }
    }

    @Test
    fun aJumpHostGoesThroughAccessOnlyWhenItIsOneOfItsHostnames() {
        assertThat(dial("SSH.example.com", "10.0.0.5", "")).isEqualTo("ssh.example.com")
        val e = assertThrows(TunnelCannotCarry::class.java) { dial("bastion.example.com", "nas.lan", "nas.example.com") }
        assertThat(e.message).contains("jump host \"bastion.example.com\" is not one of them")
    }

    @Test
    fun addHostOffersTheFirstHostnameNoHostUses() {
        assertThat(TunnelRules.nextAccessHost(several, emptyList())).isEqualTo("ssh.example.com")
        assertThat(TunnelRules.nextAccessHost(several, listOf("ssh.example.com"))).isEqualTo("nas.example.com")
        assertThat(TunnelRules.nextAccessHost(several, several)).isEqualTo("ssh.example.com")
        assertThat(TunnelRules.nextAccessHost(emptyList(), emptyList())).isEqualTo("")
    }

    @Test
    fun editingTheHostnamesKeepsEachHostOnTheApplicationItUses() {
        val one = listOf("ssh.example.com")
        fun rehomed(before: List<String>, after: List<String>, through: String, renames: Map<String, String> = emptyMap(), own: String = "nas.lan") =
            TunnelRules.rehomed(before, after, renames, own, through)
        assertThat(rehomed(one, one, "")).isNull()
        // A second hostname: the host that named none stays on the first.
        assertThat(rehomed(one, several, "")).isEqualTo("ssh.example.com")
        assertThat(rehomed(one, several, "", own = "ssh.example.com")).isNull()
        // A retyped one: its hosts follow.
        assertThat(rehomed(several, listOf("ssh.example.com", "files.example.com"), "nas.example.com", mapOf("nas.example.com" to "files.example.com")))
            .isEqualTo("files.example.com")
        assertThat(rehomed(one, listOf("new.example.com"), "", mapOf("ssh.example.com" to "new.example.com"))).isNull()
        // Order alone changes nothing.
        assertThat(rehomed(several, several.reversed(), "nas.example.com", mapOf("ssh.example.com" to "nas.example.com", "nas.example.com" to "ssh.example.com"))).isNull()
        assertThat(assertThrows(AccessHostInUse::class.java) { rehomed(several, one, "nas.example.com") }.hostname).isEqualTo("nas.example.com")
        // What could not connect before is left for the user to fix.
        assertThat(rehomed(several, one, "typo.example.com")).isNull()
    }
}
