package com.jetsetslow.omniterm.data

import com.jetsetslow.omniterm.ui.sshCommandFor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The jump host link rules: loops, a deleted jump host, which manual jumps the one-time migration
 * links, what a host keeps when its jump host goes, how a restore re-points links, and the route
 * shown for a linked host. Plain JVM: no database, no device.
 */
class JumpHostLinksTest {

    private fun host(id: Int, name: String, address: String, port: Int = 22, user: String = "ops") =
        ServerEntity(id = id, name = name, host = address, port = port, username = user, authType = "password")

    private fun ServerEntity.via(jump: ServerEntity) = copy(
        proxyType = "ssh", jumpHostId = jump.id, proxyHost = jump.host, proxyPort = jump.port, proxyUser = jump.username,
    )

    private fun ServerEntity.manualJump(address: String, port: Int, user: String, password: String = "", key: String? = null) = copy(
        proxyType = "ssh", proxyHost = address, proxyPort = port, proxyUser = user, proxyPassword = password, proxyKeyAlias = key,
    )

    private val bastion = host(1, "bastion", "bastion.example.test", 2203, "jump")
    private val inner = host(2, "inner", "inner.example.test", 2222)

    @Test
    fun linkedIdOnlyForAnSshJump() {
        assertEquals(1, JumpHostLinks.linkedId(inner.via(bastion)))
        assertNull(JumpHostLinks.linkedId(inner.via(bastion).copy(proxyType = "socks5")))
        assertNull(JumpHostLinks.linkedId(inner))
    }

    @Test
    fun aLinkBackToTheHostIsALoop() {
        val rows = listOf(bastion.via(inner), inner)
        val problem = JumpHostLinks.linkProblem(inner.id, inner.name, bastion.id, rows)
        assertNotNull(problem)
        assertTrue(problem!!, problem.contains("loop"))
        assertTrue(problem, problem.contains("inner → bastion → inner"))
        // Itself.
        assertNotNull(JumpHostLinks.linkProblem(inner.id, inner.name, inner.id, listOf(inner)))
        // A longer loop: inner → bastion → third → inner.
        val third = host(3, "third", "third.example.test")
        val chain = listOf(inner, bastion.via(third), third.via(inner))
        assertNotNull(JumpHostLinks.linkProblem(inner.id, inner.name, bastion.id, chain))
    }

    @Test
    fun aSoundLinkHasNoProblem() {
        assertNull(JumpHostLinks.linkProblem(inner.id, inner.name, bastion.id, listOf(bastion, inner)))
        assertNull(JumpHostLinks.linkProblem(inner.id, inner.name, null, emptyList()))
    }

    @Test
    fun aDeletedJumpHostIsNamed() {
        val problem = JumpHostLinks.linkProblem(inner.id, inner.name, 99, listOf(inner))
        assertEquals(JumpHostLinks.missingTargetMessage("inner"), problem)
        assertTrue(problem!!.contains("no longer exists"))
    }

    @Test
    fun migrationLinksAnExactUniqueMatch() {
        val rows = listOf(bastion, inner.manualJump("Bastion.Example.Test ", 2203, "jump"))
        assertEquals(mapOf(2 to 1), JumpHostLinks.migrationLinks(rows, emptyList()))
    }

    @Test
    fun migrationLeavesAmbiguousAndPartialMatchesManual() {
        val twin = host(3, "bastion twin", "bastion.example.test", 2203, "jump")
        // Two saved hosts match: ambiguous.
        assertEquals(emptyMap<Int, Int>(), JumpHostLinks.migrationLinks(listOf(bastion, twin, inner.manualJump("bastion.example.test", 2203, "jump")), emptyList()))
        // Wrong user, wrong port: partial.
        assertEquals(emptyMap<Int, Int>(), JumpHostLinks.migrationLinks(listOf(bastion, inner.manualJump("bastion.example.test", 2203, "other")), emptyList()))
        assertEquals(emptyMap<Int, Int>(), JumpHostLinks.migrationLinks(listOf(bastion, inner.manualJump("bastion.example.test", 22, "jump")), emptyList()))
        // Its own jump password would stop being used: manual.
        assertEquals(emptyMap<Int, Int>(), JumpHostLinks.migrationLinks(listOf(bastion, inner.manualJump("bastion.example.test", 2203, "jump", password = "x")), emptyList()))
        // A jump key other than the one the saved host signs in with: manual.
        assertEquals(emptyMap<Int, Int>(), JumpHostLinks.migrationLinks(listOf(bastion, inner.manualJump("bastion.example.test", 2203, "jump", key = "other-key")), emptyList()))
        // An HTTP proxy is never linked.
        assertEquals(emptyMap<Int, Int>(), JumpHostLinks.migrationLinks(listOf(bastion, inner.manualJump("bastion.example.test", 2203, "jump").copy(proxyType = "http")), emptyList()))
    }

    @Test
    fun migrationLinksTheSameKeyAndAProfileUser() {
        val keyed = bastion.copy(authType = "key", authKeyAlias = "bastion-key")
        assertEquals(mapOf(2 to 1), JumpHostLinks.migrationLinks(listOf(keyed, inner.manualJump("bastion.example.test", 2203, "jump", key = "bastion-key")), emptyList(), listOf(key("bastion-key"))))
        val profile = CredentialProfileEntity(id = 7, profileName = "p", username = "from-profile", authType = "password")
        val viaProfile = bastion.copy(authType = "profile", authProfileId = 7, username = "")
        assertEquals(mapOf(2 to 1), JumpHostLinks.migrationLinks(listOf(viaProfile, inner.manualJump("bastion.example.test", 2203, "from-profile")), listOf(profile)))
    }

    @Test
    fun migrationNeverLinksALoop() {
        // a jumps via b and b via a, both exact: only the first is linked.
        val a = host(1, "a", "a.example.test").manualJump("b.example.test", 22, "ops")
        val b = host(2, "b", "b.example.test").manualJump("a.example.test", 22, "ops")
        assertEquals(mapOf(1 to 2), JumpHostLinks.migrationLinks(listOf(a, b), emptyList()))
    }

    @Test
    fun aDetachedHostKeepsTheJumpHostsCurrentAddressButNoPassword() {
        val moved = bastion.copy(port = 2204, username = "jump2", authPassword = "bastion-secret", authKeyAlias = null)
        val dependent = inner.via(bastion)
        val manual = JumpHostLinks.detached(dependent, moved, emptyList())
        assertNull(manual.jumpHostId)
        assertEquals("bastion.example.test", manual.proxyHost)
        assertEquals(2204, manual.proxyPort)
        assertEquals("jump2", manual.proxyUser)
        assertEquals("", manual.proxyPassword)
        assertEquals("ssh", manual.proxyType)
    }

    @Test
    fun aRestoreRepointsLinksAndKeepsCopiesForAbsentJumpHosts() {
        // Backup ids 10 (bastion) and 20 (inner via 10); restored as 1 and 2.
        val here = listOf(bastion, inner.manualJump("bastion.example.test", 2203, "jump"))
        assertEquals(mapOf(2 to 1), JumpHostLinks.restoredLinks(mapOf(2 to 10), mapOf(10 to 1, 20 to 2), here))
        // The jump host was not in the restore and is not here: the copy stays manual.
        assertEquals(emptyMap<Int, Int>(), JumpHostLinks.restoredLinks(mapOf(2 to 10), mapOf(20 to 2), here))
        // Mapped to an id that is not here.
        assertEquals(emptyMap<Int, Int>(), JumpHostLinks.restoredLinks(mapOf(2 to 10), mapOf(10 to 99), here))
        // Two restored hosts that jump via each other: the second would close a loop.
        val pair = listOf(host(1, "a", "a.example.test"), host(2, "b", "b.example.test"))
        assertEquals(mapOf(1 to 2), JumpHostLinks.restoredLinks(mapOf(1 to 20, 2 to 10), mapOf(10 to 1, 20 to 2), pair))
    }

    @Test
    fun theShownRouteFollowsTheLinkedHost() {
        val stale = inner.via(bastion)
        val edited = bastion.copy(port = 2204, username = "jump2")
        val shown = JumpHostLinks.shownJump(stale, listOf(edited, stale), emptyList())
        assertEquals(JumpHostFields("bastion.example.test", 2204, "jump2", ""), shown)
        assertEquals("ssh -J jump2@bastion.example.test:2204 -p 2222 ops@inner.example.test", sshCommandFor(stale, "ops", shown))
        // A deleted jump host: its copied fields.
        assertEquals(JumpHostFields("bastion.example.test", 2203, "jump", ""), JumpHostLinks.shownJump(stale, listOf(stale), emptyList()))
    }

    @Test
    fun uniqueMatchFindsOneHostOnly() {
        assertEquals(bastion, JumpHostLinks.uniqueMatch(listOf(bastion, inner), emptyList(), "bastion.example.test", 2203, "jump"))
        assertNull(JumpHostLinks.uniqueMatch(listOf(bastion, bastion.copy(id = 5, name = "b2")), emptyList(), "bastion.example.test", 2203, "jump"))
        assertNull(JumpHostLinks.uniqueMatch(listOf(bastion), emptyList(), "bastion.example.test", 2203, ""))
    }

    /** One private address on two networks is two machines: the tunnel tells which one is meant. */
    @Test
    fun uniqueMatchTellsTwinsApartByTheirTunnel() {
        val twins = listOf(bastion.copy(tunnelId = 7), bastion.copy(id = 5, name = "b2", tunnelId = 8), bastion.copy(id = 6, name = "b3"))
        fun match(tunnelId: Int?) = JumpHostLinks.uniqueMatch(twins, emptyList(), "bastion.example.test", 2203, "jump", tunnelId)?.id
        assertEquals(listOf(1, 5, 6, null), listOf(match(7), match(8), match(null), match(9)))
    }

    @Test
    fun dependentsAreTheHostsLinkedToTheRemovedOnes() {
        val dependent = inner.via(bastion)
        val manual = host(3, "manual", "m.example.test").manualJump("bastion.example.test", 2203, "jump")
        assertEquals(listOf(dependent), JumpHostLinks.dependentsOf(listOf(bastion, dependent, manual), setOf(bastion.id)))
    }

    private fun key(alias: String) = SshKeyEntity(alias = alias, keyType = "ED25519", privateKey = "", publicKey = "", fingerprint = "")

    @Test
    fun migrationNeverLinksASavedHostThatCannotSignIn() {
        // The saved host's key or profile is gone: linked, the jump would fail where a typed one asks.
        val typed = inner.manualJump("bastion.example.test", 2203, "jump")
        assertEquals(emptyMap<Int, Int>(), JumpHostLinks.migrationLinks(listOf(bastion.copy(authType = "key", authKeyAlias = "deleted"), typed), emptyList()))
        assertEquals(emptyMap<Int, Int>(), JumpHostLinks.migrationLinks(listOf(bastion.copy(authType = "profile", authProfileId = 9), typed), emptyList()))
    }

    @Test
    fun oneAddressOnAnotherTunnelIsAnotherMachine() {
        val typed = inner.manualJump("bastion.example.test", 2203, "jump")
        assertEquals(emptyMap<Int, Int>(), JumpHostLinks.migrationLinks(listOf(bastion.copy(tunnelId = 1), typed), emptyList()))
        assertEquals(emptyMap<Int, Int>(), JumpHostLinks.migrationLinks(listOf(bastion, typed.copy(tunnelId = 2)), emptyList()))
        assertEquals(mapOf(2 to 1), JumpHostLinks.migrationLinks(listOf(bastion.copy(tunnelId = 2), typed.copy(tunnelId = 2)), emptyList()))
    }
}
