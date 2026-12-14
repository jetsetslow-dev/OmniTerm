package com.jetsetslow.omniterm

import android.app.Application
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.jcraft.jsch.ChannelSftp
import com.jcraft.jsch.SftpException
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.data.SftpFile
import com.jetsetslow.omniterm.data.shares.RemoteFsClient
import com.jetsetslow.omniterm.data.shares.decodeWebDavSegment
import com.jetsetslow.omniterm.data.ssh.JschSftp
import com.jetsetslow.omniterm.data.ssh.SftpAttrsInfo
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
        /** Listings in WebDAV shape: decoded display name plus the raw encoded segment. */
        var webDavEncodedListings = false
        /** Paths whose delete fails; [onDelete] runs first (the sweep-race seam). */
        var failDeletePaths = mutableSetOf<String>()
        var onDelete: ((String) -> Unit)? = null

        override suspend fun home() = "/"
        override suspend fun list(path: String): List<SftpFile> {
            val prefix = if (path == "/") "/" else "$path/"
            return files.keys.mapNotNull { key ->
                val rest = key.removePrefix(prefix)
                if (key.startsWith(prefix) && rest.isNotEmpty() && '/' !in rest) {
                    if (webDavEncodedListings) {
                        SftpFile(decodeWebDavSegment(rest), false, files[key]!!.size.toLong(), "", encodedName = rest)
                    } else {
                        SftpFile(rest, false, files[key]!!.size.toLong(), "")
                    }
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
            onDelete?.invoke(path)
            if (path in failDeletePaths) throw IOException("delete refused: $path")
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

    /**
     * Round-2 N1: a 198-byte CJK destination embeds TRUNCATED (192 bytes) in its backup name.
     * Listing recovery used to rename the backup to that truncated name even though the real
     * destination stood beside it. Now: the standing long destination makes the aged backup an
     * orphan (deleted); a fresh one is kept; ambiguous/truncated-without-match backups are
     * left listed, untouched — never renamed onto a wrong name.
     */
    @Test
    fun listingRecoveryNeverRenamesALongNameBackupToItsTruncatedEmbeddedName() = withModel { model, _, _ ->
        val nowSeconds = System.currentTimeMillis() / 1000L
        val destName = "界".repeat(66) // 198 UTF-8 bytes
        val backupName = com.jetsetslow.omniterm.data.shares.commitBackupSiblingName(destName, "d".repeat(36))
        val destPath = "/f/$destName"
        val backupPath = "/f/$backupName"

        // Aged backup, destination stands under its LONG name: round-3 correction — a
        // longer prefixed present name is not proof the destination is this backup's, so the
        // backup is listed-and-left, never orphan-swept and never renamed to truncated.
        val fake = CommitFake(mutableMapOf(destPath to "new".toByteArray(), backupPath to "old".toByteArray()))
        val entries = listOf(
            SftpFile(destName, false, 3L, "", nowSeconds),
            SftpFile(backupName, false, 3L, "", nowSeconds - 7_200L),
        )
        val recovered = model.recoverCommitBackups(fake, "/f", entries)
        assertThat(recovered.map { it.name }).containsExactly(destName, backupName)
        assertThat(fake.files.keys).containsExactly(destPath, backupPath)
        assertThat(fake.files[destPath]!!.decodeToString()).isEqualTo("new")

        // Fresh backup: kept listed, still never renamed (the truncated file must not appear).
        val freshFake = CommitFake(mutableMapOf(destPath to "new".toByteArray(), backupPath to "old".toByteArray()))
        val freshEntries = listOf(
            SftpFile(destName, false, 3L, "", nowSeconds),
            SftpFile(backupName, false, 3L, "", nowSeconds - 5L),
        )
        val kept = model.recoverCommitBackups(freshFake, "/f", freshEntries)
        assertThat(kept.map { it.name }).containsExactly(destName, backupName)
        assertThat(freshFake.files.keys).containsExactly(destPath, backupPath)

        // Destination missing, no prefix present, embedded (192 bytes) below the budget:
        // provably whole-enough to resurface — restored to the embedded name (visible,
        // renamable by the user) instead of staying a mystery hidden file forever.
        val lonelyFake = CommitFake(mutableMapOf(backupPath to "old".toByteArray()))
        val lonely = model.recoverCommitBackups(
            lonelyFake, "/f",
            listOf(SftpFile(backupName, false, 3L, "", nowSeconds - 7_200L)),
        )
        val embeddedName = "界".repeat(64)
        assertThat(lonely.map { it.name }).containsExactly(embeddedName)
        assertThat(lonelyFake.files.keys).containsExactly("/f/$embeddedName")
        assertThat(lonelyFake.files["/f/$embeddedName"]!!.decodeToString()).isEqualTo("old")

        // Two present long names share the embedded prefix: ambiguous — left untouched.
        val otherName = "界".repeat(65) + "亩"
        val otherPath = "/f/$otherName"
        val ambFake = CommitFake(
            mutableMapOf(destPath to "new".toByteArray(), otherPath to "x".toByteArray(), backupPath to "old".toByteArray()),
        )
        val ambEntries = listOf(
            SftpFile(destName, false, 3L, "", nowSeconds),
            SftpFile(otherName, false, 1L, "", nowSeconds),
            SftpFile(backupName, false, 3L, "", nowSeconds - 7_200L),
        )
        val ambRecovered = model.recoverCommitBackups(ambFake, "/f", ambEntries)
        assertThat(ambRecovered.map { it.name }).containsExactly(destName, otherName, backupName)
        assertThat(ambFake.files.keys).containsExactly(destPath, otherPath, backupPath)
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

        // Truncated to nothing: a reported size of 0 against a nonempty expectation refuses
        // too (it used to pass as "protocol does not report sizes", committing an empty file
        // over the destination).
        val zero = CommitFake(mutableMapOf(staged to ByteArray(0)))
        val zeroFailure = runCatching { model.verifyStagedSize(zero, staged, expectedBytes = 5L) }.exceptionOrNull()
        assertThat(zeroFailure).isInstanceOf(IOException::class.java)
        assertThat(zeroFailure!!.message).contains("Staged copy shows 0 bytes, expected 5")
        // ...while an empty expected file staged as empty passes.
        model.verifyStagedSize(zero, staged, expectedBytes = 0L)

        // A staged copy that matches its expected size passes, and a missing one refuses.
        val exact = CommitFake(mutableMapOf(staged to "abcde".toByteArray()))
        model.verifyStagedSize(exact, staged, expectedBytes = 5L)
        val missing = CommitFake(mutableMapOf())
        val missingFailure = runCatching { model.verifyStagedSize(missing, staged, expectedBytes = 5L) }.exceptionOrNull()
        assertThat(missingFailure).isInstanceOf(IOException::class.java)
        assertThat(missingFailure!!.message).contains("was not found at the destination before commit")
    }

    /**
     * U2-3: a WebDAV staged sibling's operation path ends in the ENCODED segment
     * (`.my%20notes.txt.omniterm-part-…`) while its listing entry's name is decoded, so the
     * pre-commit size verification must match either form or every save of a name needing
     * encoding fails as "not found". A short encoded staged copy still refuses on size.
     */
    @Test
    fun stagedSizePreVerifyFindsAnEncodedStagedFile() = withModel { model, _, _ ->
        val encodedStaged = "/f/.my%20notes.txt.omniterm-part-staged"
        val exact = CommitFake(mutableMapOf(encodedStaged to "abcde".toByteArray())).apply { webDavEncodedListings = true }
        model.verifyStagedSize(exact, encodedStaged, expectedBytes = 5L)

        val short = CommitFake(mutableMapOf(encodedStaged to "abc".toByteArray())).apply { webDavEncodedListings = true }
        val shortFailure = runCatching { model.verifyStagedSize(short, encodedStaged, expectedBytes = 5L) }.exceptionOrNull()
        assertThat(shortFailure).isInstanceOf(IOException::class.java)
        assertThat(shortFailure!!.message).contains("Staged copy shows 3 bytes, expected 5")
    }

    /** U2-5: the known-staged sweep must find and delete a pending file listed by decoded name. */
    @Test
    fun knownStagedSweepDeletesAnEncodedPendingStagingFile() = withModel { model, _, _ ->
        val encodedKnown = "/f/.my%20notes.txt.omniterm-part-known"
        val fake = CommitFake(mutableMapOf(encodedKnown to "x".toByteArray())).apply { webDavEncodedListings = true }
        val pending = pendingCleanups(model)
        pending.add(encodedKnown)

        val after = model.sweepKnownStagedFiles(fake, "/f", fake.list("/f"))
        assertThat(after.map { it.name }).isEmpty()
        assertThat(fake.files.keys).isEmpty()
        assertThat(pending).doesNotContain(encodedKnown)
    }

    /**
     * U2-5, the leak half: when the sweep's delete FAILS, the pending path must stay pending
     * (the file is still listed, under its decoded name) so the background retry still owns it.
     */
    @Test
    fun knownStagedSweepKeepsAnEncodedPendingPathWhoseDeleteFails() = withModel { model, _, _ ->
        val encodedKnown = "/f/.my%20notes.txt.omniterm-part-known"
        val fake = CommitFake(mutableMapOf(encodedKnown to "x".toByteArray())).apply { webDavEncodedListings = true }
        fake.failDeletePaths.add(encodedKnown)
        val pending = pendingCleanups(model)
        pending.add(encodedKnown)

        val after = model.sweepKnownStagedFiles(fake, "/f", fake.list("/f"))
        assertThat(pending).contains(encodedKnown)
        assertThat(after.map { it.name }).containsExactly(".my notes.txt.omniterm-part-known")
        assertThat(fake.files.keys).containsExactly(encodedKnown)
    }

    @Suppress("UNCHECKED_CAST")
    private fun pendingCleanups(model: AppViewModel): MutableSet<String> =
        AppViewModel::class.java.getDeclaredField("pendingStagedCleanups")
            .apply { isAccessible = true }.get(model) as MutableSet<String>

    /**
     * The known-staged sweep must only drop pending paths that were pending BEFORE its
     * listing: a discard failing concurrently during the sweep adds a new pending path
     * (absent from the sweep's stale listing) — dropping it there lost the only record of
     * a staging file still needing cleanup. Here the concurrent add happens inside the
     * first sweep's delete; the second sweep must still find and delete the new file.
     */
    @Test
    fun knownStagedSweepKeepsPendingPathsAddedDuringTheSweep() = withModel { model, _, _ ->
        val known = "/f/.note.txt.omniterm-part-known"
        val newer = "/f/.note.txt.omniterm-part-newer"
        val fake = CommitFake(mutableMapOf(known to "x".toByteArray(), newer to "y".toByteArray()))
        @Suppress("UNCHECKED_CAST")
        val pending = AppViewModel::class.java.getDeclaredField("pendingStagedCleanups")
            .apply { isAccessible = true }.get(model) as MutableSet<String>
        pending.add(known)
        fake.failDeletePaths.add(known)
        fake.onDelete = { path -> if (path == known) pending.add(newer) }
        val staleListing = fake.list("/f").filter { it.name != newer.substringAfterLast('/') }
        val afterFirst = model.sweepKnownStagedFiles(fake, "/f", staleListing)
        assertThat(afterFirst.map { it.name }).containsExactly(known.substringAfterLast('/'))
        // The newer path survived the first sweep's drop pass: the next listing sweeps it too.
        fake.failDeletePaths.clear()
        fake.onDelete = null
        val afterSecond = model.sweepKnownStagedFiles(fake, "/f", fake.list("/f"))
        assertThat(afterSecond.map { it.name }).isEmpty()
        assertThat(fake.files.keys).isEmpty()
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

    /**
     * A sudo-mode open whose exec reply is base64 of [bytes] (the host-side wrap), behind the
     * sudo marker. [check] asserts on the model afterwards.
     */
    private suspend fun sudoOpenWithBytes(
        bytes: ByteArray,
        check: suspend (AppViewModel) -> Unit,
    ) {
        val encoded = java.util.Base64.getEncoder().encodeToString(bytes)
        val payload = "sudo lecture\n${com.jetsetslow.omniterm.data.RemoteCommands.SUDO_OUTPUT_MARKER}\n$encoded\n"
        withModel(execHook = { command -> if ("base64" in command) payload else null }) { model, main, repository ->
            val id = repository.insertServer(
                ServerEntity(name = "Fixture", host = "127.0.0.1", port = 1, username = "fixture"),
            ).toInt()
            waitWhileOnMain(main, 10_000) { model.servers.value.none { it.id == id } }
            withContext(main) {
                model.selectedServerId = id
                model.sftpSudo = true
            }
            val opened = withContext(main) { model.openSftpFileForEdit(SftpFile("protected.txt", false, bytes.size.toLong(), "")) }
            opened?.join()
            withContext(main) { check(model) }
        }
    }

    @Test
    fun sudoEditorRefusesLatin1BytesBehindBase64() = runBlocking {
        // 0xE9 alone is invalid UTF-8: the lossy exec decode used to open this as replacement
        // characters (always "valid" to the re-encode check) and write them back corrupted.
        sudoOpenWithBytes(byteArrayOf(0x63, 0x61, 0x66, 0xE9.toByte(), 0x0A)) { model ->
            assertThat(model.edittingSftpFile).isNull()
            assertThat(model.sftpError).contains("binary")
        }
    }

    @Test
    fun sudoEditorOpensValidUtf8BehindBase64() = runBlocking {
        val text = "café 界\nsecond line\n"
        sudoOpenWithBytes(text.toByteArray(Charsets.UTF_8)) { model ->
            assertThat(model.sftpError).isNull()
            assertThat(model.edittingSftpFile?.content).isEqualTo(text)
        }
    }

    @Test
    fun sudoEditorRefusesBinaryNulBehindBase64() = runBlocking {
        sudoOpenWithBytes(byteArrayOf(0x61, 0x00, 0x62)) { model ->
            assertThat(model.edittingSftpFile).isNull()
            assertThat(model.sftpError).contains("binary")
        }
    }

    /**
     * Opens [name] in folder /f on a fresh fixture host and returns the editing file. Every
     * JschSftp call the save path may make is stubbed before the host is selected, so the
     * selection-triggered listing answers too.
     */
    private suspend fun openFixtureEditor(
        model: AppViewModel,
        main: kotlinx.coroutines.ExecutorCoroutineDispatcher,
        repository: AppRepository,
        name: String,
    ): SftpFile {
        val id = repository.insertServer(
            ServerEntity(name = "Fixture", host = "127.0.0.1", port = 1, username = "fixture"),
        ).toInt()
        waitWhileOnMain(main, 10_000) { model.servers.value.none { it.id == id } }
        withContext(main) { model.selectedServerId = id }
        withContext(main) { model.loadSftp("/f") }.join()
        val opened = withContext(main) {
            model.openSftpFileForEdit(SftpFile(name, false, 3L, ""))
        }
        opened?.join()
        return checkNotNull(withContext(main) { model.edittingSftpFile })
    }

    private fun stubSaveTransport(content: String, entries: List<SftpFile>) {
        val bytes = content.toByteArray(Charsets.UTF_8)
        coEvery { anyConstructed<JschSftp>().home() } returns "/f"
        coEvery { anyConstructed<JschSftp>().list(any()) } returns entries
        coEvery { anyConstructed<JschSftp>().rename(any(), any(), any()) } returns Unit
        coEvery { anyConstructed<JschSftp>().delete(any(), any()) } returns Unit
        coEvery { anyConstructed<JschSftp>().chmod(any(), any()) } returns Unit
        coEvery { anyConstructed<JschSftp>().chown(any(), any()) } returns Unit
        coEvery { anyConstructed<JschSftp>().chgrp(any(), any()) } returns Unit
        coEvery { anyConstructed<JschSftp>().followedSize(any()) } returns bytes.size.toLong()
        coEvery { anyConstructed<JschSftp>().downloadTo(any(), any(), any()) } coAnswers {
            arg<OutputStream>(1).write(bytes)
            bytes.size.toLong()
        }
    }

    private fun isStage(path: String) = path.contains(".omniterm-part-")

    private fun regular(mode: Int, uid: Int, gid: Int = uid) =
        SftpAttrsInfo(0x8000 or mode, uid = uid, gid = gid, isLink = false, isDir = false, isReg = true)

    private suspend fun saveAndWait(model: AppViewModel, main: kotlinx.coroutines.ExecutorCoroutineDispatcher, file: SftpFile, content: String): Boolean {
        var saved = false
        withContext(main) { model.sftpSaveText(file, content) { saved = true } }
        waitWhileOnMain(main, 10_000) { !saved && model.sftpError == null }
        return saved
    }

    @Test
    fun sftpEditorSaveStagesAnOwnFileWithItsModeAndRenamesItIntoPlace() = withModel(mockSftp = true) { model, main, repository ->
        // Own 0755 file in a writable folder: the new text goes to a stage carrying the
        // original mode, and only a complete, matching stage is renamed over the file. The
        // original is never truncated by an in-place write.
        val content = "edited\n"
        val dest = "/f/deploy.sh"
        val attrs = regular(0b111101101, uid = 1000)
        coEvery { anyConstructed<JschSftp>().readText(any(), any()) } returns "old"
        coEvery { anyConstructed<JschSftp>().lstatAttrs(dest) } returns attrs
        coEvery { anyConstructed<JschSftp>().lstatAttrs(match { isStage(it) }) } returns attrs
        coEvery { anyConstructed<JschSftp>().writeText(any(), any()) } returns content.toByteArray().size.toLong()
        stubSaveTransport(content, listOf(SftpFile("deploy.sh", false, content.length.toLong(), "")))
        val editingFile = openFixtureEditor(model, main, repository, "deploy.sh")
        val saved = saveAndWait(model, main, editingFile, content)
        withContext(main) {
            assertThat(model.sftpError).isNull()
            assertThat(saved).isTrue()
        }
        coVerify(exactly = 1) { anyConstructed<JschSftp>().chmod(match { it.startsWith("/f/.deploy.sh.omniterm-part-") }, 0b111101101) }
        coVerify(exactly = 1) { anyConstructed<JschSftp>().rename(match { it.startsWith("/f/.deploy.sh.omniterm-part-") }, dest, false) }
        coVerify(exactly = 0) { anyConstructed<JschSftp>().writeText(dest, any()) }
    }

    @Test
    fun sftpEditorSaveWritesInPlaceWhenTheStageCannotTakeTheOwner() = withModel(mockSftp = true) { model, main, repository ->
        // Another user's 0600 file: chown of the stage is refused, so the stage would hand
        // the file to the login. It is discarded and never renamed over the file; the last
        // resort is an in-place write, and when the server refuses that too the save fails
        // with the editor still holding the text.
        val content = "edited\n"
        val dest = "/f/.env"
        coEvery { anyConstructed<JschSftp>().readText(any(), any()) } returns "old"
        coEvery { anyConstructed<JschSftp>().lstatAttrs(dest) } returns regular(0b110000000, uid = 1001)
        coEvery { anyConstructed<JschSftp>().lstatAttrs(match { isStage(it) }) } returns regular(0b110000000, uid = 1000)
        coEvery { anyConstructed<JschSftp>().writeText(any(), any()) } coAnswers {
            if (arg<String>(0) == dest) throw IOException("Permission denied")
            arg<String>(1).toByteArray(Charsets.UTF_8).size.toLong()
        }
        stubSaveTransport(content, listOf(SftpFile(".env", false, content.length.toLong(), "")))
        coEvery { anyConstructed<JschSftp>().chown(any(), any()) } throws IOException("Permission denied")
        val editingFile = openFixtureEditor(model, main, repository, ".env")
        val saved = saveAndWait(model, main, editingFile, content)
        withContext(main) {
            assertThat(saved).isFalse()
            assertThat(model.sftpError).isNotNull()
        }
        coVerify(exactly = 0) { anyConstructed<JschSftp>().rename(any(), dest, any()) }
        coVerify(atLeast = 1) { anyConstructed<JschSftp>().delete(match { it.startsWith("/f/..env.omniterm-part-") }, false) }
        coVerify(exactly = 1) { anyConstructed<JschSftp>().writeText(dest, content) }
    }

    @Test
    fun sftpEditorSaveWritesInPlaceWhenTheFolderRefusesTheStage() = withModel(mockSftp = true) { model, main, repository ->
        // A writable file in a folder the login cannot create files in: the stage is refused
        // with SSH_FX_PERMISSION_DENIED, so the file is written in place and nothing is renamed.
        val content = "edited\n"
        val dest = "/f/app.conf"
        coEvery { anyConstructed<JschSftp>().readText(any(), any()) } returns "old"
        coEvery { anyConstructed<JschSftp>().lstatAttrs(dest) } returns regular(0b110100100, uid = 1000)
        coEvery { anyConstructed<JschSftp>().writeText(any(), any()) } coAnswers {
            if (isStage(arg(0))) throw SftpException(ChannelSftp.SSH_FX_PERMISSION_DENIED, "Permission denied")
            arg<String>(1).toByteArray(Charsets.UTF_8).size.toLong()
        }
        stubSaveTransport(content, listOf(SftpFile("app.conf", false, content.length.toLong(), "")))
        val editingFile = openFixtureEditor(model, main, repository, "app.conf")
        val saved = saveAndWait(model, main, editingFile, content)
        withContext(main) {
            assertThat(model.sftpError).isNull()
            assertThat(saved).isTrue()
        }
        coVerify(exactly = 1) { anyConstructed<JschSftp>().writeText(dest, content) }
        coVerify(exactly = 0) { anyConstructed<JschSftp>().rename(any(), any(), any()) }
    }

    @Test
    fun sftpEditorSaveLeavesTheOriginalAloneWhenTheStageUploadDrops() = withModel(mockSftp = true) { model, main, repository ->
        // A dropped connection while the stage uploads is not a reason to write in place:
        // the stage is discarded and the original stays untouched.
        val content = "edited\n"
        val dest = "/f/app.conf"
        coEvery { anyConstructed<JschSftp>().readText(any(), any()) } returns "old"
        coEvery { anyConstructed<JschSftp>().lstatAttrs(dest) } returns regular(0b110100100, uid = 1000)
        coEvery { anyConstructed<JschSftp>().writeText(any(), any()) } coAnswers {
            if (isStage(arg(0))) throw IOException("Connection reset")
            arg<String>(1).toByteArray(Charsets.UTF_8).size.toLong()
        }
        stubSaveTransport(content, listOf(SftpFile("app.conf", false, content.length.toLong(), "")))
        val editingFile = openFixtureEditor(model, main, repository, "app.conf")
        val saved = saveAndWait(model, main, editingFile, content)
        withContext(main) {
            assertThat(saved).isFalse()
            assertThat(model.sftpError).isNotNull()
        }
        coVerify(exactly = 0) { anyConstructed<JschSftp>().writeText(dest, any()) }
        coVerify(exactly = 0) { anyConstructed<JschSftp>().rename(any(), any(), any()) }
    }

    @Test
    fun sftpEditorSaveThroughASymlinkStagesBesideTheTargetAndKeepsTheLink() = withModel(mockSftp = true) { model, main, repository ->
        // Nothing is forced to fail. The link is resolved first, the stage goes beside the
        // target and is renamed over the target; the link is neither written nor replaced.
        // writeText reports lstat's size, which for a link is the length of its target path.
        val content = "edited\n"
        val dest = "/f/sites-enabled/x"
        val target = "/f/sites-available/x"
        val attrs = regular(0b110100100, uid = 1002)
        coEvery { anyConstructed<JschSftp>().readText(any(), any()) } returns "old"
        coEvery { anyConstructed<JschSftp>().lstatAttrs(dest) } returns
            SftpAttrsInfo(0xA000 or 0b111111111, uid = 1000, gid = 1000, isLink = true, isDir = false, isReg = false)
        coEvery { anyConstructed<JschSftp>().lstatAttrs(target) } returns attrs
        coEvery { anyConstructed<JschSftp>().lstatAttrs(match { isStage(it) }) } returns attrs
        coEvery { anyConstructed<JschSftp>().readLinkTarget(dest) } returns target
        coEvery { anyConstructed<JschSftp>().writeText(any(), any()) } coAnswers {
            if (arg<String>(0) == dest) target.length.toLong() else arg<String>(1).toByteArray(Charsets.UTF_8).size.toLong()
        }
        stubSaveTransport(content, listOf(SftpFile("x", false, content.length.toLong(), "")))
        val editingFile = openFixtureEditor(model, main, repository, "x")
        // openFixtureEditor opened /f/x; pin the path this scenario is about.
        withContext(main) { model.edittingSftpFilePath = dest }
        val saved = saveAndWait(model, main, editingFile, content)
        withContext(main) {
            assertThat(model.sftpError).isNull()
            assertThat(saved).isTrue()
        }
        coVerify(exactly = 1) {
            anyConstructed<JschSftp>().rename(match { it.startsWith("/f/sites-available/.x.omniterm-part-") }, target, false)
        }
        coVerify(exactly = 1) {
            anyConstructed<JschSftp>().chmod(match { it.startsWith("/f/sites-available/.x.omniterm-part-") }, 0b110100100)
        }
        coVerify(exactly = 0) { anyConstructed<JschSftp>().rename(any(), dest, any()) }
        coVerify(exactly = 0) { anyConstructed<JschSftp>().writeText(dest, any()) }
    }

    @Test
    fun sftpEditorSaveRefusesWhenTheSelectedHostChangedSinceTheFileWasOpened() = withModel(mockSftp = true) { model, main, repository ->
        // The editor pins its path at open; it must also pin the host. With another host
        // selected at save time, the opened host's content must not be written anywhere.
        val content = "edited\n"
        val dest = "/f/deploy.sh"
        coEvery { anyConstructed<JschSftp>().readText(any(), any()) } returns "old"
        coEvery { anyConstructed<JschSftp>().lstatAttrs(dest) } returns
            regular(0b111101101, uid = 1000)
        coEvery { anyConstructed<JschSftp>().writeText(any(), any()) } returns content.toByteArray().size.toLong()
        stubSaveTransport(content, listOf(SftpFile("deploy.sh", false, content.length.toLong(), "")))
        val editingFile = openFixtureEditor(model, main, repository, "deploy.sh")
        val otherId = repository.insertServer(
            ServerEntity(name = "Other", host = "127.0.0.2", port = 1, username = "fixture"),
        ).toInt()
        waitWhileOnMain(main, 10_000) { model.servers.value.none { it.id == otherId } }
        withContext(main) { model.selectedServerId = otherId }
        var saved = false
        withContext(main) { model.sftpSaveText(editingFile, content) { saved = true } }
        waitWhileOnMain(main, 10_000) { !saved && model.sftpError == null }
        withContext(main) {
            assertThat(saved).isFalse()
            assertThat(model.sftpError).isEqualTo(
                ApplicationProvider.getApplicationContext<Application>().getString(R.string.sftp_save_host_changed, editingFile.name),
            )
        }
        coVerify(exactly = 0) { anyConstructed<JschSftp>().writeText(dest, content) }
    }

    private fun withModel(
        mockSftp: Boolean = false,
        execHook: ((String) -> String?)? = null,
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
            val model = withContext(main) { AppViewModel(application, QuietHosts().apply { this.execHook = execHook }) }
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
