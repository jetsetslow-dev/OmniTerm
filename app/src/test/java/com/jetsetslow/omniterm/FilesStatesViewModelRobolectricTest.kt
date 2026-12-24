package com.jetsetslow.omniterm

import android.app.Application
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.NetworkShareEntity
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.data.SftpFile
import com.jetsetslow.omniterm.data.encodeBookmarkPaths
import com.jetsetslow.omniterm.data.ssh.JschSftp
import com.jetsetslow.omniterm.data.ssh.SshCredentials
import com.jetsetslow.omniterm.data.ssh.SshTransport
import com.jetsetslow.omniterm.data.ssh.TerminalSession
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.SftpTransferItem
import io.mockk.Runs
import io.mockk.coEvery
import io.mockk.every
import io.mockk.just
import io.mockk.mockkConstructor
import io.mockk.spyk
import io.mockk.unmockkConstructor
import java.io.IOException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.Executors

/**
 * Files-tab state guards: a folder change clears the old search, Home keeps the folder it is
 * still showing when the home read fails, the transfer rollup never reports more bytes done than
 * its total, and a starred share folder reloads the Bookmarks list after its write.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@OptIn(ExperimentalCoroutinesApi::class)
class FilesStatesViewModelRobolectricTest {
    @get:Rule val keyStore = TestAndroidKeyStore()

    private val application: Application get() = ApplicationProvider.getApplicationContext()

    @Test
    fun changingShareFolderClearsTheRecursiveSearch() = withModel { model, main, repository ->
        val share = insertBrowsableShare(repository)
        coEvery { anyConstructed<JschSftp>().home() } returns "/"
        coEvery { anyConstructed<JschSftp>().list(any()) } returns emptyList()
        coEvery { anyConstructed<JschSftp>().list("/a") } returns listOf(SftpFile("needle.txt", false, 3L, ""))
        coEvery { anyConstructed<JschSftp>().list("/b") } returns emptyList()

        withContext(main) { model.openShareBrowser(share, startPath = "/a") }
        waitWhileOnMain(main, 10_000) { model.sharePath != "/a" || model.shareLoading }
        withContext(main) {
            model.shareSearchActive = true
            model.shareSearchQuery = "needle"
            model.shareSearchToggleRecursive()
            model.runShareSearch()
        }
        waitWhileOnMain(main, 10_000) { model.shareSearchRunning || model.shareSearchResults == null }
        assertThat(withContext(main) { model.shareSearchResults }).isNotNull()

        withContext(main) { model.loadShareDir("/b") }
        waitWhileOnMain(main, 10_000) { model.sharePath != "/b" || model.shareLoading }

        withContext(main) {
            assertThat(model.shareSearchActive).isFalse()
            assertThat(model.shareSearchResults).isNull()
        }
    }

    @Test
    fun homeKeepsTheFolderItStillShowsWhenTheHomeReadFails() = withModel { model, main, repository ->
        val serverId = repository.insertServer(
            ServerEntity(name = "Box", host = "127.0.0.1", port = 1, username = "fixture"),
        ).toInt()
        waitWhileOnMain(main, 10_000) { model.servers.value.none { it.id == serverId } }
        coEvery { anyConstructed<JschSftp>().home() } returns "/home/fixture"
        coEvery { anyConstructed<JschSftp>().list(any()) } returns emptyList()
        coEvery { anyConstructed<JschSftp>().list("/old") } returns listOf(SftpFile("kept.txt", false, 1L, ""))
        coEvery { anyConstructed<JschSftp>().list("/home/fixture") } throws IOException("home read failed")

        withContext(main) { model.selectedServerId = serverId }
        withContext(main) { model.loadSftp("/old") }.join()
        assertThat(withContext(main) { model.sftpPath }).isEqualTo("/old")

        withContext(main) { model.sftpHome() }
        waitWhileOnMain(main, 10_000) { model.sftpLoading || model.sftpError == null }

        withContext(main) {
            assertThat(model.sftpPath).isEqualTo("/old")
            assertThat(model.sftpEntries.map { it.name }).containsExactly("kept.txt")
        }
    }

    @Test
    fun transferRollupCountsTheSameFilesInDoneAndTotal() = withModel { model, main, _ ->
        withContext(main) {
            model.sftpTransfers.add(
                SftpTransferItem(
                    serverId = 1, serverName = "host", direction = "Upload", name = "unknown.bin",
                    remotePath = "/unknown.bin", bytesTransferred = 12L * 1024 * 1024, totalBytes = 0L,
                ),
            )
            model.sftpTransfers.add(
                SftpTransferItem(
                    serverId = 1, serverName = "host", direction = "Upload", name = "known.bin",
                    remotePath = "/known.bin", bytesTransferred = 2L * 1024 * 1024, totalBytes = 4L * 1024 * 1024,
                ),
            )
        }
        val aggregate = requireNotNull(model.transferAggregate())
        assertThat(aggregate.totalBytes).isEqualTo(4L * 1024 * 1024)
        assertThat(aggregate.bytesTransferred).isEqualTo(2L * 1024 * 1024)
    }

    @Test
    fun starringAShareFolderReloadsBookmarksAfterTheWrite() = withModel { model, main, repository ->
        val browsed = insertBrowsableShare(repository)
        val other = insertBrowsableShare(repository, name = "other")
        repository.insertSetting("share_bookmarks_${other.id}", encodeBookmarkPaths(listOf("/old")))
        coEvery { anyConstructed<JschSftp>().home() } returns "/"
        coEvery { anyConstructed<JschSftp>().list(any()) } returns emptyList()

        withContext(main) { model.openShareBrowser(browsed) }
        waitWhileOnMain(main, 10_000) { model.sharePath != "/" || model.shareLoading }
        // The Bookmarks tab reads before the star's write, the order the race needs.
        withContext(main) { model.loadAllBookmarks() }
        waitWhileOnMain(main, 10_000) { model.allBookmarks.isEmpty() }

        withContext(main) { model.addShareBookmark("/starred") }
        val reloaded = clearsOnMainWithin(main, 5_000) { model.allBookmarks.size < 2 }
        assertThat(reloaded).isTrue()
        assertThat(withContext(main) { model.allBookmarks.map { it.path }}).contains("/starred")
        assertThat(withContext(main) { model.shareBookmarks.toList() }).containsExactly("/starred")
    }

    @Test
    fun aStarThatCouldNotBeSavedIsNotShown() = withModel { model, main, repository ->
        val browsed = insertBrowsableShare(repository)
        coEvery { anyConstructed<JschSftp>().home() } returns "/"
        coEvery { anyConstructed<JschSftp>().list(any()) } returns emptyList()
        withContext(main) { model.openShareBrowser(browsed) }
        waitWhileOnMain(main, 10_000) { model.sharePath != "/" || model.shareLoading }
        failSettingWrite(model, "share_bookmarks_${browsed.id}")

        withContext(main) { model.addShareBookmark("/starred") }
        waitWhileOnMain(main, 5_000) { model.shareError == null }

        withContext(main) {
            assertThat(model.shareError).contains("disk full")
            assertThat(model.shareBookmarks).isEmpty()
            assertThat(model.shareStatus).isNull()
        }
    }

    @Test
    fun anotherSharesSearchResultsAreNotShownUnderTheShareOpenedNext() = withModel { model, main, repository ->
        val first = insertBrowsableShare(repository)
        val second = insertBrowsableShare(repository, name = "other")
        coEvery { anyConstructed<JschSftp>().home() } returns "/"
        coEvery { anyConstructed<JschSftp>().list(any()) } returns listOf(SftpFile("needle.txt", false, 3L, ""))
        withContext(main) { model.openShareBrowser(first) }
        waitWhileOnMain(main, 10_000) { model.sharePath != "/" || model.shareLoading }
        withContext(main) {
            model.shareSearchActive = true
            model.shareSearchQuery = "needle"
            model.shareSearchToggleRecursive()
            model.runShareSearch()
        }
        waitWhileOnMain(main, 10_000) { model.shareSearchResults == null }

        // Even when the second share never answers.
        coEvery { anyConstructed<JschSftp>().home() } throws IOException("second share is down")
        coEvery { anyConstructed<JschSftp>().list(any()) } throws IOException("second share is down")
        withContext(main) {
            model.openShareBrowser(second)
            assertThat(model.shareSearchResults).isNull()
        }
    }

    @Test
    fun aFolderBookmarkThatCouldNotBeSavedIsNotAnnounced() = withModel { model, main, repository ->
        val serverId = repository.insertServer(ServerEntity(name = "Box", host = "127.0.0.1", port = 1, username = "fixture")).toInt()
        waitWhileOnMain(main, 10_000) { model.servers.value.none { it.id == serverId } }
        withContext(main) { model.selectedServerId = serverId }
        failSettingWrite(model, "sftp_bookmarks_$serverId")

        withContext(main) { model.addSftpBookmark("/srv/logs", "logs") }
        waitWhileOnMain(main, 5_000) { model.sftpError == null }

        withContext(main) {
            assertThat(model.sftpError).contains("disk full")
            assertThat(model.sftpBookmarks).isEmpty()
            assertThat(model.sftpStatus).isNull()
        }
    }

    @Test
    fun aShareBookmarkIsRemovedAndAnnouncedOnlyOnceThatIsSaved() = withModel { model, main, repository ->
        val browsed = insertBrowsableShare(repository)
        val key = "share_bookmarks_${browsed.id}"
        repository.insertSetting(key, encodeBookmarkPaths(listOf("/starred", "/other")))
        coEvery { anyConstructed<JschSftp>().home() } returns "/"
        coEvery { anyConstructed<JschSftp>().list(any()) } returns emptyList()
        withContext(main) { model.openShareBrowser(browsed) }
        waitWhileOnMain(main, 10_000) { model.sharePath != "/" || model.shareLoading || model.shareBookmarks.size != 2 }

        withContext(main) { model.removeShareBookmark("/starred") }
        waitWhileOnMain(main, 5_000) { "/starred" in model.shareBookmarks }
        assertThat(repository.getSetting(key)).isEqualTo(encodeBookmarkPaths(listOf("/other")))
        assertThat(clearsOnMainWithin(main, 5_000) { model.shareStatus != "Bookmark removed" }).isTrue()

        withContext(main) { model.shareStatus = null }
        failSettingWrite(model, key)
        withContext(main) { model.removeShareBookmark("/other") }
        assertThat(clearsOnMainWithin(main, 5_000) { model.shareError == null }).isTrue()
        withContext(main) {
            assertThat(model.shareError).contains("disk full")
            assertThat(model.shareBookmarks).containsExactly("/other")
            assertThat(model.shareStatus).isNull()
        }
    }

    @Test
    fun aHostBookmarkThatCouldNotBeRemovedStaysAndSaysSo() = withModel { model, main, repository ->
        val serverId = repository.insertServer(ServerEntity(name = "Box", host = "127.0.0.1", port = 1, username = "fixture")).toInt()
        waitWhileOnMain(main, 10_000) { model.servers.value.none { it.id == serverId } }
        withContext(main) { model.selectedServerId = serverId }
        withContext(main) { model.addSftpBookmark("/srv/logs", "logs") }
        waitWhileOnMain(main, 5_000) { model.sftpStatus == null }
        withContext(main) { model.sftpStatus = null }
        failSettingWrite(model, "sftp_bookmarks_$serverId")

        withContext(main) { model.removeSftpBookmark("/srv/logs") }
        assertThat(clearsOnMainWithin(main, 5_000) { model.sftpError == null }).isTrue()
        withContext(main) {
            assertThat(model.sftpError).contains("disk full")
            assertThat(model.sftpStatus).isNull()
        }
        assertThat(repository.getSetting("sftp_bookmarks_$serverId")).isEqualTo(encodeBookmarkPaths(listOf("/srv/logs")))
    }

    /** Makes the model's writes of the setting [key] fail, as a full disk does. */
    private fun failSettingWrite(model: AppViewModel, key: String) {
        val repositoryField = AppViewModel::class.java.getDeclaredField("repository").apply { isAccessible = true }
        val failing = spyk(repositoryField.get(model) as AppRepository)
        coEvery { failing.insertSetting(key, any()) } throws IOException("disk full")
        repositoryField.set(model, failing)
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

    private fun withModel(body: suspend (AppViewModel, CoroutineDispatcher, AppRepository) -> Unit) = runBlocking {
        val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        Dispatchers.setMain(main)
        val store = ViewModelStore()
        mockkConstructor(JschSftp::class)
        val db = AppDatabase.getDatabase(application)
        try {
            withContext(Dispatchers.IO) { db.clearAllTables() }
            val repository = AppRepository(db)
            val model = withContext(main) { AppViewModel(application, IdleTransport()) }
            store.put("files-states", model)
            every { anyConstructed<JschSftp>().close() } just Runs
            body(model, main, repository)
        } finally {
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
