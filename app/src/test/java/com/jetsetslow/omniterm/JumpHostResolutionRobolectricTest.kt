package com.jetsetslow.omniterm

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.HostCredentials
import com.jetsetslow.omniterm.data.ServerEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
        assertEquals(1, runBlocking { repository.dependentCounts(setOf(jump.id)) }.jumpDependents)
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
