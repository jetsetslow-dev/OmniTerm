package com.jetsetslow.omniterm

import android.app.Application
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.data.SftpFile
import com.jetsetslow.omniterm.data.shares.RemoteFsClient
import com.jetsetslow.omniterm.data.ssh.JschSftp
import com.jetsetslow.omniterm.ui.AppViewModel
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockkConstructor
import io.mockk.unmockkConstructor
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.Executors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Editor-truncation and stage-commit safety at the ViewModel seam: an SFTP file over the editor
 * limit (or binary) is refused instead of opened as a truncated prefix, and a commit whose
 * predecessor died between its renames recovers the hidden ".previous" backup — at commit start
 * and at listing time — while a failed install surfaces its error and restores the original.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class EditorTruncationCommitRecoveryRobolectricTest {

    /** In-memory files with injectable install/restore rename failures, for commit tests. */
    private class CommitFake(val files: MutableMap<String, ByteArray>) : RemoteFsClient {
        var failInstall = false
        var failRestore = false

        override suspend fun home() = "/"
        override suspend fun list(path: String): List<SftpFile> {
            val prefix = if (path == "/") "/" else "$path/"
            return files.keys.mapNotNull { key ->
                val rest = key.removePrefix(prefix)
                if (key.startsWith(prefix) && rest.isNotEmpty() && '/' !in rest) {
                    SftpFile(rest, false, files[key]!!.size.toLong(), "")
                } else {
                    null
                }
            }
        }
        override suspend fun mkdir(path: String) = Unit
        override suspend fun rename(oldPath: String, newPath: String, isDirectory: Boolean) {
            val stagedInstall = ".omniterm-part-" in oldPath && ".previous" !in oldPath
            if (failInstall && stagedInstall) throw IOException("install rename denied")
            if (failRestore && ".previous" in oldPath) throw IOException("restore rename denied")
            files[newPath] = files.remove(oldPath) ?: throw IOException("no such file: $oldPath")
        }
        override suspend fun delete(path: String, isDirectory: Boolean) {
            files.remove(path) ?: throw IOException("no such file: $path")
        }
        override suspend fun downloadTo(path: String, output: OutputStream, onProgress: ((Long, Long) -> Unit)?): Long {
            val bytes = files[path] ?: throw IOException("no such file: $path")
            output.write(bytes)
            return bytes.size.toLong()
        }
        override suspend fun uploadStream(path: String, input: InputStream, totalBytes: Long, onProgress: ((Long, Long) -> Unit)?) {
            files[path] = input.readBytes()
        }
    }

    private val staged = "/f/.note.txt.omniterm-part-staged"
    private val dest = "/f/note.txt"
    private val orphanBackup = "/f/.note.txt.previous.omniterm-part-dead"

    @Test
    fun commitRestoresOrphanedBackupWhenDestinationIsMissingThenInstalls() = withModel { model, _, _ ->
        val fake = CommitFake(mutableMapOf(orphanBackup to "old".toByteArray(), staged to "new".toByteArray()))
        model.commitStagedRemoteFile(fake, staged, dest)
        assertThat(fake.files.keys).containsExactly(dest)
        assertThat(fake.files[dest]!!.decodeToString()).isEqualTo("new")
    }

    @Test
    fun listingRecoveryRenamesOrphanedBackupBackToTheVisibleName() = withModel { model, _, _ ->
        val fake = CommitFake(mutableMapOf(orphanBackup to "old".toByteArray(), "/f/other.txt" to "x".toByteArray()))
        val recovered = model.recoverCommitBackups(fake, "/f", fake.list("/f"))
        assertThat(recovered.map { it.name }).containsExactly("note.txt", "other.txt")
        assertThat(fake.files[dest]!!.decodeToString()).isEqualTo("old")
        assertThat(fake.files.containsKey(orphanBackup)).isFalse()
    }

    @Test
    fun listingDeletesAnAgedOrphanBackupWhoseDestinationStands() = withModel { model, _, _ ->
        val nowSeconds = System.currentTimeMillis() / 1000L
        // The commit landed (dest is present) but its post-install backup delete failed or the
        // process died in between: recovery used to leave this orphan forever (janitor never
        // sweeps backups; recovery only ran when the destination was missing).
        val fake = CommitFake(mutableMapOf(dest to "new".toByteArray(), orphanBackup to "old".toByteArray()))
        val entries = listOf(
            SftpFile("note.txt", false, 3L, "", nowSeconds),
            SftpFile(orphanBackup.substringAfterLast('/'), false, 3L, "", nowSeconds - 7_200L),
        )
        val recovered = model.recoverCommitBackups(fake, "/f", entries)
        assertThat(recovered.map { it.name }).containsExactly("note.txt")
        assertThat(fake.files.containsKey(orphanBackup)).isFalse()
        assertThat(fake.files[dest]!!.decodeToString()).isEqualTo("new")

        // A fresh backup is kept: it may belong to a commit still settling.
        val freshFake = CommitFake(mutableMapOf(dest to "new".toByteArray(), orphanBackup to "old".toByteArray()))
        val freshEntries = listOf(
            SftpFile("note.txt", false, 3L, "", nowSeconds),
            SftpFile(orphanBackup.substringAfterLast('/'), false, 3L, "", nowSeconds - 5L),
        )
        val kept = model.recoverCommitBackups(freshFake, "/f", freshEntries)
        assertThat(kept.map { it.name }).containsExactly("note.txt", orphanBackup.substringAfterLast('/'))
        assertThat(freshFake.files.containsKey(orphanBackup)).isTrue()
    }

    @Test
    fun stagedSizePreVerifyRefusesAShortStagedCopyBeforeAnyCommit() = withModel { model, _, _ ->
        // Staged copy landed short (3 of 5 bytes): the pre-commit check must refuse while the
        // destination still stands — committing it would replace the original with a truncation.
        val short = CommitFake(mutableMapOf(staged to "abc".toByteArray()))
        val shortFailure = runCatching { model.verifyStagedSize(short, staged, expectedBytes = 5L) }.exceptionOrNull()
        assertThat(shortFailure).isInstanceOf(IOException::class.java)
        assertThat(shortFailure!!.message).contains("Staged copy shows 3 bytes, expected 5")
        assertThat(short.files.containsKey(dest)).isFalse()

        // A staged copy that matches its expected size passes, and a missing one refuses.
        val exact = CommitFake(mutableMapOf(staged to "abcde".toByteArray()))
        model.verifyStagedSize(exact, staged, expectedBytes = 5L)
        val missing = CommitFake(mutableMapOf())
        val missingFailure = runCatching { model.verifyStagedSize(missing, staged, expectedBytes = 5L) }.exceptionOrNull()
        assertThat(missingFailure).isInstanceOf(IOException::class.java)
        assertThat(missingFailure!!.message).contains("was not found at the destination before commit")
    }

    @Test
    fun failedInstallRestoresTheBackupAndSurfacesTheError() = withModel { model, _, _ ->
        val fake = CommitFake(mutableMapOf(dest to "old".toByteArray(), staged to "new".toByteArray()))
        fake.failInstall = true
        val failure = runCatching { model.commitStagedRemoteFile(fake, staged, dest) }.exceptionOrNull()
        assertThat(failure).isInstanceOf(IOException::class.java)
        assertThat(failure!!.message).contains("install rename denied")
        assertThat(fake.files[dest]!!.decodeToString()).isEqualTo("old")
        assertThat(fake.files.keys.none { ".omniterm-part-" in it || ".previous" in it }).isTrue()
    }

    @Test
    fun failedInstallAndFailedRestoreSurfaceBothAndKeepTheBackup() = withModel { model, _, _ ->
        val fake = CommitFake(mutableMapOf(dest to "old".toByteArray(), staged to "new".toByteArray()))
        fake.failInstall = true
        fake.failRestore = true
        val failure = runCatching { model.commitStagedRemoteFile(fake, staged, dest) }.exceptionOrNull()
        assertThat(failure).isInstanceOf(IOException::class.java)
        assertThat(failure!!.message).contains("restoring its previous version also failed")
        assertThat(failure.message).contains("hidden backup")
        assertThat(fake.files.containsKey(dest)).isFalse()
        val backup = fake.files.keys.single { ".previous" in it }
        assertThat(fake.files[backup]!!.decodeToString()).isEqualTo("old")
        assertThat(fake.files.containsKey(staged)).isFalse()
    }

    @Test
    fun sftpEditorRefusesContentOverTheLimitInsteadOfOpeningThePrefix() = withModel(mockSftp = true) { model, main, repository ->
        val id = repository.insertServer(
            ServerEntity(name = "Fixture", host = "127.0.0.1", port = 1, username = "fixture"),
        ).toInt()
        waitWhileOnMain(main, 10_000) { model.servers.value.none { it.id == id } }
        coEvery { anyConstructed<JschSftp>().readText(any(), any()) } returns "a".repeat(5 * 1024 * 1024 + 2)
        withContext(main) { model.selectedServerId = id }
        val opened = withContext(main) { model.openSftpFileForEdit(SftpFile("big.txt", false, 1L, "")) }
        opened?.join()
        coVerify(exactly = 1) { anyConstructed<JschSftp>().readText(any(), 5 * 1024 * 1024 + 1) }
        withContext(main) {
            assertThat(model.edittingSftpFile).isNull()
            assertThat(model.sftpError).contains("too large")
        }
    }

    @Test
    fun sftpEditorRefusesAListingThatAlreadyReportsOverTheLimitWithoutReading() = withModel(mockSftp = true) { model, main, repository ->
        val id = repository.insertServer(
            ServerEntity(name = "Fixture", host = "127.0.0.1", port = 1, username = "fixture"),
        ).toInt()
        waitWhileOnMain(main, 10_000) { model.servers.value.none { it.id == id } }
        coEvery { anyConstructed<JschSftp>().readText(any(), any()) } returns "must not be read"
        withContext(main) { model.selectedServerId = id }
        val opened = withContext(main) {
            model.openSftpFileForEdit(SftpFile("big.txt", false, 5L * 1024 * 1024 + 1L, ""))
        }
        opened?.join()
        coVerify(exactly = 0) { anyConstructed<JschSftp>().readText(any(), any()) }
        withContext(main) {
            assertThat(model.edittingSftpFile).isNull()
            assertThat(model.sftpError).contains("too large")
        }
    }

    @Test
    fun sftpEditorRefusesBinaryContent() = withModel(mockSftp = true) { model, main, repository ->
        val id = repository.insertServer(
            ServerEntity(name = "Fixture", host = "127.0.0.1", port = 1, username = "fixture"),
        ).toInt()
        waitWhileOnMain(main, 10_000) { model.servers.value.none { it.id == id } }
        coEvery { anyConstructed<JschSftp>().readText(any(), any()) } returns "before\u0000after"
        withContext(main) { model.selectedServerId = id }
        val opened = withContext(main) { model.openSftpFileForEdit(SftpFile("blob.bin", false, 12L, "")) }
        opened?.join()
        withContext(main) {
            assertThat(model.edittingSftpFile).isNull()
            assertThat(model.sftpError).contains("binary")
        }
    }

    private fun withModel(
        mockSftp: Boolean = false,
        block: suspend (AppViewModel, kotlinx.coroutines.ExecutorCoroutineDispatcher, AppRepository) -> Unit,
    ) = runBlocking {
        if (mockSftp) mockkConstructor(JschSftp::class)
        val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        Dispatchers.setMain(main)
        val store = ViewModelStore()
        try {
            val application = ApplicationProvider.getApplicationContext<Application>()
            val db = AppDatabase.getDatabase(application)
            withContext(Dispatchers.IO) { db.clearAllTables() }
            val repository = AppRepository(db)
            val model = withContext(main) { AppViewModel(application, QuietHosts()) }
            store.put("editor-commit", model)
            block(model, main, repository)
        } finally {
            try {
                clearViewModelsAndAwaitTerminalJobs(store, main)
            } finally {
                if (mockSftp) unmockkConstructor(JschSftp::class)
                Dispatchers.resetMain()
                main.close()
            }
        }
    }
}
