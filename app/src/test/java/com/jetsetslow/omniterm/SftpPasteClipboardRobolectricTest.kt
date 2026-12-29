package com.jetsetslow.omniterm

import android.app.Application
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.RemoteCommands
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.data.SftpFile
import com.jetsetslow.omniterm.data.ssh.JschSftp
import com.jetsetslow.omniterm.data.ssh.SshCredentials
import com.jetsetslow.omniterm.data.ssh.SshTransport
import com.jetsetslow.omniterm.data.ssh.TerminalSession
import com.jetsetslow.omniterm.ui.AppViewModel
import io.mockk.coEvery
import io.mockk.mockkConstructor
import io.mockk.unmockkConstructor
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.Executors

/**
 * OC-U2-files-2: a paste that finishes must not clear a clipboard staged while it was running.
 * The server-side paste exec is held at a gate while a new copy is staged; when the paste then
 * succeeds, the new staging (local and cross-endpoint mirror) must survive.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class SftpPasteClipboardRobolectricTest {

    /** Answers the conflict scan, and holds the paste exec (`cp -a`) at a test gate. */
    private class PasteTransport : SshTransport {
        val pasteStarted = CompletableDeferred<Unit>()
        val pasteFinish = CompletableDeferred<Unit>()

        override suspend fun exec(creds: SshCredentials, command: String, stdin: String?): String = when {
            command.contains(RemoteCommands.CONFLICT_SCAN_OK) -> RemoteCommands.CONFLICT_SCAN_OK + "\n"
            command.contains("cp -a") -> {
                pasteStarted.complete(Unit)
                pasteFinish.await()
                ""
            }
            else -> ""
        }

        override suspend fun execStream(
            creds: SshCredentials,
            command: String,
            stdin: String?,
            onChunk: suspend (String) -> Unit,
        ): String = ""

        override suspend fun testConnection(creds: SshCredentials): String? = null

        override suspend fun openShell(
            creds: SshCredentials,
            cols: Int,
            rows: Int,
            onPhaseChange: ((String) -> Unit)?,
        ): TerminalSession = error("No shell is opened in these tests")
    }

    @Test
    fun pasteFinishingDoesNotClearAClipboardStagedWhileItRan() {
        val transport = PasteTransport()
        withModel(transport) { model, repository, main ->
            val id = repository.insertServer(
                ServerEntity(name = "Original", host = "127.0.0.1", port = 1, username = "fixture"),
            ).toInt()
            waitWhileOnMain(main, 10_000) { model.servers.value.none { it.id == id } }
            coEvery { anyConstructed<JschSftp>().list(any()) } returns listOf(
                SftpFile(name = "a.txt", isDirectory = false, size = 1L, modDate = ""),
                SftpFile(name = "b.txt", isDirectory = false, size = 1L, modDate = ""),
            )
            withContext(main) {
                model.selectedServerId = id
                model.loadSftp("/dest")
            }.join()
            withContext(main) {
                model.sftpToggleSelect(model.sftpPicks.keyOf(model.sftpEntries.first { it.name == "a.txt" }))
                model.sftpClipSelection(false)
                assertThat(model.sftpClipboard).containsExactly("/dest/a.txt")
                model.sftpBeginPaste()
            }
            withTimeout(10_000) { transport.pasteStarted.await() }
            withContext(main) {
                model.sftpToggleSelect(model.sftpPicks.keyOf(model.sftpEntries.first { it.name == "b.txt" }))
                model.sftpClipSelection(false)
            }
            transport.pasteFinish.complete(Unit)
            waitWhileOnMain(main, 10_000) { model.sftpPasteRunning }
            withContext(main) {
                assertThat(model.sftpClipboard).containsExactly("/dest/b.txt")
                assertThat(model.crossClipboard.map { it.name }).containsExactly("b.txt")
            }
        }
    }

    private fun withModel(
        transport: SshTransport,
        block: suspend (AppViewModel, AppRepository, kotlinx.coroutines.ExecutorCoroutineDispatcher) -> Unit,
    ) = runBlocking {
        val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        Dispatchers.setMain(main)
        val store = ViewModelStore()
        mockkConstructor(JschSftp::class)
        try {
            val application = ApplicationProvider.getApplicationContext<Application>()
            val db = AppDatabase.getDatabase(application)
            withContext(Dispatchers.IO) { db.clearAllTables() }
            val repository = AppRepository(db)
            val model = withContext(main) { AppViewModel(application, transport) }
            store.put("test", model)
            block(model, repository, main)
        } finally {
            try {
                clearViewModelsAndAwaitTerminalJobs(store, main)
            } finally {
                unmockkConstructor(JschSftp::class)
                Dispatchers.resetMain()
                main.close()
            }
        }
    }
}
