package com.jetsetslow.omniterm

import android.app.Application
import androidx.room.Room
import androidx.room.testing.MigrationTestHelper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.HostCredentials
import com.jetsetslow.omniterm.data.SecretStore
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.data.ssh.JschSshTransport
import com.jetsetslow.omniterm.ui.AppViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A host saved with the fixtures' bastion as its linked jump host follows later edits to the
 * bastion: a changed port or user reaches its next connection, which fails, and changing it back
 * connects again. The bastion's password is never copied into the dependent host, and deleting the
 * bastion leaves the dependent a manual jump to its last address, without that password.
 *
 * The bastion is `network_host`:2203 (password login); the dependent is the fixtures'
 * internal-a, reachable only through it. Run with
 * `./scripts/test-hosts.sh suite E2eJumpHostLinkTest omniterm_e2e_jump_link=yes network_host user pass`.
 */
@RunWith(AndroidJUnit4::class)
class E2eJumpHostLinkTest {
    @get:Rule
    val helper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(), AppDatabase::class.java)

    @Test
    fun aLinkedHostFollowsEditsToItsJumpHost() = runBlocking<Unit> {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        assumeTrue(E2eArgs.on("omniterm_e2e_jump_link"))
        val app = instrumentation.targetContext.applicationContext as Application
        val vm = newAppViewModel(app)
        val repository = AppRepository(AppDatabase.getDatabase(app))
        val network = E2eArgs.require("network_host")
        val user = E2eArgs.require("user")
        val pass = E2eArgs.require("pass")
        E2eLabHosts.remove(vm, DEPENDENT)
        try {
            val bastion = E2eLabHosts.add(vm, BASTION, network, BASTION_PORT, user, pass)
            // Saved as the editor saves a host after "Use a saved host": linked, the bastion's
            // address kept beside the link, and no jump password of its own.
            var saved: String? = "pending"
            instrumentation.runOnMainSync {
                vm.addServer(
                    DEPENDENT, INTERNAL, INTERNAL_PORT, user, null, "password", NOTE, 30, false, "",
                    password = pass,
                    proxyType = "ssh", proxyHost = network, proxyPort = BASTION_PORT, proxyUser = user,
                    jumpHostId = bastion.id,
                ) { saved = it }
            }
            await("$DEPENDENT saved") { saved != "pending" }
            assertNull("addServer refused: $saved", saved)
            await("$DEPENDENT listed") { vm.servers.value.any { it.name == DEPENDENT } }
            val dependent = vm.servers.value.single { it.name == DEPENDENT }
            assertEquals(bastion.id, dependent.jumpHostId)
            assertEquals("no jump password is copied", "", repository.getServerById(dependent.id)!!.proxyPassword)
            E2eLabHosts.connectOnce(vm, dependent)

            // The bastion's port, then its user, edited: the dependent's next connection uses them.
            for ((label, edited) in listOf(
                "port" to { b: ServerEntity -> b.copy(port = CLOSED_PORT) },
                "user" to { b: ServerEntity -> b.copy(username = "$user-not-a-user") },
            )) {
                val original = vm.servers.value.single { it.id == bastion.id }
                update(vm, edited(original))
                val creds = HostCredentials.build(repository, repository.getServerById(dependent.id)!!, posixShell = false)
                if (label == "port") assertEquals(CLOSED_PORT, creds.proxyPort) else assertEquals("$user-not-a-user", creds.proxyUser)
                val out = runCatching { vm.executeSshCommand(repository.getServerById(dependent.id)!!, "printf 'OT-READY\\n'") }
                assertFalse("the dependent still connected after the bastion's $label changed", out.getOrNull().orEmpty().contains("OT-READY"))
                update(vm, original)
                E2eLabHosts.connectOnce(vm, repository.getServerById(dependent.id)!!)
            }

            // Deleting the bastion: the dependent keeps a manual jump to it, without its password.
            E2eLabHosts.remove(vm, BASTION)
            await("$DEPENDENT unlinked") { vm.servers.value.single { it.name == DEPENDENT }.jumpHostId == null }
            val manual = repository.getServerById(dependent.id)!!
            assertEquals(listOf("ssh", network, BASTION_PORT.toString(), user, ""), listOf(manual.proxyType, manual.proxyHost, manual.proxyPort.toString(), manual.proxyUser, manual.proxyPassword))
            // With the password typed there it connects again, still through the bastion.
            update(vm, manual.copy(proxyPassword = pass))
            E2eLabHosts.connectOnce(vm, repository.getServerById(dependent.id)!!)
        } finally {
            E2eLabHosts.remove(vm, DEPENDENT)
            E2eLabHosts.remove(vm, BASTION)
        }
    }

    /**
     * Hosts saved by the release before links (database 37), with their passwords encrypted as it
     * stored them, still reach internal-a through the bastion after the upgrade: one with its own
     * jump password stays typed, one that named the saved bastion without a password is linked.
     */
    @Test
    fun hostsTypedBeforeTheUpgradeStillConnectThroughTheirBastion() = runBlocking<Unit> {
        assumeTrue(E2eArgs.on("omniterm_e2e_jump_link"))
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application
        val network = E2eArgs.require("network_host")
        val user = E2eArgs.require("user")
        val secret = SecretStore.encrypt(E2eArgs.require("pass"))!!
        app.deleteDatabase(UPGRADED)
        helper.createDatabase(UPGRADED, 37).use { db ->
            fun insert(id: Int, host: String, port: Int, type: String, jump: String, jumpPort: Int, jumpUser: String, jumpPassword: String) = db.execSQL(
                "INSERT INTO servers (id, name, host, port, username, serverColor, authType, authPassword, sudoPassword, notes, keepAlive, " +
                    "sshCompression, persistentSession, proxyCommand, proxyType, proxyHost, proxyPort, proxyUser, proxyPassword, " +
                    "agentForwarding, healthScore, lastLatency, status, authStatus, tunnelHost, tags, autoRefresh, inFleet) VALUES " +
                    "(?, ?, ?, ?, ?, 'Default', 'password', ?, '', '', 0, 0, 0, '', ?, ?, ?, ?, ?, 0, -1, 0, 'offline', 'unknown', '', '', 1, 1)",
                arrayOf<Any>(id, "host $id", host, port, user, secret, type, jump, jumpPort, jumpUser, jumpPassword),
            )
            insert(1, network, BASTION_PORT, "none", "", 0, "", "")
            insert(2, INTERNAL, INTERNAL_PORT, "ssh", network, BASTION_PORT, user, secret)
            insert(3, INTERNAL, INTERNAL_PORT, "ssh", network, BASTION_PORT, user, "")
        }
        val upgraded = Room.databaseBuilder(app, AppDatabase::class.java, UPGRADED).addMigrations(*AppDatabase.ALL_MIGRATIONS).build()
        try {
            val repository = AppRepository(upgraded)
            val vm = newAppViewModel(app)
            for ((id, link) in listOf(2 to null, 3 to 1)) {
                val host = repository.getServerById(id)!!
                assertEquals("host $id's link", link, host.jumpHostId)
                val creds = HostCredentials.build(repository, host, posixShell = false)
                assertEquals(listOf("ssh", network, BASTION_PORT, user), listOf(creds.proxyType, creds.proxyHost, creds.proxyPort, creds.proxyUser))
                val out = E2eLabHosts.approvingHostKeys(vm, listOf(INTERNAL, network)) { JschSshTransport().exec(creds, "printf 'OT-%s' READY") }
                assertTrue("host $id did not answer: ${out.take(200)}", "OT-READY" in out)
            }
        } finally {
            upgraded.close()
            app.deleteDatabase(UPGRADED)
        }
    }

    private suspend fun update(vm: AppViewModel, server: ServerEntity) {
        var result: String? = "pending"
        InstrumentationRegistry.getInstrumentation().runOnMainSync { vm.updateServer(server) { result = it } }
        await("${server.name} updated") { result != "pending" }
        assertNull("updateServer refused: $result", result)
    }

    private suspend fun await(label: String, predicate: () -> Boolean) {
        try {
            withTimeout(30_000) { while (!predicate()) delay(100) }
        } catch (timeout: kotlinx.coroutines.TimeoutCancellationException) {
            throw AssertionError("$label: not within 30 s", timeout)
        }
    }

    private companion object {
        const val BASTION = "E2E jump link bastion"
        const val DEPENDENT = "E2E jump link inner"
        const val UPGRADED = "e2e-jump-link-upgrade"
        const val NOTE = "E2E jump host link"
        const val BASTION_PORT = 2203
        // Nothing listens here on the computer the emulator reaches as network_host.
        const val CLOSED_PORT = 1
        // Reachable only through the fixtures' proxy and bastion (:2203).
        const val INTERNAL = "omniterm-test-internal-a"
        const val INTERNAL_PORT = 2222
    }
}
