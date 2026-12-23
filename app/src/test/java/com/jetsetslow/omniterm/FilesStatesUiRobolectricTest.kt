package com.jetsetslow.omniterm

import android.app.Application
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.NetworkShareEntity
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.data.SftpFile
import com.jetsetslow.omniterm.data.ssh.JschSftp
import com.jetsetslow.omniterm.data.ssh.SshCredentials
import com.jetsetslow.omniterm.data.ssh.SshTransport
import com.jetsetslow.omniterm.data.ssh.TerminalSession
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.FullScreenEditorHost
import com.jetsetslow.omniterm.ui.LocalFullScreenEditorHost
import com.jetsetslow.omniterm.ui.SftpBookmarksTab
import com.jetsetslow.omniterm.ui.SftpFilesTab
import com.jetsetslow.omniterm.ui.SftpScreen
import com.jetsetslow.omniterm.ui.SftpTransferItem
import com.jetsetslow.omniterm.ui.SftpTransferStatus
import com.jetsetslow.omniterm.ui.TransferAggregateBar
import com.jetsetslow.omniterm.ui.theme.MyApplicationTheme
import io.mockk.Runs
import io.mockk.coEvery
import io.mockk.every
import io.mockk.just
import io.mockk.mockkConstructor
import io.mockk.spyk
import io.mockk.unmockkConstructor
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Files-tab screens that reported the wrong thing: pane B's empty text after a failed listing,
 * a failed recursive search shown as "no matches", the bookmarks tab's empty text while its list
 * is still loading, a stale share error over a listing that opened, a summed batch position on a
 * per-endpoint transfer bar, and an actions sheet that stays enabled while an operation runs.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
@OptIn(ExperimentalCoroutinesApi::class)
class FilesStatesUiRobolectricTest {
    @get:Rule val composeTestRule = createComposeRule()
    @get:Rule val keyStore = TestAndroidKeyStore()

    private val application: Application get() = ApplicationProvider.getApplicationContext()

    @Test
    fun paneBShowsItsErrorInsteadOfEmptyFolder() = withModel { model, main, repository ->
        val serverId = runBlocking {
            repository.insertServer(ServerEntity(name = "Box", host = "127.0.0.1", port = 1, username = "fixture")).toInt()
        }
        runBlocking {
            waitWhileOnMain(main, 10_000) { model.servers.value.none { it.id == serverId } }
            coEvery { anyConstructed<JschSftp>().home() } returns "/pane-b"
            coEvery { anyConstructed<JschSftp>().list("/primary") } returns listOf(SftpFile("kept.txt", false, 1L, ""))
            coEvery { anyConstructed<JschSftp>().list("/pane-b") } throws IOException("pane b listing failed")
            withContext(main) { model.selectedServerId = serverId }
            withContext(main) { model.loadSftp("/primary") }.join()
            withContext(main) { model.toggleDualPane() }
            waitWhileOnMain(main, 10_000) { model.paneBError == null }
        }

        setFilesContent { SftpFilesTab(model) }

        val paneBError = runBlocking { withContext(main) { model.paneBError } }
        assertTrue("pane B's error is shown", paneBError != null)
        assertTrue(
            "pane B's error text is shown: $paneBError",
            composeTestRule.onAllNodesWithText(paneBError!!, substring = true).fetchSemanticsNodes().isNotEmpty(),
        )
        assertTrue(
            "pane B no longer claims an empty folder",
            composeTestRule.onAllNodesWithText("Empty folder", substring = true).fetchSemanticsNodes().isEmpty(),
        )
    }

    @Test
    fun failedShareSearchOffersTheErrorAndRetryNotNoMatches() = withModel { model, main, repository ->
        val share = runBlocking { insertBrowsableShare(repository) }
        runBlocking {
            coEvery { anyConstructed<JschSftp>().home() } returns "/"
            coEvery { anyConstructed<JschSftp>().list("/") } returns emptyList()
            withContext(main) { model.openShareBrowser(share) }
            waitWhileOnMain(main, 10_000) { model.sharePath != "/" || model.shareLoading }
            coEvery { anyConstructed<JschSftp>().list("/") } throws IOException("search exploded")
            withContext(main) {
                model.activeSftpTab = 2
                model.shareSearchActive = true
                model.shareSearchQuery = "needle"
                model.shareSearchToggleRecursive()
                model.runShareSearch()
            }
        }

        setSftpContent { SftpScreen(model) }
        composeTestRule.waitUntil(10_000) {
            composeTestRule.onAllNodesWithText("No matches under", substring = true).fetchSemanticsNodes().isNotEmpty() ||
                composeTestRule.onAllNodesWithText("Retry").fetchSemanticsNodes().isNotEmpty()
        }

        assertTrue(
            "the search error is shown where the results would be",
            composeTestRule.onAllNodesWithText("search exploded", substring = true).fetchSemanticsNodes().isNotEmpty(),
        )
        assertTrue(
            "a retry is offered with it",
            composeTestRule.onAllNodesWithText("Retry").fetchSemanticsNodes().isNotEmpty(),
        )
        assertTrue(
            "a failed search is not reported as no matches",
            composeTestRule.onAllNodesWithText("No matches under", substring = true).fetchSemanticsNodes().isEmpty(),
        )
    }

    @Test
    fun bookmarksTabShowsLoadingInsteadOfNoBookmarksWhileItsListLoads() = withModel { model, main, _ ->
        val db = AppDatabase.getDatabase(application)
        val release = CountDownLatch(1)
        // Occupy every Room query thread so the bookmarks read cannot finish yet.
        repeat(8) { db.queryExecutor.execute { release.await() } }
        runBlocking { withContext(main) { model.loadAllBookmarks() } }
        try {
            setSftpContent { SftpBookmarksTab(model) }
            assertTrue(
                "no empty-list claim while the list is still loading",
                composeTestRule.onAllNodesWithText("No bookmarks yet", substring = true).fetchSemanticsNodes().isEmpty(),
            )
        } finally {
            release.countDown()
        }
        composeTestRule.waitUntil(10_000) {
            composeTestRule.onAllNodesWithText("No bookmarks yet", substring = true).fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test
    fun bookmarksTabShowsAReadFailureWithRetry() = withModel { model, _, repository ->
        runBlocking { repository.insertServer(ServerEntity(name = "Box", host = "127.0.0.1", port = 1, username = "fixture")) }
        // No injection point for the data layer: swap in a delegating spy that fails only the
        // bookmark reads, so the failure belongs to this load and no other background work.
        val repositoryField = AppViewModel::class.java.getDeclaredField("repository").apply { isAccessible = true }
        val failing = spyk(repositoryField.get(model) as AppRepository)
        coEvery { failing.getSetting(match { it.startsWith("sftp_bookmarks_") || it.startsWith("share_bookmarks_") }) } throws
            IOException("bookmarks unreadable")
        repositoryField.set(model, failing)

        setSftpContent { SftpBookmarksTab(model) }
        composeTestRule.waitUntil(10_000) {
            composeTestRule.onAllNodesWithText("bookmarks unreadable", substring = true).fetchSemanticsNodes().isNotEmpty()
        }
        assertTrue(
            "a retry is offered",
            composeTestRule.onAllNodesWithText("Retry").fetchSemanticsNodes().isNotEmpty(),
        )
        assertTrue(
            "a failed load does not claim there are no bookmarks",
            composeTestRule.onAllNodesWithText("No bookmarks yet", substring = true).fetchSemanticsNodes().isEmpty(),
        )
    }

    @Test
    fun successfulShareRefreshNoLongerSaysTheFolderCouldNotOpen() = withModel { model, main, repository ->
        val share = runBlocking { insertBrowsableShare(repository) }
        val refreshStarted = CompletableDeferred<Unit>()
        val releaseRefresh = CompletableDeferred<Unit>()
        var listCalls = 0
        coEvery { anyConstructed<JschSftp>().list("/") } coAnswers {
            when (++listCalls) {
                1 -> emptyList()
                2 -> throw IOException("listing exploded")
                else -> {
                    refreshStarted.complete(Unit)
                    releaseRefresh.await()
                    emptyList()
                }
            }
        }
        runBlocking {
            coEvery { anyConstructed<JschSftp>().home() } returns "/"
            withContext(main) { model.openShareBrowser(share) }
            waitWhileOnMain(main, 10_000) { model.sharePath != "/" || model.shareLoading }
            withContext(main) { model.loadShareDir("/", clearError = false) }
            waitWhileOnMain(main, 10_000) { model.shareLoading || model.shareError == null }
            assertTrue("the failed listing is reported: ${model.shareError}", model.shareError != null)
            withContext(main) { model.loadShareDir("/", clearError = false) }
            withTimeout(10_000) { refreshStarted.await() }
            releaseRefresh.complete(Unit)
            waitWhileOnMain(main, 10_000) { model.shareLoading }
            withContext(main) { model.activeSftpTab = 2 }
        }

        setSftpContent { SftpScreen(model) }

        assertTrue(
            "the opened folder is not reported as unopenable",
            composeTestRule.onAllNodesWithText("Could not open this folder", substring = true).fetchSemanticsNodes().isEmpty(),
        )
        assertTrue(
            "the failed listing's message is gone after the successful refresh",
            composeTestRule.onAllNodesWithText("listing exploded", substring = true).fetchSemanticsNodes().isEmpty(),
        )
        assertTrue(
            "the folder is shown as empty",
            composeTestRule.onAllNodesWithText("Empty folder", substring = true).fetchSemanticsNodes().isNotEmpty(),
        )
    }

    @Test
    fun perEndpointTransferBarDoesNotSumOtherEndpointsBatches() = withModel { model, main, _ ->
        runBlocking {
            withContext(main) {
                model.sftpTransfers.add(
                    SftpTransferItem(
                        serverId = 1, serverName = "host", direction = "Upload", name = "a.bin",
                        remotePath = "/a.bin", bytesTransferred = 1L, totalBytes = 10L,
                    ),
                )
                model.sftpTransfers.add(
                    SftpTransferItem(
                        serverId = -2, serverName = "share", direction = "Upload", name = "b.bin",
                        remotePath = "/b.bin", bytesTransferred = 1L, totalBytes = 20L,
                    ),
                )
                model.beginTransferBatch(3, endpointId = 1)
                model.beginTransferBatch(5, endpointId = -2)
            }
        }

        composeTestRule.setContent {
            MyApplicationTheme { TransferAggregateBar(model, endpointId = 1) }
        }

        assertTrue(
            "one endpoint's bar shows its own batch position, not every endpoint's",
            composeTestRule.onAllNodesWithText("Transferring file 1 of 3", substring = true).fetchSemanticsNodes().isNotEmpty(),
        )
    }

    @Test
    fun fileActionsAreDisabledWhileAnOperationRuns() = withModel { model, main, repository ->
        val serverId = runBlocking {
            repository.insertServer(ServerEntity(name = "Box", host = "127.0.0.1", port = 1, username = "fixture")).toInt()
        }
        val deleteStarted = CompletableDeferred<Unit>()
        val deleteFinish = CompletableDeferred<Unit>()
        runBlocking {
            waitWhileOnMain(main, 10_000) { model.servers.value.none { it.id == serverId } }
            coEvery { anyConstructed<JschSftp>().home() } returns "/"
            coEvery { anyConstructed<JschSftp>().list("/") } returns listOf(SftpFile("a.txt", false, 1L, ""))
            coEvery { anyConstructed<JschSftp>().delete(any(), any()) } coAnswers {
                deleteStarted.complete(Unit)
                deleteFinish.await()
            }
            withContext(main) { model.selectedServerId = serverId }
            withContext(main) { model.loadSftp("/") }.join()
        }

        setFilesContent { SftpFilesTab(model) }

        val file = runBlocking { withContext(main) { model.sftpEntries.single { it.name == "a.txt" } } }
        runBlocking {
            withContext(main) { model.sftpDelete(file) }
            withTimeout(10_000) { deleteStarted.await() }
        }
        try {
            composeTestRule.onNodeWithContentDescription("File options").performClick()
            composeTestRule.onNodeWithTag("sftp.file.edit").assertIsNotEnabled()
            composeTestRule.onNodeWithTag("sftp.file.rename").assertIsNotEnabled()
            composeTestRule.onNodeWithTag("sftp.file.more").performClick()
            composeTestRule.onNodeWithTag("sftp.file.delete").assertIsNotEnabled()
            composeTestRule.onNodeWithTag("sftp.file.compress").assertIsNotEnabled()
        } finally {
            deleteFinish.complete(Unit)
        }
    }

    @Test
    fun fileDownloadIsDisabledWhileATransferRunsOnThisHost() = withModel { model, main, repository ->
        val serverId = runBlocking {
            repository.insertServer(ServerEntity(name = "Box", host = "127.0.0.1", port = 1, username = "fixture")).toInt()
        }
        runBlocking {
            waitWhileOnMain(main, 10_000) { model.servers.value.none { it.id == serverId } }
            coEvery { anyConstructed<JschSftp>().home() } returns "/"
            coEvery { anyConstructed<JschSftp>().list("/") } returns listOf(SftpFile("a.txt", false, 1L, ""))
            withContext(main) { model.selectedServerId = serverId }
            withContext(main) { model.loadSftp("/") }.join()
        }

        setFilesContent { SftpFilesTab(model) }

        composeTestRule.onNodeWithContentDescription("File options").performClick()
        composeTestRule.onNodeWithTag("sftp.file.download").assertIsEnabled()
        runBlocking {
            withContext(main) {
                model.sftpTransfers.add(
                    SftpTransferItem(
                        serverId = serverId, serverName = "Box", direction = "Download", name = "other.txt",
                        remotePath = "/other.txt", status = SftpTransferStatus.InProgress,
                    ),
                )
            }
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("sftp.file.download").assertIsNotEnabled()
    }

    @Test
    fun selectionDownloadIsDisabledWhileATransferRunsOnThisHost() = withModel { model, main, repository ->
        val serverId = runBlocking {
            repository.insertServer(ServerEntity(name = "Box", host = "127.0.0.1", port = 1, username = "fixture")).toInt()
        }
        runBlocking {
            waitWhileOnMain(main, 10_000) { model.servers.value.none { it.id == serverId } }
            coEvery { anyConstructed<JschSftp>().home() } returns "/"
            coEvery { anyConstructed<JschSftp>().list("/") } returns listOf(SftpFile("a.txt", false, 1L, ""))
            withContext(main) { model.selectedServerId = serverId }
            withContext(main) { model.loadSftp("/") }.join()
        }

        setFilesContent { SftpFilesTab(model) }

        runBlocking { withContext(main) { model.sftpSelected.add("a.txt") } }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithContentDescription("Download selected files").assertIsEnabled()
        val item = SftpTransferItem(
            serverId = serverId, serverName = "Box", direction = "Download", name = "other.txt",
            remotePath = "/other.txt", status = SftpTransferStatus.InProgress,
        )
        runBlocking { withContext(main) { model.sftpTransfers.add(item) } }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithContentDescription("Download selected files").assertIsNotEnabled()
        runBlocking {
            withContext(main) {
                model.sftpTransfers.remove(item)
                model.sftpTransfers.add(item.copy(status = SftpTransferStatus.Success))
            }
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithContentDescription("Download selected files").assertIsEnabled()
    }

    private fun setFilesContent(content: @Composable () -> Unit) {
        composeTestRule.setContent {
            MyApplicationTheme {
                CompositionLocalProvider(LocalLifecycleOwner provides AnyThreadLifecycle) { content() }
            }
        }
    }

    private fun setSftpContent(content: @Composable () -> Unit) {
        composeTestRule.setContent {
            MyApplicationTheme {
                CompositionLocalProvider(
                    LocalFullScreenEditorHost provides remember { FullScreenEditorHost() },
                    LocalLifecycleOwner provides AnyThreadLifecycle,
                ) { content() }
            }
        }
    }

    private suspend fun insertBrowsableShare(repository: AppRepository, name: String = "share"): NetworkShareEntity {
        val id = repository.insertNetworkShare(
            NetworkShareEntity(
                name = name, protocol = "SFTP", address = "127.0.0.1", port = 1,
                sharePath = "/", username = "fixture", password = "test-value", anonymous = false,
            ),
        ).toInt()
        return repository.getAllNetworkShares().single { it.id == id }
    }

    private class IdleTransport : SshTransport {
        override fun forgetCredentials(creds: SshCredentials) = Unit
        override suspend fun exec(creds: SshCredentials, command: String, stdin: String?): String = ""
        override suspend fun execStream(creds: SshCredentials, command: String, stdin: String?, onChunk: suspend (String) -> Unit): String = ""
        override suspend fun testConnection(creds: SshCredentials): String? = null
        override suspend fun openShell(creds: SshCredentials, cols: Int, rows: Int, onPhaseChange: ((String) -> Unit)?): TerminalSession =
            error("no terminal is opened here")
    }

    private fun withModel(body: (AppViewModel, CoroutineDispatcher, AppRepository) -> Unit) {
        val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        Dispatchers.setMain(main)
        val store = ViewModelStore()
        mockkConstructor(JschSftp::class)
        val db = AppDatabase.getDatabase(application)
        try {
            val (model, repository) = runBlocking {
                withContext(Dispatchers.IO) { db.clearAllTables() }
                val repository = AppRepository(db)
                val model = withContext(main) { AppViewModel(application, IdleTransport()) }
                store.put("files-states-ui", model)
                every { anyConstructed<JschSftp>().close() } just Runs
                model to repository
            }
            body(model, main, repository)
        } finally {
            runBlocking {
                try {
                    clearViewModelsAndAwaitTerminalJobs(store, main)
                } finally {
                    unmockkConstructor(JschSftp::class)
                    withContext(Dispatchers.IO) { db.clearAllTables() }
                    Dispatchers.resetMain()
                    main.close()
                }
            }
        }
    }
}
