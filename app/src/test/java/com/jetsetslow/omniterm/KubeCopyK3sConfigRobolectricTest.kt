package com.jetsetslow.omniterm

import android.app.Application
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.ui.AppViewModel
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.Executors

/**
 * "Copy k3s config": only the read of k3s's root-only config runs under sudo, so the copy
 * lands in this user's ~/.kube/config as this user; a failure of any step is reported as a
 * failure, never as the success message.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class KubeCopyK3sConfigRobolectricTest {

    @get:Rule val keystore = TestAndroidKeyStore()

    private fun runModelTest(
        transport: QuietHosts,
        block: suspend (AppViewModel, Int, CoroutineDispatcher) -> Unit,
    ) = runBlocking {
        val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        Dispatchers.setMain(main)
        val store = ViewModelStore()
        try {
            val application = ApplicationProvider.getApplicationContext<Application>()
            val db = AppDatabase.getDatabase(application)
            withContext(Dispatchers.IO) { db.clearAllTables() }
            val repository = AppRepository(db)
            repository.insertServer(
                ServerEntity(name = "kube-host", host = "127.0.0.1", port = 1, username = "tester"),
            )
            val serverId = repository.getAllServers().single().id
            val model = withContext(main) { AppViewModel(application, transport) }
            store.put("test", model)
            waitWhileOnMain(main, 10_000) { model.servers.value.none { it.id == serverId } }
            withContext(main) { block(model, serverId, main) }
        } finally {
            try {
                clearViewModelsAndAwaitTerminalJobs(store, main)
            } finally {
                Dispatchers.resetMain()
                main.close()
            }
        }
    }

    private fun QuietHosts.copyCommand(): String =
        commands.first { ".config.omniterm-tmp" in it }

    @Test
    fun onlyTheReadRunsUnderSudoAndSuccessIsReported() {
        val transport = QuietHosts()
        transport.execHook = { command -> if (".config.omniterm-tmp" in command) "" else null }
        runModelTest(transport) { model, serverId, main ->
            withContext(main) { model.kubeCopyK3sConfig(serverId) }
            assertEquals("kube-host", withContext(main) { model.pendingSudoAction }!!.hostName)
            assertTrue(
                "nothing runs before the sudo check confirms",
                transport.commands.none { ".config.omniterm-tmp" in it },
            )
            withContext(main) { model.confirmPendingSudoAction() }
            waitWhileOnMain(main, 10_000) { !model.actionStreamOutput.contains("Copied k3s's config") }

            val command = transport.copyCommand()
            assertFalse("the whole copy must not run under sudo: $command", command.contains("sh -c"))
            assertTrue("mkdir runs as the user, before sudo: $command", command.startsWith("umask 077 && mkdir -p ~/.kube && sudo"))
            assertTrue(command.contains("k3s kubectl config view --raw"))
            assertTrue(command.contains("> ~/.kube/.config.omniterm-tmp && chmod 600 ~/.kube/.config.omniterm-tmp"))
            assertTrue(command.contains("cp -p ~/.kube/config ~/.kube/\$b"))
            assertTrue(command.indexOf("cp -p") < command.indexOf("mv ~/.kube/.config.omniterm-tmp ~/.kube/config"))
            withContext(main) {
                assertEquals("Copy k3s config", model.actionStreamTitle)
                assertEquals("Copied k3s's config to ~/.kube/config for this user.", model.actionStreamOutput)
            }
        }
    }

    @Test
    fun theResultNamesTheKeptBackup() {
        val transport = QuietHosts()
        transport.execHook = { command ->
            if (".config.omniterm-tmp" in command) "OMNITERM_BACKUP=config.omniterm-20261214-101500.bak\n" else null
        }
        runModelTest(transport) { model, serverId, main ->
            withContext(main) {
                model.kubeCopyK3sConfig(serverId)
                model.confirmPendingSudoAction()
            }
            waitWhileOnMain(main, 10_000) { !model.actionStreamOutput.contains("Copied k3s's config") }
            withContext(main) {
                assertTrue(model.actionStreamOutput, model.actionStreamOutput.contains("Previous config kept as config.omniterm-20261214-101500.bak"))
                assertFalse(model.actionStreamOutput.contains("OMNITERM_BACKUP"))
            }
        }
    }

    @Test
    fun aRefusedClusterConnectionIsReportedAsTheCommandsOwnFailure() {
        val transport = QuietHosts()
        transport.execHook = { command ->
            if (".config.omniterm-tmp" in command) {
                "SSH Error: command failed (1): The connection to the server 127.0.0.1:6443 was refused\n"
            } else {
                null
            }
        }
        runModelTest(transport) { model, serverId, main ->
            withContext(main) {
                model.kubeCopyK3sConfig(serverId)
                model.confirmPendingSudoAction()
            }
            waitWhileOnMain(main, 10_000) { !model.actionStreamOutput.contains("127.0.0.1:6443") }

            withContext(main) {
                assertEquals("Copy k3s config", model.actionStreamTitle)
                assertTrue(model.actionStreamOutput, model.actionStreamOutput.contains("127.0.0.1:6443"))
                assertFalse(model.actionStreamOutput, model.actionStreamOutput.contains("isn't accepting SSH"))
                assertFalse(model.actionStreamOutput.contains("Copied k3s's config"))
            }
        }
    }

    @Test
    fun anUnrecognisedFailureIsReportedAsFailureNotCopied() {
        val transport = QuietHosts()
        transport.execHook = { command ->
            if (".config.omniterm-tmp" in command) "SSH Error: command failed (1): No space left on device\n" else null
        }
        runModelTest(transport) { model, serverId, main ->
            withContext(main) {
                model.kubeCopyK3sConfig(serverId)
                model.confirmPendingSudoAction()
            }
            waitWhileOnMain(main, 10_000) { !model.actionStreamOutput.contains("No space left") }

            val command = transport.copyCommand()
            assertFalse("the whole copy must not run under sudo: $command", command.contains("sh -c"))
            withContext(main) {
                assertEquals("Copy k3s config", model.actionStreamTitle)
                assertTrue(model.actionStreamOutput, model.actionStreamOutput.contains("No space left"))
                assertFalse(model.actionStreamOutput.contains("Copied k3s's config"))
            }
        }
    }
}
