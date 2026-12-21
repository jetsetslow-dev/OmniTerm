package com.jetsetslow.omniterm

import android.app.Application
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.HostCredentials
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.ui.AppViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assume.assumeTrue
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
    @Test
    fun aLinkedHostFollowsEditsToItsJumpHost() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        assumeTrue(E2eArgs.on("omniterm_e2e_jump_link"))
        val app = instrumentation.targetContext.applicationContext as Application
        val vm = AppViewModel(app)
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
        } finally {
            E2eLabHosts.remove(vm, DEPENDENT)
            E2eLabHosts.remove(vm, BASTION)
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
        const val NOTE = "E2E jump host link"
        const val BASTION_PORT = 2203
        // Nothing listens here on the computer the emulator reaches as network_host.
        const val CLOSED_PORT = 1
        // Reachable only through the fixtures' proxy and bastion (:2203).
        const val INTERNAL = "omniterm-test-internal-a"
        const val INTERNAL_PORT = 2222
    }
}
