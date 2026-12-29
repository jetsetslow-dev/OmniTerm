package com.jetsetslow.omniterm

import android.app.Application
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.billing.UnlockState
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.CredentialProfileEntity
import com.jetsetslow.omniterm.data.NetworkShareEntity
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.data.SftpFile
import com.jetsetslow.omniterm.data.RemoteCommands
import com.jetsetslow.omniterm.data.decodeBookmarkPaths
import com.jetsetslow.omniterm.data.encodeBookmarkPaths
import com.jetsetslow.omniterm.data.shares.RemoteFsClient
import com.jetsetslow.omniterm.data.shares.decodeWebDavSegment
import com.jetsetslow.omniterm.data.ssh.SshCredentials
import com.jetsetslow.omniterm.data.ssh.SshTransport
import com.jetsetslow.omniterm.data.ssh.TerminalSession
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.NestedOverwriteCount
import com.jetsetslow.omniterm.ui.SftpTransferItem
import com.jetsetslow.omniterm.ui.SftpTransferStatus
import com.jetsetslow.omniterm.ui.TRANSFER_CANCELLED_AFTER_LANDING_MESSAGE
import com.jetsetslow.omniterm.ui.TRANSFER_CANCELLED_MESSAGE
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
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
 * Share integrity guards: a share whose linked credential profile is gone (or is an SSH key
 * profile on a non-SFTP share) fails with its reason on screen instead of silently signing in
 * as guest/anonymous, and a cross-endpoint copy whose source ends early, whose destination
 * folder cannot be created, or whose source tree cannot be deleted after a move fails loudly
 * instead of committing a truncated file or reporting "Copied/Moved".
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@OptIn(ExperimentalCoroutinesApi::class)
class ShareIntegrityRobolectricTest {
    @get:Rule val keyStore = TestAndroidKeyStore()

    private val application: Application get() = ApplicationProvider.getApplicationContext()

    @Test
    fun missingProfileShareDoesNotFallBackToGuest() = withModel { model, main, repository ->
        // A deleted profile id: browse must surface the credential error, not try the share's
        // empty inline creds (SMB guest / FTP anonymous / WebDAV no auth).
        val danglingId = repository.insertNetworkShare(
            NetworkShareEntity(
                name = "dangling", protocol = "SMB", address = "192.0.2.9", port = 445, sharePath = "media",
                username = "", password = "", authProfileId = 999, anonymous = false,
            ),
        ).toInt()
        val dangling = repository.getAllNetworkShares().single { it.id == danglingId }
        withContext(main) { model.openShareBrowser(dangling) }
        waitWhileOnMain(main, 10_000) { model.shareError == null }
        assertTrue("dangling profile error: ${model.shareError}", model.shareError.orEmpty().contains("no longer exists"))
        assertTrue("no listing came from a guest fallback", model.shareEntries.isEmpty())
        withContext(main) { model.closeShareBrowser() }

        // An SSH key profile linked to an SMB share resolves to an empty password today; it
        // must be an explicit error too.
        val keyProfileId = repository.insertProfile(
            CredentialProfileEntity(profileName = "lab-key", username = "alice", authType = "key", password = null, keyAlias = "lab"),
        ).toInt()
        val keyShareId = repository.insertNetworkShare(
            NetworkShareEntity(
                name = "keyed", protocol = "SMB", address = "192.0.2.10", port = 445, sharePath = "media",
                username = "", password = "", authProfileId = keyProfileId, anonymous = false,
            ),
        ).toInt()
        val keyShare = repository.getAllNetworkShares().single { it.id == keyShareId }
        withContext(main) { model.openShareBrowser(keyShare) }
        waitWhileOnMain(main, 10_000) { model.shareError == null }
        val keyError = model.shareError.orEmpty()
        assertTrue("key profile error: $keyError", keyError.contains("SSH key profile") && keyError.contains("SMB"))
        assertTrue("no listing came from an empty-password fallback", model.shareEntries.isEmpty())
    }

    @Test
    fun streamCopyWithUnknownSizeFailsWhenTheSourceEndsEarly() = withModel { model, _, _ ->
        val src = FakeFsClient(
            files = mutableMapOf("/src/big.bin" to ByteArray(100) { it.toByte() }),
            dirs = mutableSetOf("/", "/src"),
        )
        src.truncateDownloadsTo = 3
        val dest = FakeFsClient(dirs = mutableSetOf("/", "/dest"))

        // The clipboard listing reported no size for this file; the source re-state after the
        // copy does. A download leg that returns short without throwing must fail here — the
        // caller commits only on a normal return, so nothing is committed.
        val failure = runCatching {
            model.streamCopyBetween(src, "/src/big.bin", dest, "/dest/.big.bin.omniterm-part-test", expectedSize = 0L, transferId = "integrity-eof")
        }.exceptionOrNull()
        assertTrue("expected an ended-early failure, got $failure", failure is IOException)
        assertTrue("failure: ${failure?.message}", failure?.message.orEmpty().contains("ended early"))
        assertFalse("the destination file must not be committed", dest.files.containsKey("/dest/big.bin"))
    }

    @Test
    fun streamCopyWithUnknownSizeSucceedsWhenTheSourceRestatesTheTransferredCount() = withModel { model, _, _ ->
        val payload = "hello".toByteArray()
        val src = FakeFsClient(files = mutableMapOf("/src/note.txt" to payload), dirs = mutableSetOf("/", "/src"))
        val dest = FakeFsClient(dirs = mutableSetOf("/", "/dest"))

        val copied = model.streamCopyBetween(
            src, "/src/note.txt", dest, "/dest/.note.txt.omniterm-part-test", expectedSize = 0L, transferId = "integrity-ok",
        )
        assertEquals(payload.size.toLong(), copied)
        assertEquals(payload.size.toLong(), dest.files["/dest/.note.txt.omniterm-part-test"]?.size?.toLong())
    }

    @Test
    fun folderCopyWithUnknownSizeEndsEarlyAndCommitsNothing() = withModel { model, _, _ ->
        val src = FakeFsClient(
            files = mutableMapOf("/src/big.bin" to ByteArray(100) { it.toByte() }),
            dirs = mutableSetOf("/", "/src"),
        )
        src.truncateDownloadsTo = 3
        // The listing copyTreeBetween walks reports no size; the re-state inside the copy does.
        src.zeroSizeFirstListOf = "/src"
        val dest = FakeFsClient(dirs = mutableSetOf("/"))

        val failure = runCatching {
            model.copyTreeBetween(src, "/src", dest, "/dest", "src", "dest", isMove = false)
        }.exceptionOrNull()
        assertTrue("expected the folder copy to fail, got $failure", failure is IOException)
        assertTrue("failure: ${failure?.message}", failure?.message.orEmpty().contains("ended early"))
        assertFalse("no committed file at the destination", dest.files.containsKey("/dest/big.bin"))
        assertTrue("the staged file is discarded too: ${dest.files.keys}", dest.files.keys.none { it.contains("big.bin") })
    }

    @Test
    fun folderCopyFailsWhenTheDestinationFolderCannotBeCreated() = withModel { model, _, _ ->
        val src = FakeFsClient(
            files = mutableMapOf("/src/big.bin" to ByteArray(4)),
            dirs = mutableSetOf("/", "/src"),
        )
        val dest = FakeFsClient(dirs = mutableSetOf("/"))
        dest.failMkdirPaths = setOf("/dest")

        val failure = runCatching {
            model.copyTreeBetween(src, "/src", dest, "/dest", "src", "dest", isMove = false)
        }.exceptionOrNull()
        assertTrue("expected a mkdir failure, got $failure", failure is IOException)
        assertTrue("failure: ${failure?.message}", failure?.message.orEmpty().contains("Could not create destination folder"))
        assertTrue("nothing streamed into the void", dest.files.isEmpty())

        // An empty tree whose mkdir fails must fail too, not report a copy of nothing.
        val emptySrc = FakeFsClient(dirs = mutableSetOf("/", "/empty"))
        val emptyFailure = runCatching {
            model.copyTreeBetween(emptySrc, "/empty", dest, "/dest", "empty", "dest", isMove = false)
        }.exceptionOrNull()
        assertTrue("expected the empty folder copy to fail, got $emptyFailure", emptyFailure is IOException)
    }

    /**
     * U2-1: a nested entry whose decoded name escapes its folder (`../evil.txt` from a hostile
     * SFTP/WebDAV listing) must never be joined into a destination path: to a non-encoded
     * destination it is skipped and reported, while the folder's real contents still copy.
     */
    @Test
    fun folderCopySkipsEntriesWhoseDecodedNameEscapesTheDestinationFolder() = withModel { model, _, _ ->
        val src = FakeFsClient(
            files = mutableMapOf(
                "/src/ok.txt" to "ok".toByteArray(),
                "/src/../evil.txt" to "evil".toByteArray(),
            ),
            dirs = mutableSetOf("/", "/src"),
        )
        src.phantomEntries["/src"] = listOf(
            SftpFile(name = "../evil.txt", isDirectory = false, size = 4L, modDate = ""),
            SftpFile(name = "../evilDir", isDirectory = true, size = 0L, modDate = ""),
        )
        val dest = FakeFsClient(dirs = mutableSetOf("/"))
        val skipped = mutableListOf<String>()
        val skippedUnsafe = mutableListOf<String>()

        val copied = model.copyTreeBetween(
            src, "/src", dest, "/dest", "src", "dest", isMove = false,
            onSkippedLink = { skipped += it },
            onSkippedUnsafeName = { skippedUnsafe += it },
        )
        assertEquals(1, copied)
        assertEquals(setOf("/dest/ok.txt"), dest.files.keys)
        assertEquals(setOf("/src/../evil.txt", "/src/../evilDir"), skippedUnsafe.toSet())
        assertTrue("nothing arrives on the link reporter: $skipped", skipped.isEmpty())
        assertFalse("escaping folder never created", dest.dirs.contains("/dest/../evilDir"))
    }

    /** U2-1 with no skip reporter: the copy fails loudly instead of writing outside `/dest`. */
    @Test
    fun folderCopyWithoutASkipReporterFailsOnAnEscapingEntry() = withModel { model, _, _ ->
        val src = FakeFsClient(
            files = mutableMapOf("/src/../evil.txt" to "evil".toByteArray()),
            dirs = mutableSetOf("/", "/src"),
        )
        src.phantomEntries["/src"] = listOf(
            SftpFile(name = "../evil.txt", isDirectory = false, size = 4L, modDate = ""),
        )
        val dest = FakeFsClient(dirs = mutableSetOf("/"))

        val failure = runCatching {
            model.copyTreeBetween(src, "/src", dest, "/dest", "src", "dest", isMove = false)
        }.exceptionOrNull()
        assertTrue("expected an escaping-entry failure, got $failure", failure is IOException)
        assertTrue("failure names the escape: ${failure?.message}", failure?.message.orEmpty().contains("escapes"))
        assertTrue("nothing written outside the destination: ${dest.files.keys}", dest.files.keys.none { ".." in it })
    }

    /**
     * U2-1: a hostile WebDAV listing's dot segments (`%2E%2E`, `.%2e`, `..%2Fevil`) decode to
     * names that escape the folder, and OkHttp's addEncodedPathSegment turns `%2E%2E` back into
     * `..` on the wire — they are skipped even when the destination carries encoded segments.
     */
    @Test
    fun folderCopySkipsEncodedDotNamesEvenToAnEncodedDestination() = withModel { model, _, _ ->
        val src = FakeFsClient(
            files = mutableMapOf(
                "/src/%2E%2E" to "dotdot".toByteArray(),
                "/src/.%2e" to "dotdot2".toByteArray(),
                "/src/..%2Fevil" to "evil".toByteArray(),
                "/src/ok.txt" to "ok".toByteArray(),
            ),
            dirs = mutableSetOf("/", "/src"),
        )
        src.webDavEncodedListings = true
        val dest = FakeFsClient(dirs = mutableSetOf("/"))
        dest.encodedSegments = true
        dest.webDavEncodedListings = true
        val skipped = mutableListOf<String>()
        val skippedUnsafe = mutableListOf<String>()

        val copied = model.copyTreeBetween(
            src, "/src", dest, "/dest", "src", "dest", isMove = false,
            onSkippedLink = { skipped += it },
            onSkippedUnsafeName = { skippedUnsafe += it },
        )
        assertEquals(1, copied)
        assertEquals(setOf("/dest/ok.txt"), dest.files.keys)
        assertEquals(setOf("/src/%2E%2E", "/src/.%2e", "/src/..%2Fevil"), skippedUnsafe.toSet())
        assertTrue("nothing arrives on the link reporter: $skipped", skipped.isEmpty())
    }

    /** U2-5: the unknown-size source re-state must find a WebDAV-shaped (encoded-name) entry. */
    @Test
    fun streamCopyWithUnknownSizeFailsWhenTheSourceEndsEarlyWithAnEncodedName() = withModel { model, _, _ ->
        val src = FakeFsClient(
            files = mutableMapOf("/src/a%20b.txt" to "hello".toByteArray()),
            dirs = mutableSetOf("/", "/src"),
        )
        src.webDavEncodedListings = true
        src.truncateDownloadsTo = 3
        val dest = FakeFsClient(dirs = mutableSetOf("/", "/dest"))

        val failure = runCatching {
            model.streamCopyBetween(src, "/src/a%20b.txt", dest, "/dest/.a%20b.omniterm-part-test", expectedSize = 0L, transferId = "integrity-encoded-src")
        }.exceptionOrNull()
        assertTrue("expected an ended-early failure, got $failure", failure is IOException)
        assertTrue("failure: ${failure?.message}", failure?.message.orEmpty().contains("ended early"))
    }

    /** U2-5: the destination-size check must find a staged file listed under its decoded name. */
    @Test
    fun streamCopyFailsWhenTheDestinationLandsShortUnderAnEncodedName() = withModel { model, _, _ ->
        val src = FakeFsClient(
            files = mutableMapOf("/src/note.txt" to "hello".toByteArray()),
            dirs = mutableSetOf("/", "/src"),
        )
        val dest = FakeFsClient(dirs = mutableSetOf("/", "/dest"))
        dest.webDavEncodedListings = true
        dest.truncateUploadsTo = 3

        val failure = runCatching {
            model.streamCopyBetween(src, "/src/note.txt", dest, "/dest/.a%20b.omniterm-part-test", expectedSize = 5L, transferId = "integrity-encoded-dest")
        }.exceptionOrNull()
        assertTrue("expected a short-at-destination failure, got $failure", failure is IOException)
        assertTrue("failure: ${failure?.message}", failure?.message.orEmpty().contains("short at the destination"))
    }

    /** U2-5: merging into an existing WebDAV folder named with an encoded segment must succeed. */
    @Test
    fun folderCopyMergesIntoAnExistingEncodedDestinationFolder() = withModel { model, _, _ ->
        val src = FakeFsClient(dirs = mutableSetOf("/", "/src"))
        val dest = FakeFsClient(dirs = mutableSetOf("/", "/My%20Folder"))
        dest.webDavEncodedListings = true
        // MKCOL on an existing collection is refused (405-style), as real WebDAV servers do.
        dest.failMkdirPaths = setOf("/My%20Folder")

        val copied = model.copyTreeBetween(src, "/src", dest, "/My%20Folder", "src", "My Folder", isMove = false)
        assertEquals(0, copied)
    }

    /**
     * U2-5: the destination folder listed under a different spelling of its segment
     * (`50% off` against the operation's `50%25 off`) is still found when MKCOL refuses the
     * existing collection, so the copy merges instead of failing "Could not create
     * destination folder".
     */
    @Test
    fun folderCopyMergesIntoAnExistingWebDavFolderListedInADifferentSpelling() = withModel { model, _, _ ->
        val src = FakeFsClient(dirs = mutableSetOf("/", "/src"))
        val dest = FakeFsClient(dirs = mutableSetOf("/"))
        dest.phantomEntries["/"] = listOf(
            SftpFile(name = "50% off", isDirectory = true, size = 0L, modDate = "", encodedName = "50%25%20off"),
        )
        // MKCOL on an existing collection is refused (405-style), as real WebDAV servers do.
        dest.failMkdirPaths = setOf("/50%25 off")

        val copied = model.copyTreeBetween(src, "/src", dest, "/50%25 off", "src", "50% off", isMove = false)
        assertEquals(0, copied)
    }

    @Test
    fun deleteTreeReportsTheEntriesItCouldNotDelete() = withModel { model, _, _ ->
        val src = FakeFsClient(
            files = mutableMapOf("/src/a.txt" to ByteArray(1), "/src/sub/b.txt" to ByteArray(1)),
            dirs = mutableSetOf("/", "/src", "/src/sub"),
        )
        src.failDeletePaths = setOf("/src/sub/b.txt")

        val failure = runCatching { model.deleteTree(src, "/src") }.exceptionOrNull()
        assertTrue("expected a delete failure, got $failure", failure is IOException)
        assertTrue("failure names the entry: ${failure?.message}", failure?.message.orEmpty().contains("/src/sub/b.txt"))
        assertFalse("entries that could be deleted still are", src.files.containsKey("/src/a.txt"))
        assertTrue("the undeletable entry is still there", src.files.containsKey("/src/sub/b.txt"))
    }

    @Test
    fun folderDeleteRemovesTheWholeTreeAndASymlinkIsUnlinkedOnly() = withModel { model, _, _ ->
        val client = FakeFsClient(
            files = mutableMapOf(
                "/src/a.txt" to ByteArray(1),
                "/src/sub/b.txt" to ByteArray(1),
                "/target/keep.txt" to ByteArray(1),
            ),
            dirs = mutableSetOf("/", "/src", "/src/sub", "/target"),
            links = mutableMapOf("/src/dirlink" to "/target"),
        )

        // A folder delete takes its contents with it (the dialog promises exactly that).
        val srcEntry = client.list("/").single { it.name == "src" }
        model.deleteEntry(client, "/src", srcEntry)
        assertTrue("the tree is gone", client.files.isEmpty() || client.files.keys.none { it.startsWith("/src/") })
        assertFalse("the folder itself is gone", "/src" in client.dirs)
        assertFalse("the subfolder is gone", "/src/sub" in client.dirs)
        assertTrue("the link target's contents were not touched", client.files.containsKey("/target/keep.txt"))

        // Deleting a link-to-folder deletes the link only.
        val client2 = FakeFsClient(
            files = mutableMapOf("/target/keep.txt" to ByteArray(1)),
            dirs = mutableSetOf("/", "/target"),
            links = mutableMapOf("/linkdir" to "/target"),
        )
        val linkEntry = client2.list("/").single { it.name == "linkdir" }
        assertTrue(linkEntry.isSymbolicLink)
        model.deleteEntry(client2, "/linkdir", linkEntry)
        assertFalse("the link is gone", client2.links.containsKey("/linkdir"))
        assertTrue("the target file survives", client2.files.containsKey("/target/keep.txt"))
        assertTrue("the target folder survives", "/target" in client2.dirs)
    }

    @Test
    fun deleteTreeDoesNotDescendIntoALinkedFolder() = withModel { model, _, _ ->
        val client = FakeFsClient(
            files = mutableMapOf("/src/real.txt" to ByteArray(1), "/target/keep.txt" to ByteArray(1)),
            dirs = mutableSetOf("/", "/src", "/target"),
            links = mutableMapOf("/src/dirlink" to "/target"),
        )
        // Even reported with the directory flag (SMB-style), the link is unlinked, not walked.
        client.linkToDirReportsDirectory = true
        model.deleteTree(client, "/src")
        assertFalse("the link is unlinked", client.links.containsKey("/src/dirlink"))
        assertFalse("the real file is deleted", client.files.containsKey("/src/real.txt"))
        assertTrue("the target's file was never walked into", client.files.containsKey("/target/keep.txt"))
        assertFalse("the containing folder is deleted", "/src" in client.dirs)
    }

    @Test
    fun crossCopyLinkToFileCopiesContentAndLinkToFolderIsSkippedAndReported() = withModel { model, _, _ ->
        val src = FakeFsClient(
            files = mutableMapOf(
                "/src/target.txt" to "hello".toByteArray(),
                "/targetdir/inside.txt" to ByteArray(3),
            ),
            dirs = mutableSetOf("/", "/src", "/targetdir"),
            links = mutableMapOf(
                "/src/link.txt" to "/src/target.txt",
                "/src/dirlink" to "/targetdir",
            ),
        )
        val dest = FakeFsClient(dirs = mutableSetOf("/"))
        val skipped = mutableListOf<String>()

        val copied = model.copyTreeBetween(
            src, "/src", dest, "/dest", "src", "dest", isMove = false,
            onSkippedLink = { skipped += it },
        )
        assertEquals(listOf("/src/dirlink"), skipped)
        assertEquals(2, copied)  // target.txt + link.txt's content; the folder link added none
        assertEquals("hello", dest.files["/dest/link.txt"]?.decodeToString())
        assertFalse("nothing was copied out of the linked folder", dest.files.keys.any { it.contains("inside") })

        // Without a skip reporter, the folder link fails the copy loudly instead of silently.
        val dest2 = FakeFsClient(dirs = mutableSetOf("/"))
        val failure = runCatching {
            model.copyTreeBetween(src, "/src", dest2, "/dest", "src", "dest", isMove = false)
        }.exceptionOrNull()
        assertTrue("expected a folder-link failure, got $failure", failure is IOException)
        assertTrue("failure: ${failure?.message}", failure?.message.orEmpty().contains("symbolic link to a folder"))
    }

    @Test
    fun cancelAllStopsTheQueuedFilesOfARunningTreeCopy() = withModel { model, main, _ ->
        val src = FakeFsClient(
            files = mutableMapOf(
                "/src/a.txt" to ByteArray(2),
                "/src/b.txt" to ByteArray(2),
                "/src/c.txt" to ByteArray(2),
            ),
            dirs = mutableSetOf("/", "/src"),
        )
        val dest = FakeFsClient(dirs = mutableSetOf("/"))
        var downloads = 0
        src.onDownload = {
            downloads++
            if (downloads == 1) {
                // The user taps Cancel all while the first file streams.
                model.cancelAllRunningTransfers()
            }
        }
        val batchId = withContext(main) { model.beginTransferBatch(3) }
        val failure = runCatching {
            model.copyTreeBetween(
                src, "/src", dest, "/dest", "src", "dest", isMove = false, batchId = batchId,
            )
        }.exceptionOrNull()
        assertTrue("expected the tree copy to abort, got $failure", failure != null)
        assertTrue("failure: ${failure?.message}", failure?.message.orEmpty().contains("cancelled", ignoreCase = true))
        assertEquals("the in-flight file was cancelled and no queued file ever started", 1, downloads)
        assertTrue("nothing was committed at the destination: ${dest.files.keys}", dest.files.isEmpty())

        // A batch begun after the cancel is unaffected; the cancelled one stays cancelled.
        val freshBatch = withContext(main) { model.beginTransferBatch(1) }
        assertFalse(model.isTransferBatchCancelled(freshBatch))
        assertTrue(model.isTransferBatchCancelled(batchId))
    }

    @Test
    fun doubleTapRetryClaimsOnceAndClearsTheOldRowSynchronously() = withModel { model, main, _ ->
        withContext(main) {
            model.sftpTransfers.add(
                SftpTransferItem(
                    serverId = 7, serverName = "host", direction = "Upload", name = "f.txt",
                    remotePath = "/f.txt", status = SftpTransferStatus.Failure,
                    retryable = true, sourceUri = "content://test/f.txt",
                ),
            )
            // The same stale snapshot a double-tap passes twice before recomposition.
            val snapshot = model.sftpTransfers.single()
            assertTrue(model.claimSftpTransferRetry(snapshot))
            assertFalse("the old row lost Retry on the first tap", model.sftpTransfers.single().retryable)
            assertFalse("the second tap of the same snapshot claims nothing", model.claimSftpTransferRetry(snapshot))
            model.retrySftpTransfer(snapshot)
            model.retrySftpTransfer(snapshot)
            assertEquals("no parallel retry rows were launched", 1, model.sftpTransfers.size)
        }
    }

    @Test
    fun nestedOverwriteCountSeesInsideFoldersAndReportsTruncation() = withModel { model, _, _ ->
        val src = FakeFsClient(
            files = mutableMapOf(
                "/src/a.txt" to ByteArray(1),
                "/src/sub/b.txt" to ByteArray(1),
                "/src/sub/c.txt" to ByteArray(1),
                "/src/new/d.txt" to ByteArray(1),
            ),
            dirs = mutableSetOf("/", "/src", "/src/sub", "/src/new"),
        )
        val dest = FakeFsClient(
            files = mutableMapOf(
                "/dest/a.txt" to ByteArray(1),
                "/dest/sub/b.txt" to ByteArray(1),
                "/dest/sub/e.txt" to ByteArray(1),
            ),
            dirs = mutableSetOf("/", "/dest", "/dest/sub"),
        )
        val counted = model.countNestedFileOverwrites(src, "/src", dest, "/dest")
        assertEquals(NestedOverwriteCount(2), counted)

        val truncated = model.countNestedFileOverwrites(src, "/src", dest, "/dest", maxEntries = 1)
        assertTrue("a spent budget is reported, not silently partial", truncated.truncated)
    }

    @Test
    fun profileMintingDeduplicatesEnforcesTheLimitAndLeavesNoOrphan() = withModel { model, main, repository ->
        fun shareNamed(name: String, password: String) = NetworkShareEntity(
            name = name, protocol = "FTP", address = "192.0.2.5", port = 21,
            username = "alice", password = password, anonymous = false,
        )

        val saved1 = model.persistNetworkShare(shareNamed("one", "pw-one")) { }
        assertTrue("first save persists", saved1 != null)
        val profileId = saved1!!.authProfileId
        assertTrue("a profile was minted and linked", profileId != null)
        assertEquals(1, repository.getAllProfiles().size)

        val saved2 = model.persistNetworkShare(shareNamed("two", "pw-one")) { }
        assertEquals("the same credentials reuse the profile", profileId, saved2?.authProfileId)
        assertEquals("no second profile was minted", 1, repository.getAllProfiles().size)
        assertEquals(2, repository.getAllNetworkShares().size)

        // At the free-build limit (one credential method), a new password cannot mint — and
        // the share that needed it is not saved either.
        withContext(main) { model.updateLicenseEntitlement(enabled = true, unlock = UnlockState.CONFIRMED_NONE) }
        var limitError: String? = null
        val saved3 = model.persistNetworkShare(shareNamed("three", "pw-other")) { limitError = it }
        assertTrue("the over-limit save is refused", saved3 == null)
        assertTrue("refusal: $limitError", limitError.orEmpty().contains("authentication"))
        assertEquals("no orphan profile from the refused save", 1, repository.getAllProfiles().size)
        assertEquals("and no half-saved share", 2, repository.getAllNetworkShares().size)
    }

    @Test
    fun availabilityWrongPasswordIsOfflineAndCustomPortZeroIsUnknown() = withModel { model, main, repository ->
        // A fake FTP server that answers the greeting, then refuses the login: a TCP-only
        // check would call this share online; the authenticated probe must not.
        val serverSocket = java.net.ServerSocket(0)
        val serverThread = Thread {
            try {
                while (!serverSocket.isClosed) {
                    val socket = serverSocket.accept()
                    socket.use { conn ->
                        val out = conn.getOutputStream()
                        out.write("220 FakeFTP ready\r\n".toByteArray()); out.flush()
                        val reader = conn.getInputStream().bufferedReader()
                        reader.readLine()  // USER alice
                        out.write("530 Login incorrect\r\n".toByteArray()); out.flush()
                        runCatching { reader.readLine() }
                    }
                }
            } catch (e: Exception) {
                // socket closed at test end
            }
        }
        serverThread.isDaemon = true
        serverThread.start()
        try {
            val ftpId = repository.insertNetworkShare(
                NetworkShareEntity(
                    name = "fakeftp", protocol = "FTP", address = "127.0.0.1",
                    port = serverSocket.localPort, username = "alice", password = "wrong",
                    anonymous = false,
                ),
            ).toInt()
            val ftpShare = repository.getAllNetworkShares().single { it.id == ftpId }
            withContext(main) { model.testNetworkShare(ftpShare) }
            waitWhileOnMain(main, 15_000) { model.networkShareMessage == null }
            val ftpStatus = repository.getAllNetworkShares().single { it.id == ftpId }.lastStatus
            assertEquals("wrong password reads offline, not online", "unreachable", ftpStatus)
            assertTrue("message: ${model.networkShareMessage}", model.networkShareMessage.orEmpty().contains("unreachable"))
        } finally {
            runCatching { serverSocket.close() }
        }

        val customId = repository.insertNetworkShare(
            NetworkShareEntity(
                name = "custom0", protocol = "CUSTOM", address = "127.0.0.1", port = 0,
                anonymous = true,
            ),
        ).toInt()
        val customShare = repository.getAllNetworkShares().single { it.id == customId }
        withContext(main) {
            model.dismissNetworkShareMessage()
            model.testNetworkShare(customShare)
        }
        waitWhileOnMain(main, 15_000) { model.networkShareMessage == null }
        val customStatus = repository.getAllNetworkShares().single { it.id == customId }.lastStatus
        assertEquals("a port-0 CUSTOM share is unknown, never online", "unknown", customStatus)
    }

    @Test
    fun rejectedShareCredentialsAreNotRetriedAutomaticallyOrInBackground() = withModel { model, main, repository ->
        // A fake FTP server that refuses every login, counting each connection (each sign-in
        // attempt the client makes is one connection here).
        val signIns = java.util.concurrent.atomic.AtomicInteger(0)
        val serverSocket = java.net.ServerSocket(0)
        val serverThread = Thread {
            try {
                while (!serverSocket.isClosed) {
                    val socket = serverSocket.accept()
                    signIns.incrementAndGet()
                    socket.use { conn ->
                        val out = conn.getOutputStream()
                        out.write("220 FakeFTP ready\r\n".toByteArray()); out.flush()
                        val reader = conn.getInputStream().bufferedReader()
                        reader.readLine()
                        out.write("530 Login incorrect\r\n".toByteArray()); out.flush()
                        runCatching { reader.readLine() }
                    }
                }
            } catch (e: Exception) {
                // socket closed at test end
            }
        }
        serverThread.isDaemon = true
        serverThread.start()
        try {
            val ftpId = repository.insertNetworkShare(
                NetworkShareEntity(
                    name = "fakeftp-retry", protocol = "FTP", address = "127.0.0.1",
                    port = serverSocket.localPort, username = "alice", password = "wrong",
                    anonymous = false,
                ),
            ).toInt()
            val ftpShare = repository.getAllNetworkShares().single { it.id == ftpId }
            withContext(main) { model.testNetworkShare(ftpShare) }
            waitWhileOnMain(main, 15_000) { model.networkShareMessage == null }
            assertEquals("unreachable", repository.getAllNetworkShares().single { it.id == ftpId }.lastStatus)
            val afterManualTest = signIns.get()
            assertTrue("the manual test signed in at least once", afterManualTest > 0)

            withContext(main) {
                model.dismissNetworkShareMessage()
                model.refreshNetworkSharesAvailability()
            }
            waitWhileOnMain(main, 15_000) { model.networkShareMessage == null }
            assertEquals("rejected credentials are not retried by a refresh", afterManualTest, signIns.get())

            // Even with the credentials changed (so the suppression no longer applies), a
            // backgrounded app must not probe at all.
            val changed = ftpShare.copy(password = "wrong2")
            repository.updateNetworkShare(changed)
            model.setTelemetryProbingStopped(true)
            withContext(main) {
                model.dismissNetworkShareMessage()
                model.refreshNetworkSharesAvailability()
            }
            waitWhileOnMain(main, 15_000) { model.networkShareMessage == null }
            assertEquals("no probing while the app is backgrounded", afterManualTest, signIns.get())
            model.setTelemetryProbingStopped(false)

            withContext(main) {
                model.dismissNetworkShareMessage()
                model.testNetworkShare(changed)
            }
            waitWhileOnMain(main, 15_000) { model.networkShareMessage == null }
            assertTrue("an explicit test signs in again", signIns.get() > afterManualTest)
            assertEquals("unreachable", repository.getAllNetworkShares().single { it.id == ftpId }.lastStatus)

            val profile = CredentialProfileEntity(
                profileName = "ftp-profile",
                username = "alice",
                authType = "password",
                password = "wrong",
            )
            val profileId = repository.insertProfile(profile).toInt()
            val profileShareId = repository.insertNetworkShare(
                NetworkShareEntity(
                    name = "fakeftp-profile-retry",
                    protocol = "FTP",
                    address = "127.0.0.1",
                    port = serverSocket.localPort,
                    authProfileId = profileId,
                    anonymous = false,
                ),
            ).toInt()
            val profileShare = repository.getAllNetworkShares().single { it.id == profileShareId }
            withContext(main) {
                model.dismissNetworkShareMessage()
                model.testNetworkShare(profileShare)
            }
            waitWhileOnMain(main, 15_000) { model.networkShareMessage == null }
            val afterProfileTest = signIns.get()
            withContext(main) {
                model.dismissNetworkShareMessage()
                model.refreshNetworkSharesAvailability()
            }
            waitWhileOnMain(main, 15_000) { model.networkShareMessage == null }
            assertEquals("rejected profile credentials are not retried unchanged", afterProfileTest, signIns.get())

            repository.insertProfile(profile.copy(id = profileId, password = "changed"))
            withContext(main) {
                model.dismissNetworkShareMessage()
                model.refreshNetworkSharesAvailability()
            }
            waitWhileOnMain(main, 15_000) { model.networkShareMessage == null }
            assertTrue("a changed profile password is eligible for a new sign-in", signIns.get() > afterProfileTest)
        } finally {
            runCatching { serverSocket.close() }
        }
    }


    @Test
    fun openWithRefusesATruncatedDownload() = withModel { model, main, repository ->
        // U2-11: a fake WebDAV server lists clip.bin as 10 bytes but the GET ends after 3
        // (what a browser close mid-download looks like from the client's side). Open-with
        // must not hand that partial cache file to a viewer as if it were complete.
        fun davResponse(href: String, collection: Boolean, size: Int): String =
            "<D:response><D:href>$href</D:href><D:propstat><D:prop>" +
                (if (collection) "<D:resourcetype><D:collection/></D:resourcetype>" else "<D:resourcetype/>") +
                "<D:getcontentlength>$size</D:getcontentlength></D:prop>" +
                "<D:propstat><D:status>HTTP/1.1 200 OK</D:status></D:propstat></D:propstat></D:response>"

        val xml = "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n" +
            "<D:multistatus xmlns:D=\"DAV:\">" +
            davResponse("/", collection = true, size = 0) +
            davResponse("/clip.bin", collection = false, size = 10) +
            "</D:multistatus>"
        val xmlBytes = xml.toByteArray(Charsets.UTF_8)
        val getBody = java.util.concurrent.atomic.AtomicReference("abc".toByteArray())
        val getGate = java.util.concurrent.atomic.AtomicReference<java.util.concurrent.CountDownLatch?>(null)
        val getStarted = java.util.concurrent.atomic.AtomicReference(java.util.concurrent.CountDownLatch(0))
        val serverSocket = java.net.ServerSocket(0)
        val serverThread = Thread {
            try {
                while (!serverSocket.isClosed) {
                    val socket = runCatching { serverSocket.accept() }.getOrNull() ?: break
                    socket.use { conn ->
                        val reader = conn.getInputStream().bufferedReader()
                        var requestLine = ""
                        var contentLength = 0
                        while (true) {
                            val line = reader.readLine() ?: break
                            if (line.isEmpty()) break
                            if (requestLine.isEmpty()) requestLine = line
                            if (line.startsWith("Content-Length:", ignoreCase = true)) {
                                contentLength = line.substringAfter(':').trim().toIntOrNull() ?: 0
                            }
                        }
                        val body = CharArray(contentLength)
                        var read = 0
                        while (read < contentLength) {
                            val chunk = reader.read(body, read, contentLength - read)
                            if (chunk < 0) break
                            read += chunk
                        }
                        val out = conn.getOutputStream()
                        if (requestLine.startsWith("GET")) {
                            val body = getBody.get()
                            getGate.get()?.let { gate ->
                                getStarted.get().countDown()
                                gate.await(15, java.util.concurrent.TimeUnit.SECONDS)
                            }
                            out.write(
                                "HTTP/1.1 200 OK\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n".toByteArray() + body,
                            )
                        } else {
                            out.write(
                                ("HTTP/1.1 207 Multi-Status\r\nContent-Type: application/xml; charset=utf-8\r\n" +
                                    "Content-Length: ${xmlBytes.size}\r\nConnection: close\r\n\r\n").toByteArray() + xmlBytes,
                            )
                        }
                        out.flush()
                    }
                }
            } catch (e: Exception) {
                // socket closed at test end
            }
        }
        serverThread.isDaemon = true
        serverThread.start()
        try {
            val shareId = repository.insertNetworkShare(
                NetworkShareEntity(
                    name = "fakewebdav", protocol = "WEBDAV", address = "127.0.0.1",
                    port = serverSocket.localPort, username = "", password = "", anonymous = true,
                ),
            ).toInt()
            val share = repository.getAllNetworkShares().single { it.id == shareId }
            withContext(main) { model.openShareBrowser(share) }
            waitWhileOnMain(main, 15_000) { model.shareEntries.none { it.name == "clip.bin" } }
            val entry = model.shareEntries.single { it.name == "clip.bin" }
            assertEquals(10L, entry.size)
            withContext(main) { model.openShareFileWithDevice(entry, application) }
            waitWhileOnMain(main, 15_000) { model.openWithBusy }
            assertTrue(
                "truncated download is a failure, not an open: ${model.shareStatus}",
                model.shareStatus.orEmpty().contains("Open failed"),
            )
            val previewDir = java.io.File(application.cacheDir, "remote-previews")
            val handedOver = previewDir.listFiles().orEmpty()
            assertTrue("no partial cache file handed over: ${handedOver.toList()}", handedOver.isEmpty())

            // A file that grew since it was listed (a log) is complete, not cut short.
            getBody.set("0123456789 and more".toByteArray())
            withContext(main) { model.openShareFileWithDevice(entry, application) }
            waitWhileOnMain(main, 15_000) { model.openWithBusy }
            val grown = previewDir.listFiles().orEmpty()
            assertEquals("a grown file opens: ${model.shareStatus}", listOf(19L), grown.map { it.length() })
            grown.forEach { it.delete() }

            // U2-11: closing and reopening the same share while a full-size GET is in flight
            // changes the browsing generation; the completed file must still not be opened.
            getBody.set("0123456789".toByteArray())
            val gate = java.util.concurrent.CountDownLatch(1)
            val started = java.util.concurrent.CountDownLatch(1)
            getGate.set(gate)
            getStarted.set(started)
            try {
                withContext(main) { model.openShareFileWithDevice(entry, application) }
                assertTrue("GET started", started.await(10, java.util.concurrent.TimeUnit.SECONDS))
                withContext(main) {
                    model.closeShareBrowser()
                    model.openShareBrowser(share)
                }
            } finally {
                gate.countDown()
            }
            waitWhileOnMain(main, 15_000) { model.openWithBusy }
            assertTrue(
                "close/reopen during download must not open: ${model.shareStatus}",
                model.shareStatus.orEmpty().contains("share or host changed"),
            )
            val afterReopen = previewDir.listFiles().orEmpty()
            assertTrue("no cache file handed over after reopen: ${afterReopen.toList()}", afterReopen.isEmpty())
        } finally {
            runCatching { serverSocket.close() }
        }
    }


    @Test
    fun cancelAfterLandingReportsCancelledAfterLandingNotPlainSuccess() = withModel { model, main, _ ->
        withContext(main) {
            model.sftpTransfers.add(
                SftpTransferItem(
                    serverId = 7, serverName = "host", direction = "Upload", name = "f.txt",
                    remotePath = "/f.txt", sourceUri = "content://test/f.txt",
                ),
            )
            val item = model.sftpTransfers.single()
            // The user cancels while the commit is landing; the transfer then finishes by
            // committing successfully. That must not read as a plain Success.
            model.cancelSftpTransfer(item.id)
            model.finishSftpTransfer(item.id, SftpTransferStatus.Success, 5L, 5L, "Uploaded")
            val landed = model.sftpTransfers.single()
            assertEquals(SftpTransferStatus.Failure, landed.status)
            assertTrue(
                "cancelled-after-landing message: ${landed.message}",
                landed.message.startsWith(TRANSFER_CANCELLED_AFTER_LANDING_MESSAGE) &&
                    landed.message.contains("already landed"),
            )
            assertFalse("never retryable after the user cancelled it", landed.retryable)

            // A cancel that lands before the failure still reports the plain Cancelled message.
            model.sftpTransfers.clear()
            model.sftpTransfers.add(item.copy(id = "second-row"))
            model.cancelSftpTransfer("second-row")
            model.finishSftpTransfer("second-row", SftpTransferStatus.Failure, message = "boom")
            assertEquals(TRANSFER_CANCELLED_MESSAGE, model.sftpTransfers.single().message)
        }
    }

    @Test
    fun findZeroHitsKeepSpacesAndNewlinesInNames() = withModel { model, _, _ ->
        // NUL-delimited records: leading/trailing spaces and an embedded newline survive —
        // the old newline-split, trimmed parsing destroyed exactly those names.
        val out = "d\t/home\u0000" +
            "f\t/home/a file with spaces.txt\u0000" +
            "d\t/home/dir with\nnewline\u0000" +
            "f\t/home/ leading space.txt\u0000" +
            "f\t/home/trailing space.txt \u0000"
        val hits = model.parseFindZeroHits(out, base = "/home")
        assertEquals(
            listOf(
                "/home/a file with spaces.txt",
                "/home/dir with\nnewline",
                "/home/ leading space.txt",
                "/home/trailing space.txt ",
            ),
            hits.map { it.path },
        )
        assertEquals(listOf(false, true, false, false), hits.map { it.isDirectory })
    }

    @Test
    fun bookmarkPathsRoundTripThroughJsonAndLegacyValuesStillLoad() {
        // A path containing the old separator survives the JSON encoding untouched.
        assertEquals(
            listOf("/a|||b", "/c"),
            decodeBookmarkPaths(encodeBookmarkPaths(listOf("/a|||b", "/c"))),
        )
        // The stored text stays what org.json, which earlier versions used, writes and reads.
        val odd = listOf("/a \"b\"\\c", "/tab\t\u0001é\u2028😀")
        assertEquals(org.json.JSONArray(odd).toString(), encodeBookmarkPaths(odd))
        assertEquals(odd, decodeBookmarkPaths(org.json.JSONArray(odd).toString()))
        // Legacy "|||"-joined values (the only format older installs wrote) load as before,
        // blanks dropped.
        assertEquals(listOf("/x", "/y"), decodeBookmarkPaths("/x|||/y"))
        assertEquals(listOf("/x", "/y"), decodeBookmarkPaths("/x||||||/y"))
        // A legacy single path that merely starts with '[' is not JSON and falls back intact.
        assertEquals(listOf("/[weird]"), decodeBookmarkPaths("/[weird]"))
        assertEquals(emptyList<String>(), decodeBookmarkPaths(""))
        assertEquals(emptyList<String>(), decodeBookmarkPaths(null))
        assertEquals(emptyList<String>(), decodeBookmarkPaths(encodeBookmarkPaths(emptyList())))
    }

    @Test
    fun endpointBookmarkKeepsTrailingSpaceInFolderPath() = withModel { model, main, repository ->
        val serverId = repository.insertServer(
            ServerEntity(name = "bk-host", host = "127.0.0.1", port = 1, username = "fixture"),
        ).toInt()
        waitWhileOnMain(main, 10_000) { model.servers.value.none { it.id == serverId } }
        withContext(main) { model.saveEndpointBookmark(serverId, null, "/home/data backlog ") }
        waitWhileOnMain(main, 10_000) { model.allBookmarks.none { it.path == "/home/data backlog " } }
        withContext(main) {
            assertEquals(listOf("/home/data backlog "), model.allBookmarks.map { it.path })
        }
        assertEquals(
            listOf("/home/data backlog "),
            decodeBookmarkPaths(repository.getSetting("sftp_bookmarks_$serverId")),
        )
        withContext(main) {
            model.removeEndpointBookmark(
                AppViewModel.EndpointBookmark(serverId, null, "bk-host", "/home/data backlog "),
            )
        }
        waitWhileOnMain(main, 10_000) { model.allBookmarks.any { it.path == "/home/data backlog " } }
        assertEquals(
            emptyList<String>(),
            decodeBookmarkPaths(repository.getSetting("sftp_bookmarks_$serverId")),
        )
    }

    @Test
    fun archiveListingGateRefusesEscapesAndLinksAndAcceptsBenignListings() {
        val begin = RemoteCommands.ARCHIVE_LIST_BEGIN
        val end = RemoteCommands.ARCHIVE_LIST_END

        // Benign zip (-Z1 names): accepted, every entry named.
        val zipNames = RemoteCommands.parseArchiveList(
            "x.zip",
            "$begin\nfile.txt\ndir/\ndir/sub.txt\n$end\n",
        )
        assertEquals(listOf("file.txt", "dir/", "dir/sub.txt"), zipNames?.map { it.name })
        assertEquals(null, RemoteCommands.archiveEntryRefusal(zipNames.orEmpty()))

        // An empty archive lists successfully as empty — distinct from a failed listing.
        assertEquals(
            emptyList<RemoteCommands.ArchiveEntry>(),
            RemoteCommands.parseArchiveList("x.zip", "$begin\n$end\n"),
        )
        assertEquals(null, RemoteCommands.parseArchiveList("x.zip", "$begin\n__OT_ARCHIVE_LIST_FAILED__\n"))
        assertEquals(null, RemoteCommands.parseArchiveList("x.zip", "$begin\nfile.txt\n"))

        // The columnar `unzip -l` fallback table parses to the same names, evil one included.
        val zipTable = RemoteCommands.parseArchiveList(
            "x.zip",
            "$begin\n" +
                "Archive:  x.zip\n" +
                "  Length      Date    Time    Name\n" +
                "---------  ---------- -----   ----\n" +
                "        3  2026-12-12 11:48   a.txt\n" +
                "      123  2026-12-12 11:49   ../evil.txt\n" +
                "---------                     -------\n" +
                "        3                     2 files\n" +
                "$end\n",
        )
        // The union reading (raw lines + table names) keeps both entries; the table's chrome
        // lines ride along as harmless pseudo-entries, but the names themselves are present.
        assertTrue(zipTable?.map { it.name }?.containsAll(listOf("a.txt", "../evil.txt")) == true)
        assertTrue(
            "table escape refused: ${RemoteCommands.archiveEntryRefusal(zipTable.orEmpty())}",
            RemoteCommands.archiveEntryRefusal(zipTable.orEmpty())?.contains("escapes") == true,
        )

        // Sentinel collision: an entry NAMED like the end sentinel first, a traversal entry
        // second. Taking the first end sentinel truncated validation to an empty archive and
        // the evil entry was never seen; the last sentinel governs, so both entries appear
        // and the traversal refuses.
        val sentinelFirst = RemoteCommands.parseArchiveList(
            "x.zip",
            "$begin\n$end\n../../evil\n$end\n",
        )
        assertEquals(listOf(end, "../../evil"), sentinelFirst?.map { it.name })
        assertTrue(
            "sentinel-collision escape refused: ${RemoteCommands.archiveEntryRefusal(sentinelFirst.orEmpty())}",
            RemoteCommands.archiveEntryRefusal(sentinelFirst.orEmpty())?.contains("escapes") == true,
        )
        // A benign entry named like the sentinel still parses (the real sentinel is last).
        assertEquals(
            listOf("ok.txt", end),
            RemoteCommands.parseArchiveList("x.zip", "$begin\nok.txt\n$end\n$end\n")?.map { it.name },
        )

        // Table-shaped crafted filename under -Z1 raw output: one name that looks exactly like
        // an `unzip -l` table row, plus a traversal entry. Choosing the table reading by
        // content dropped the raw traversal name; the union keeps both, and refuses.
        val craftedName = "      123  2026-12-12 11:49   innocent.txt"
        val tableShaped = RemoteCommands.parseArchiveList(
            "x.zip",
            "$begin\n$craftedName\n../../evil\n$end\n",
        )
        assertTrue(tableShaped?.map { it.name }?.containsAll(listOf(craftedName, "../../evil")) == true)
        assertTrue(
            "table-shaped escape refused: ${RemoteCommands.archiveEntryRefusal(tableShaped.orEmpty())}",
            RemoteCommands.archiveEntryRefusal(tableShaped.orEmpty())?.contains("escapes") == true,
        )

        // A listing whose link scan failed is marked failed and parses to null (refuse
        // extraction): tool missing/failing on the host emits the failure sentinel, never a
        // clean empty link scan. (The command-side status wiring is covered by the script
        // test executing archiveListCommand under sh with a failing zipinfo stub.)
        assertEquals(
            null,
            RemoteCommands.parseArchiveList("x.zip", "$begin\nfile.txt\n__OT_ARCHIVE_LIST_FAILED__\n$end\n"),
        )

        // Tar: a flagged link entry refuses extraction however benign the file names look.
        val tarWithLink = RemoteCommands.parseArchiveList(
            "x.tar.gz",
            "$begin\nreal.txt\n__OT_LINK__\tlrwxrwxrwx u/g 4 2026-01-01 00:00 link -> /etc/passwd\n$end\n",
        )
        assertEquals(listOf(false, true), tarWithLink?.map { it.isLink })
        assertTrue(RemoteCommands.archiveEntryRefusal(tarWithLink.orEmpty())?.contains("link") == true)

        // 7z technical listing: a Symbolic Link marker flags its block's entry.
        val sevenZip = RemoteCommands.parseArchiveList(
            "x.7z",
            "$begin\n" +
                // The leading archive block is not an entry (no Folder line) and is dropped.
                "Path = x.7z\nType = 7z\nPhysical Size = 999\n\n" +
                "Path = good.txt\nFolder = -\nSize = 3\nAttributes = A\n\n" +
                "Path = sneaky\nFolder = -\nSymbolic Link = /etc\nAttributes = A\n\n" +
                "$end\n",
        )
        assertEquals(listOf("good.txt", "sneaky"), sevenZip?.map { it.name })
        assertEquals(listOf(false, true), sevenZip?.map { it.isLink })
        assertTrue(RemoteCommands.archiveEntryRefusal(sevenZip.orEmpty())?.contains("link") == true)

        // The name rules directly: absolute (POSIX, backslash, drive) and dot-segment escapes.
        fun refusal(name: String) = RemoteCommands.archiveEntryRefusal(listOf(RemoteCommands.ArchiveEntry(name)))
        assertEquals(null, refusal("a/b/c.txt"))
        assertTrue(refusal("/etc/passwd")?.contains("absolute") == true)
        assertTrue(refusal("\\\\server\\share\\evil")?.contains("absolute") == true)
        assertTrue(refusal("C:\\evil.txt")?.contains("absolute") == true)
        assertTrue(refusal("../evil.txt")?.contains("escapes") == true)
        assertTrue(refusal("a/../../evil.txt")?.contains("escapes") == true)
        assertTrue(refusal("a\\..\\evil.txt")?.contains("escapes") == true)
        assertTrue(refusal("..")?.contains("escapes") == true)
        assertEquals(null, refusal("./file.txt"))
        assertEquals(null, refusal(".../file.txt"))
    }

    @Test
    fun shareDialogDraftSurvivesEditsAndAFailedSaveKeepsIt() = withModel { model, main, _ ->
        // Seeded from the entity being edited, password included, held only in the ViewModel.
        val editing = NetworkShareEntity(
            id = 9, name = "media", protocol = "SMB", address = "", port = 445,
            sharePath = "media", username = "alice", password = "pw-secret", anonymous = false,
        )
        withContext(main) {
            model.beginShareDialog(editing)
            val seeded = model.shareDialogDraft
            assertEquals(9, seeded?.editingId)
            assertEquals("pw-secret", seeded?.password)
            // An edit round-trips through the draft holder (what rotation re-seeds from).
            model.updateShareDialogDraft(seeded!!.copy(address = "nas.local", password = "pw-typed"))
            assertEquals("nas.local", model.shareDialogDraft?.address)
            assertEquals("pw-typed", model.shareDialogDraft?.password)
        }
        // A refused save (blank address after clearing it) leaves dialog and draft in place,
        // with the reason recorded — the typed password is not lost to the failure.
        withContext(main) {
            model.updateShareDialogDraft(model.shareDialogDraft!!.copy(address = ""))
        }
        var saved: Boolean? = null
        withContext(main) { model.saveShareDialogDraft { saved = it } }
        waitWhileOnMain(main, 10_000) { model.shareDialogSaving }
        withContext(main) {
            assertEquals(false, saved)
            assertEquals("pw-typed", model.shareDialogDraft?.password)
            assertTrue(
                "save error: ${model.shareDialogSaveError}",
                model.shareDialogSaveError.orEmpty().contains("Address"),
            )
            // Dismiss forgets the draft entirely, password included.
            model.dismissShareDialogDraft()
            assertEquals(null, model.shareDialogDraft)
            assertEquals(null, model.shareDialogSaveError)
        }
    }

    @Test
    fun shareDialogDraftSurvivesReopenAndCrossShareOpenDoesNotClobber() = withModel { model, main, _ ->
        val first = NetworkShareEntity(
            id = 9, name = "media", protocol = "SMB", address = "nas.local", port = 445,
            sharePath = "media", username = "alice", password = "pw-secret", anonymous = false,
        )
        val other = NetworkShareEntity(
            id = 10, name = "docs", protocol = "SMB", address = "docs.local", port = 445,
            sharePath = "docs", username = "bob", password = "pw-other", anonymous = false,
        )
        withContext(main) {
            assertTrue(model.beginShareDialog(first))
            model.updateShareDialogDraft(model.shareDialogDraft!!.copy(password = "pw-typed"))
            // Rotation-equivalent: the dialog's visibility derives from this draft, so a
            // recomposition around the retained ViewModel finds it open, edits intact.
            assertEquals("pw-typed", model.shareDialogDraft?.password)
            // Re-opening the SAME share keeps the edits (no silent reseed).
            assertTrue(model.beginShareDialog(first))
            assertEquals("pw-typed", model.shareDialogDraft?.password)
            // Opening a DIFFERENT share must not silently overwrite the open draft.
            assertFalse(model.beginShareDialog(other))
            assertEquals(9, model.shareDialogDraft?.editingId)
            assertEquals("pw-typed", model.shareDialogDraft?.password)
            assertTrue(
                "refusal recorded: ${model.shareDialogSaveError}",
                model.shareDialogSaveError.orEmpty().contains("already open"),
            )
            // Nor may Add (a new share) clobber it.
            assertFalse(model.beginShareDialog(null))
            assertEquals(9, model.shareDialogDraft?.editingId)
            // Dismissing frees the slot: the other share can now open.
            model.dismissShareDialogDraft()
            assertTrue(model.beginShareDialog(other))
            assertEquals(10, model.shareDialogDraft?.editingId)
            assertEquals(null, model.shareDialogSaveError)
        }
    }

    // ── Round-2 audit fixes ──

    @Test
    fun deleteTreeSkipsAnEscapingWebDavEntryAndSparesTheSiblingOutside() = withModel { model, _, _ ->
        // A WebDAV folder listing a file whose wire segment is ..%2Fevil: decoded "../evil".
        // Joining the decoded name deleted /evil OUTSIDE the folder; the walk must skip the
        // entry, report it by name, delete the folder's real contents, and spare the sibling.
        val fake = FakeFsClient(
            files = mutableMapOf(
                "/folder/ok.txt" to "ok".toByteArray(),
                "/evil" to "sibling".toByteArray(),
            ),
            dirs = mutableSetOf("/", "/folder"),
        )
        fake.phantomEntries["/folder"] = listOf(
            SftpFile(
                name = "../evil", isDirectory = false, size = 4L, modDate = "",
                encodedName = "..%2Fevil",
            ),
        )
        val failure = runCatching { model.deleteTree(fake, "/folder") }.exceptionOrNull()
        assertTrue("expected the skipped entry to be reported, got $failure", failure is IOException)
        assertTrue("report names the entry: ${failure?.message}", failure?.message.orEmpty().contains("../evil"))
        assertTrue("sibling outside the tree intact", fake.files.containsKey("/evil"))
        assertFalse("real contents deleted", fake.files.containsKey("/folder/ok.txt"))
        assertFalse("folder itself removed", fake.dirs.contains("/folder"))
    }

    @Test
    fun shareSearchWalkFindsEntriesUnderEncodedFolderSegments() = withModel { model, _, _ ->
        // Flat WebDAV folder x%2Fy (displayed x/y): traversal descends by the encoded segment
        // and reports hits in operation form, while matching on decoded names.
        val fake = FakeFsClient(dirs = mutableSetOf("/", "/dav"))
        fake.phantomEntries["/dav"] = listOf(
            SftpFile(
                name = "x/y", isDirectory = true, size = 0L, modDate = "",
                encodedName = "x%2Fy",
            ),
            SftpFile(
                name = "a/b.txt", isDirectory = false, size = 1L, modDate = "",
                encodedName = "a%2Fb.txt",
            ),
        )
        fake.phantomEntries["/dav/x%2Fy"] = listOf(
            SftpFile(name = "needle.txt", isDirectory = false, size = 1L, modDate = ""),
        )
        val walk = model.collectShareSearchHits(fake, "/dav", { it.contains("needle") || it.contains("b.txt") })
        assertTrue("walk completed: $walk", walk != null)
        assertEquals(
            setOf("/dav/x%2Fy/needle.txt", "/dav/a%2Fb.txt"),
            walk!!.hits.map { it.path }.toSet(),
        )
        assertFalse(walk.truncated)
    }

    @Test
    fun shareSearchWalkStopsAtItsWallClockDeadline() = withModel { model, _, _ ->
        // Each listing takes 60 ms; a 150 ms deadline must end the walk truncated instead of
        // visiting the whole chain (the walk previously had counts but no clock).
        val fake = FakeFsClient(dirs = mutableSetOf("/"))
        fake.listDelayMs = 60L
        var dir = "/d0"
        fake.dirs += dir
        for (i in 0..7) {
            fake.phantomEntries[dir] = listOf(SftpFile("d${i + 1}", true, 0L, ""))
            dir = "$dir/d${i + 1}"
            fake.dirs += dir
        }
        val deadline = System.nanoTime() + 150_000_000L
        val walk = model.collectShareSearchHits(
            fake, "/d0", { true },
            deadlineNanos = deadline,
        )
        assertTrue("walk ran: $walk", walk != null)
        assertTrue("deadline truncates: $walk", walk!!.truncated)
    }

    @Test
    fun findHitsDecodeBase64PathsIncludingNonUtf8Names() = withModel { model, _, _ ->
        // The current reader emits b64:<base64 of raw path bytes>: a valid UTF-8 name decodes
        // exactly, and a Latin-1 byte name (0xE9) falls back byte-preserving instead of the
        // exec channel's U+FFFD replacement characters.
        fun b64(path: String): String =
            "b64:" + java.util.Base64.getEncoder().encodeToString(path.toByteArray(Charsets.UTF_8))
        val latin1Path = "/home/caf\u00e9.txt"
        val latin1Bytes = byteArrayOf(
            '/'.code.toByte(), 'h'.code.toByte(), 'o'.code.toByte(), 'm'.code.toByte(), 'e'.code.toByte(), '/'.code.toByte(),
            'c'.code.toByte(), 'a'.code.toByte(), 'f'.code.toByte(), 0xE9.toByte(), '.'.code.toByte(),
            't'.code.toByte(), 'x'.code.toByte(), 't'.code.toByte(),
        )
        val latin1Record = "b64:" + java.util.Base64.getEncoder().encodeToString(latin1Bytes)
        val out = "f\t${b64("/home/a file.txt")}\u0000" +
            "f\t$latin1Record\u0000" +
            "d\t${b64("/home/adir")}\u0000"
        val hits = model.parseFindZeroHits(out, base = "/home")
        assertEquals(listOf("/home/a file.txt", latin1Path, "/home/adir"), hits.map { it.path })
        assertEquals(listOf(false, false, true), hits.map { it.isDirectory })
    }

    @Test
    fun newShareDraftIdentityIncludesProtocolAndPort() = withModel { model, main, _ ->
        // Two scan-configures for the same address on different ports are different shares:
        // keying a new draft on address alone reused the first draft (and its password) for
        // the second. The refusal must now protect it instead.
        val ftp21 = NetworkShareEntity(
            name = "ftp-a", protocol = "FTP", address = "10.0.0.5", port = 21,
            sharePath = "", username = "u", password = "pw-a", anonymous = false,
        )
        val ftp2121 = NetworkShareEntity(
            name = "ftp-b", protocol = "FTP", address = "10.0.0.5", port = 2121,
            sharePath = "", username = "u", password = "pw-b", anonymous = false,
        )
        withContext(main) {
            assertTrue(model.beginShareDialog(ftp21))
            assertEquals("FTP:10.0.0.5:21", model.shareDialogDraft!!.draftKey.removePrefix("share:new:"))
            // Same address, different port: refused while the first draft is open.
            assertFalse(model.beginShareDialog(ftp2121))
            assertEquals(21, model.shareDialogDraft?.portText?.toIntOrNull())
            assertTrue(
                "refusal: ${model.shareDialogSaveError}",
                model.shareDialogSaveError.orEmpty().contains("already open"),
            )
            model.dismissShareDialogDraft()
            assertTrue(model.beginShareDialog(ftp2121))
            assertEquals("FTP:10.0.0.5:2121", model.shareDialogDraft!!.draftKey.removePrefix("share:new:"))
        }
    }

    /**
     * Round-3 N23: a multi-download leg whose client returns a short count on cancel without
     * throwing (JSch EOF-on-cancel) must fail — the partial destination is discarded by the
     * caller's failure path, never kept/finished as Success. Also: a known listing size
     * holds the copy to account.
     */
    @Test
    fun checkedDownloadRefusesShortOnCancelAndSizeMismatch() = withModel { model, main, _ ->
        val fake = FakeFsClient(
            files = mutableMapOf("/src/big.bin" to ByteArray(10) { it.toByte() }),
            dirs = mutableSetOf("/", "/src"),
        )
        // Cancel lands during the stream: the row exists, the user cancels it, then the leg
        // returns its (short) count without throwing.
        withContext(main) {
            model.sftpTransfers.add(
                SftpTransferItem(
                    serverId = 7, serverName = "host", direction = "Download", name = "big.bin",
                    remotePath = "/src/big.bin",
                ),
            )
        }
        val transferId = model.sftpTransfers.single().id
        fake.truncateDownloadsTo = 3
        fake.onDownload = { runBlocking { withContext(main) { model.cancelSftpTransfer(transferId) } } }
        val out = java.io.ByteArrayOutputStream()
        val cancelFailure = runCatching {
            model.downloadRemoteFileChecked(fake, "/src/big.bin", out, transferId, expectedSize = 10L)
        }.exceptionOrNull()
        assertTrue("cancelled leg refused: $cancelFailure", cancelFailure != null)
        assertTrue("row would finish Failure, not Success: $cancelFailure", cancelFailure is RuntimeException)

        // No cancel, but the short count disagrees with the known listing size: refused.
        val fake2 = FakeFsClient(
            files = mutableMapOf("/src/big.bin" to ByteArray(10) { it.toByte() }),
            dirs = mutableSetOf("/", "/src"),
        )
        fake2.truncateDownloadsTo = 3
        val out2 = java.io.ByteArrayOutputStream()
        val sizeFailure = runCatching {
            model.downloadRemoteFileChecked(fake2, "/src/big.bin", out2, "never-cancelled", expectedSize = 10L)
        }.exceptionOrNull()
        assertTrue("size mismatch refused: $sizeFailure", sizeFailure is IOException)
        assertTrue("names both counts: ${sizeFailure?.message}", sizeFailure?.message.orEmpty().contains("3 of 10"))

        // Exact count: copied through.
        val fake3 = FakeFsClient(
            files = mutableMapOf("/src/big.bin" to ByteArray(10) { it.toByte() }),
            dirs = mutableSetOf("/", "/src"),
        )
        val out3 = java.io.ByteArrayOutputStream()
        val copied = model.downloadRemoteFileChecked(fake3, "/src/big.bin", out3, "fine", expectedSize = 10L)
        assertEquals(10L, copied)
        assertEquals(10, out3.size())
    }

    /** Round-3 N28: exhausting the directory budget with folders queued truncates the walk. */
    @Test
    fun shareSearchWalkTruncatesWhenTheDirectoryBudgetRunsOut() = withModel { model, _, _ ->
        val fake = FakeFsClient(dirs = mutableSetOf("/", "/d0"))
        fake.phantomEntries["/d0"] = listOf(SftpFile("d1", true, 0L, ""))
        fake.dirs += "/d0/d1"
        fake.phantomEntries["/d0/d1"] = listOf(SftpFile("d2", true, 0L, ""))
        fake.dirs += "/d0/d1/d2"
        val walk = model.collectShareSearchHits(fake, "/d0", { true }, dirBudget = 1)
        assertTrue("walk ran: $walk", walk != null)
        assertTrue("budget exhaustion truncates: $walk", walk!!.truncated)
    }

    // ---- harness ----

    /** An in-memory [RemoteFsClient]; listings name direct children only, like the real ones. */
    private class FakeFsClient(
        val files: MutableMap<String, ByteArray> = mutableMapOf(),
        val dirs: MutableSet<String> = mutableSetOf("/"),
        /** Symlink path -> target path. Listings report the target path's length as the size. */
        val links: MutableMap<String, String> = mutableMapOf(),
    ) : RemoteFsClient {
        var failMkdirPaths: Set<String> = emptySet()
        var failDeletePaths: Set<String> = emptySet()

        /** When set, downloads return only this many bytes (a leg that ends early without throwing). */
        var truncateDownloadsTo: Int? = null

        /** When set, uploads keep only this many bytes (a leg that lands short without throwing). */
        var truncateUploadsTo: Int? = null

        /** Listings in WebDAV shape: decoded display name plus the raw encoded segment it came from. */
        var webDavEncodedListings = false

        /** Paths into this client carry encoded segments ([pathSegmentsAreEncoded]). */
        var encodedSegments = false

        override val pathSegmentsAreEncoded: Boolean get() = encodedSegments

        /** Extra synthetic listings by path (entries no file backs, e.g. a WebDAV %2F flat name). */
        var phantomEntries: MutableMap<String, List<SftpFile>> = mutableMapOf()

        /** Artificial latency per listing, for deadline walks. */
        var listDelayMs: Long = 0L

        /** Parent whose first listing reports size 0 (an unknown-size listing), real sizes after. */
        var zeroSizeFirstListOf: String? = null
        private val zeroSizeConsumed = mutableSetOf<String>()

        /** Invoked at the start of every download (the cancel-all-during-a-tree-copy hook). */
        var onDownload: (() -> Unit)? = null

        /** When true, listings report a link-to-folder with the directory flag set (SMB-style). */
        var linkToDirReportsDirectory: Boolean = false

        private fun resolveLink(path: String): String {
            var current = path
            var hops = 0
            while (current in links && hops++ < 40) current = links.getValue(current)
            return current
        }

        override suspend fun home(): String = "/"

        override suspend fun list(path: String): List<SftpFile> {
            if (listDelayMs > 0L) Thread.sleep(listDelayMs)
            val prefix = if (path == "/") "/" else "$path/"
            val names = sortedSetOf<String>()
            files.keys.forEach { key ->
                val rest = key.removePrefix(prefix)
                if (key.startsWith(prefix) && rest.isNotEmpty() && '/' !in rest) names += rest
            }
            dirs.forEach { dir ->
                val rest = dir.removePrefix(prefix)
                if (dir != path && dir.startsWith(prefix) && rest.isNotEmpty() && '/' !in rest) names += rest
            }
            links.keys.forEach { key ->
                val rest = key.removePrefix(prefix)
                if (key.startsWith(prefix) && rest.isNotEmpty() && '/' !in rest) names += rest
            }
            val unknownSizes = path == zeroSizeFirstListOf && zeroSizeConsumed.add(path)
            val derived = names.map { name ->
                val child = prefix + name
                val linkTarget = links[child]
                val targetIsDirectory = linkTarget != null && resolveLink(child) in dirs
                val isDirectory = if (linkTarget != null) linkToDirReportsDirectory && targetIsDirectory else child in dirs
                SftpFile(
                    name = if (webDavEncodedListings) decodeWebDavSegment(name) else name,
                    encodedName = if (webDavEncodedListings) name else null,
                    isDirectory = isDirectory,
                    size = when {
                        linkTarget != null -> linkTarget.length.toLong()
                        unknownSizes || isDirectory -> 0L
                        else -> files[child]?.size?.toLong() ?: 0L
                    },
                    modDate = "",
                    isSymbolicLink = linkTarget != null,
                )
            }
            return derived + (phantomEntries[path] ?: emptyList())
        }

        override suspend fun followedSize(path: String): Long? = files[resolveLink(path)]?.size?.toLong()

        override suspend fun followedIsDirectory(path: String): Boolean? =
            if (resolveLink(path) in dirs) true else if (resolveLink(path) in files) false else null

        override suspend fun mkdir(path: String) {
            if (path in failMkdirPaths) throw IOException("mkdir denied: $path")
            dirs += path
        }

        override suspend fun rename(oldPath: String, newPath: String, isDirectory: Boolean) {
            if (links.containsKey(oldPath)) {
                links[newPath] = links.remove(oldPath)!!
                return
            }
            if (isDirectory) {
                val movedDirs = dirs.filter { it == oldPath || it.startsWith("$oldPath/") }
                movedDirs.forEach { dirs.remove(it) }
                movedDirs.forEach { dirs += newPath + it.removePrefix(oldPath) }
                val movedFiles = files.keys.filter { it.startsWith("$oldPath/") }.toList()
                movedFiles.forEach { files[newPath + it.removePrefix(oldPath)] = files.remove(it)!! }
                val movedLinks = links.keys.filter { it.startsWith("$oldPath/") }.toList()
                movedLinks.forEach { links[newPath + it.removePrefix(oldPath)] = links.remove(it)!! }
            } else {
                files[newPath] = files.remove(oldPath) ?: throw IOException("no such file: $oldPath")
            }
        }

        override suspend fun delete(path: String, isDirectory: Boolean) {
            if (path in failDeletePaths) throw IOException("delete denied: $path")
            if (links.remove(path) != null) return  // unlinking a link never touches its target
            if (isDirectory) {
                // Like the real protocols, rmdir refuses a non-empty folder.
                val nonEmpty = files.keys.any { it.startsWith("$path/") } ||
                    dirs.any { it != path && it.startsWith("$path/") } ||
                    links.keys.any { it.startsWith("$path/") }
                if (nonEmpty) throw IOException("directory not empty: $path")
                dirs.remove(path)
            } else {
                files.remove(path) ?: throw IOException("no such file: $path")
            }
        }

        override suspend fun downloadTo(path: String, output: OutputStream, onProgress: ((Long, Long) -> Unit)?): Long {
            onDownload?.invoke()
            val bytes = files[resolveLink(path)] ?: throw IOException("no such file: $path")
            val emitted = truncateDownloadsTo?.let { bytes.copyOf(it.coerceIn(0, bytes.size)) } ?: bytes
            output.write(emitted)
            output.flush()
            onProgress?.invoke(emitted.size.toLong(), bytes.size.toLong())
            return emitted.size.toLong()
        }

        override suspend fun uploadStream(path: String, input: InputStream, totalBytes: Long, onProgress: ((Long, Long) -> Unit)?) {
            val read = input.readBytes()
            val landed = truncateUploadsTo?.let { read.copyOfRange(0, minOf(it, read.size)) } ?: read
            files[path] = landed
            onProgress?.invoke(landed.size.toLong(), totalBytes)
        }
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
        // Real time: AppViewModel does its database work on Dispatchers.IO.
        val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        Dispatchers.setMain(main)
        val store = ViewModelStore()
        val db = AppDatabase.getDatabase(application)
        val repository = AppRepository(db)
        try {
            withContext(Dispatchers.IO) { db.clearAllTables() }
            val model = withContext(main) { AppViewModel(application, IdleTransport()) }
            store.put("share-integrity", model)
            // Let the first saved-share probe (3 s in) pass with an empty database, so the
            // shares inserted below are only ever checked by the browse under test.
            delay(3_500)
            body(model, main, repository)
        } finally {
            try {
                clearViewModelsAndAwaitTerminalJobs(store, main)
            } finally {
                withContext(Dispatchers.IO) { db.clearAllTables() }
                Dispatchers.resetMain()
                main.close()
            }
        }
    }
}
