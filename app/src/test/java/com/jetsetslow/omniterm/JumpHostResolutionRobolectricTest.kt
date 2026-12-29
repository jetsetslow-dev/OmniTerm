package com.jetsetslow.omniterm

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.HostCredentials
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.data.TunnelEntity
import com.jetsetslow.omniterm.data.TunnelKinds
import com.jetsetslow.omniterm.data.build
import com.jetsetslow.omniterm.data.ssh.SshCredentials
import com.jetsetslow.omniterm.data.tunnel.TunnelCannotCarry
import com.jetsetslow.omniterm.data.tunnel.TunnelRules
import com.jetsetslow.omniterm.data.tunnel.dialHost
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A host linked to a saved jump host connects through that host as it is now: an edit to the jump
 * host's port or user reaches every host that uses it, its password is read from its own row and
 * never copied into the dependent's, and a deleted jump host or a loop fails naming the problem.
 * Deleting the jump host leaves its dependents a manual jump to its last address, without its password.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class JumpHostResolutionRobolectricTest {

    @get:Rule val keyStore = TestAndroidKeyStore()

    private val application: Application get() = ApplicationProvider.getApplicationContext()
    private val repository: AppRepository get() = AppRepository(AppDatabase.getDatabase(application))

    @Before
    fun clearTables() {
        runBlocking { withContext(Dispatchers.IO) { AppDatabase.getDatabase(application).clearAllTables() } }
    }

    private fun save(server: ServerEntity): ServerEntity = runBlocking {
        val id = repository.saveUniqueServer(server).toInt()
        repository.getServerById(id)!!
    }

    private fun bastion() = save(
        ServerEntity(
            name = "Fixture bastion", host = "bastion.invalid", port = 2203, username = "jump-user",
            authType = "password", authPassword = "fixture-bastion-secret",
        ),
    )

    private fun dependentOf(jump: ServerEntity, name: String = "Fixture inner") = save(
        ServerEntity(
            name = name, host = "inner.invalid", port = 2222, username = "inner-user",
            authType = "password", authPassword = "fixture-inner-secret",
            proxyType = "ssh", jumpHostId = jump.id,
            proxyHost = jump.host, proxyPort = jump.port, proxyUser = jump.username,
        ),
    )

    private fun build(server: ServerEntity) = runBlocking {
        HostCredentials.build(repository, repository.getServerById(server.id)!!, posixShell = false)
    }

    private fun buildError(server: ServerEntity): String = runBlocking {
        try {
            HostCredentials.build(repository, server, posixShell = false)
            fail("credentials built for a host whose jump host link is broken")
            ""
        } catch (error: IllegalArgumentException) {
            error.message.orEmpty()
        }
    }

    @Test
    fun aLinkedHostFollowsEditsToItsJumpHost() {
        val jump = bastion()
        val inner = dependentOf(jump)
        val before = build(inner)
        assertEquals("bastion.invalid", before.proxyHost)
        assertEquals(2203, before.proxyPort)
        assertEquals("jump-user", before.proxyUser)
        assertEquals("fixture-bastion-secret", before.proxyPassword)
        assertEquals("inner-user", before.username)

        runBlocking { repository.updateServer(repository.getServerById(jump.id)!!.copy(port = 2204, username = "jump-user-2")) }
        val after = build(inner)
        assertEquals(2204, after.proxyPort)
        assertEquals("jump-user-2", after.proxyUser)
        assertEquals("fixture-bastion-secret", after.proxyPassword)
        // The dependent's own row never holds the jump host's password.
        assertEquals("", runBlocking { repository.getServerById(inner.id)!! }.proxyPassword)
    }

    /** Which hostname gets the Access token is decided on the jump host's address now, never on the kept copy. */
    @Test
    fun aLinkedHostIsDialledAtItsJumpHostsAddressNow() {
        val jump = bastion()
        val inner = dependentOf(jump)
        runBlocking { repository.updateServer(repository.getServerById(jump.id)!!.copy(host = "ssh.example.com")) }
        assertEquals("the copy beside the link is old", "bastion.invalid", runBlocking { repository.getServerById(inner.id)!! }.proxyHost)

        val creds = build(inner)
        assertEquals("ssh.example.com", creds.proxyHost)
        fun dialled(vararg accessHosts: String) = TunnelRules.dialHost(
            TunnelKinds.CLOUDFLARE_ACCESS, creds.proxyHost, creds.proxyHost, creds.jumpTunnelHost.orEmpty(), accessHosts.toList(), "Edge", jumpHost = true,
        )
        assertEquals("ssh.example.com", dialled("ssh.example.com"))
        val refused = assertThrows(TunnelCannotCarry::class.java) { dialled("bastion.invalid") }
        assertTrue(refused.message, refused.message.orEmpty().contains("jump host \"ssh.example.com\" is not one of them"))
    }

    /**
     * On the same tunnel the jump host is dialled at its own address through it, else at its plain
     * one. [SshCredentials.proxyHost], which its saved host key is looked up by, is the same either way.
     */
    @Test
    fun aJumpHostOnTheSameTunnelIsDialledAtItsAddressThroughIt() {
        val (one, other) = runBlocking { listOf("One", "Other").map { repository.insertTunnel(TunnelEntity(name = it, config = "[Interface]")) } }
        val jump = bastion()
        val inner = dependentOf(jump)
        fun route(mine: Int?, jumps: Int?): List<Any?> = runBlocking {
            repository.updateServer(repository.getServerById(jump.id)!!.copy(tunnelId = jumps, tunnelHost = "10.9.0.7"))
            repository.updateServer(repository.getServerById(inner.id)!!.copy(tunnelId = mine, tunnelHost = "10.9.0.8"))
            build(inner).run { listOf(tunnelId, jumpTunnelHost, proxyHost) }
        }
        assertEquals("same tunnel", listOf(one, "10.9.0.7", "bastion.invalid"), route(one, one))
        assertEquals("different tunnels are not chained", listOf(one, "", "bastion.invalid"), route(one, other))
        assertEquals("the jump host has no tunnel", listOf(one, "", "bastion.invalid"), route(one, null))
        assertEquals("the host has no tunnel", listOf(null, "", "bastion.invalid"), route(null, one))
        runBlocking { repository.updateServer(repository.getServerById(inner.id)!!.copy(tunnelId = one, jumpHostId = null)) }
        assertNull("a typed jump host is dialled as typed", build(inner).jumpTunnelHost)
    }

    @Test
    fun aDeletedJumpHostFailsNamingIt() {
        val jump = bastion()
        val inner = dependentOf(jump)
        val dangling = runBlocking { repository.getServerById(inner.id)!! }.copy(jumpHostId = jump.id + 100)
        val error = buildError(dangling)
        assertTrue(error, error.contains("Fixture inner") && error.contains("no longer exists"))
    }

    @Test
    fun aLoopFailsNamingIt() {
        val jump = bastion()
        val inner = dependentOf(jump)
        runBlocking { repository.updateServer(repository.getServerById(jump.id)!!.copy(proxyType = "ssh", jumpHostId = inner.id)) }
        val error = buildError(runBlocking { repository.getServerById(inner.id)!! })
        assertTrue(error, error.contains("loop"))
    }

    @Test
    fun deletingTheJumpHostLeavesAManualJumpWithoutItsPassword() {
        val jump = bastion()
        val inner = dependentOf(jump)
        runBlocking { repository.updateServer(repository.getServerById(jump.id)!!.copy(port = 2204)) }
        assertEquals(listOf("Fixture inner"), runBlocking { repository.dependentCounts(setOf(jump.id)) }.jumpDependentNames)
        runBlocking { repository.deleteServerAndDependents(jump.id) }
        val manual = runBlocking { repository.getServerById(inner.id)!! }
        assertNull(manual.jumpHostId)
        assertEquals("ssh", manual.proxyType)
        assertEquals("bastion.invalid", manual.proxyHost)
        assertEquals(2204, manual.proxyPort)
        assertEquals("jump-user", manual.proxyUser)
        assertEquals("", manual.proxyPassword)
        // Its own password is untouched by the detach.
        assertEquals("fixture-inner-secret", manual.authPassword)
        val creds = build(manual)
        assertEquals("", creds.proxyPassword)
        assertEquals(2204, creds.proxyPort)
    }
}
