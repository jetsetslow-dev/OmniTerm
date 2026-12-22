package com.jetsetslow.omniterm

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MutableState
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.ConflictAction
import com.jetsetslow.omniterm.data.ConflictVerdict
import com.jetsetslow.omniterm.data.NetworkShareEntity
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.data.SftpFile
import com.jetsetslow.omniterm.data.TransferConflict
import com.jetsetslow.omniterm.data.tunnel.LiveRoutes
import com.jetsetslow.omniterm.data.tunnel.TunnelManager
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.NetworkShareCard
import com.jetsetslow.omniterm.ui.PasteConflictDialog
import com.jetsetslow.omniterm.ui.SftpFilesTab
import com.jetsetslow.omniterm.ui.theme.MyApplicationTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeFalse
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.concurrent.Executors

/**
 * The Files surfaces keep only their frequent actions visible; the rest live in the grouped
 * More menu, and destructive actions stay in their own group behind their confirmation.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class SftpButtonAuditRobolectricTest {
    @get:Rule val compose = createComposeRule()

    @Before
    fun resetTunnels() {
        assumeFalse(
            "Robolectric native runtime is not available on Linux aarch64 hosts.",
            System.getProperty("os.name").equals("Linux", ignoreCase = true) &&
                System.getProperty("os.arch").equals("aarch64", ignoreCase = true),
        )
        TunnelManager.stopAll()
        LiveRoutes.clear()
    }

    @After
    fun stopTunnels() {
        TunnelManager.stopAll()
        LiveRoutes.clear()
    }

    @Test
    fun aBrowsableShareCardKeepsBrowseVisibleAndPutsTheRestInMore() {
        var browsed = 0
        var tested = 0
        var edited = 0
        var deleted = 0
        compose.setContent {
            MyApplicationTheme(darkTheme = false) {
                NetworkShareCard(
                    share = NetworkShareEntity(id = 11, name = "media", address = "nas.invalid", sharePath = "media", lastStatus = "online"),
                    scannedHost = null, authLabel = "anonymous", browsable = true, tunnelDown = null,
                    onOpenTunnels = {}, onBrowse = { browsed++ }, onTest = { tested++ },
                    onEdit = { edited++ }, onDelete = { deleted++ },
                )
            }
        }
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Browse files").assertIsEnabled().performClick()
        assertEquals(1, browsed)
        // The other actions are not buttons on the card, only entries in its More menu.
        assertEquals(0, compose.onAllNodesWithContentDescription("Test share").fetchSemanticsNodes().size)
        assertEquals(0, compose.onAllNodesWithContentDescription("Edit share").fetchSemanticsNodes().size)
        assertEquals(0, compose.onAllNodesWithContentDescription("Delete share").fetchSemanticsNodes().size)

        compose.onNodeWithTag("share.more.11").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("share.test.11").assertExists()
        compose.onNodeWithTag("share.edit.11").assertExists()
        compose.onNodeWithTag("share.delete.11").performClick()
        compose.waitForIdle()
        assertEquals(1, deleted)
        assertEquals(0, tested)
        assertEquals(0, edited)
    }

    @Test
    fun aSaveOnlyShareCardShowsNoDisabledBrowseButton() {
        var deleted = 0
        compose.setContent {
            MyApplicationTheme(darkTheme = false) {
                NetworkShareCard(
                    share = NetworkShareEntity(id = 21, name = "exports", protocol = "NFS", address = "nas.invalid", port = 2049, sharePath = "exports", lastStatus = "online"),
                    scannedHost = null, authLabel = "anonymous", browsable = false, tunnelDown = null,
                    onOpenTunnels = {}, onBrowse = {}, onTest = {}, onEdit = {}, onDelete = { deleted++ },
                )
            }
        }
        compose.waitForIdle()
        // Browsing cannot work for NFS: no button at all, and the save-only chip says why.
        assertEquals(0, compose.onAllNodesWithContentDescription("Browse files").fetchSemanticsNodes().size)
        compose.onNodeWithTag("share.saveOnly.21").assertExists()
        compose.onNodeWithTag("share.more.21").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("share.delete.21").performClick()
        compose.waitForIdle()
        assertEquals(1, deleted)
    }

    @Test
    fun theFilesToolbarKeepsFrequentActionsVisibleAndGroupsTheRest() = withSftpModel(
        seed = { model ->
            setModelState(model, "sftpPath", "/home/fixture")
            setModelState(model, "sftpEntries", fixtureFiles())
        },
    ) { model ->
        compose.setContent {
            MyApplicationTheme(darkTheme = false) {
                CompositionLocalProvider(LocalLifecycleOwner provides AnyThreadLifecycle) {
                    Box(Modifier.fillMaxSize()) { SftpFilesTab(model) }
                }
            }
        }
        compose.waitForIdle()

        // One tap away.
        compose.onNodeWithContentDescription("Go to home folder").assertExists()
        compose.onNodeWithContentDescription("Go up").assertExists()
        compose.onNodeWithContentDescription("Reload").assertIsEnabled()
        compose.onNodeWithContentDescription("Upload files").assertExists()
        // Everything else is behind More, not a row of icons.
        assertEquals(0, compose.onAllNodesWithContentDescription("Search this directory").fetchSemanticsNodes().size)
        assertEquals(0, compose.onAllNodesWithContentDescription("Sort files").fetchSemanticsNodes().size)
        assertEquals(0, compose.onAllNodesWithContentDescription("Create folder").fetchSemanticsNodes().size)

        compose.onNodeWithTag("sftp.toolbar.more").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("sftp.toolbar.search").assertExists()
        compose.onNodeWithTag("sftp.toolbar.hidden").assertExists()
        compose.onNodeWithTag("sftp.toolbar.folderSizes").assertExists()
        compose.onNodeWithTag("sftp.toolbar.dualPane").assertExists()
        compose.onNodeWithTag("sftp.sort.name.up").assertExists()
        compose.onNodeWithTag("sftp.toolbar.newFolder").assertExists()
        compose.onNodeWithTag("sftp.toolbar.newFile").assertExists()
        compose.onNodeWithTag("sftp.toolbar.selectAll").assertExists()
        compose.onNodeWithTag("sftp.toolbar.bookmark").assertExists()
        compose.onNodeWithTag("sftp.toolbar.sudo").assert(hasText("Turn on sudo mode"))
    }

    @Test
    fun theSelectionBarKeepsSelectAllAndDownloadAndGroupsTheDestructiveDelete() = withSftpModel(
        seed = { model ->
            setModelState(model, "sftpPath", "/home/fixture")
            setModelState(model, "sftpEntries", fixtureFiles())
            model.sftpSelected.add("aaa.txt")
        },
    ) { model ->
        compose.setContent {
            MyApplicationTheme(darkTheme = false) {
                CompositionLocalProvider(LocalLifecycleOwner provides AnyThreadLifecycle) {
                    Box(Modifier.fillMaxSize()) { SftpFilesTab(model) }
                }
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText("1 selected").assertExists()
        compose.onNodeWithContentDescription("Select all").assertExists()
        compose.onNodeWithContentDescription("Download selected files").assertExists()
        assertEquals(0, compose.onAllNodesWithContentDescription("Copy").fetchSemanticsNodes().size)
        assertEquals(0, compose.onAllNodesWithContentDescription("Delete").fetchSemanticsNodes().size)

        compose.onNodeWithTag("sftp.selection.more").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("ZIP archive (.zip)").assertExists()
        compose.onNodeWithTag("sftp.selection.copy").assertExists()
        compose.onNodeWithTag("sftp.selection.cut").assertExists()

        // Delete still asks before anything is deleted.
        compose.onNodeWithTag("sftp.selection.delete").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Delete 1 item(s)?").assertExists()
    }

    @Test
    fun theFileOptionsDialogKeepsFrequentActionsAndGroupsDeleteBehindItsConfirmation() = withSftpModel(
        seed = { model ->
            setModelState(model, "sftpPath", "/home/fixture")
            setModelState(model, "sftpEntries", fixtureFiles())
        },
    ) { model ->
        compose.setContent {
            MyApplicationTheme(darkTheme = false) {
                CompositionLocalProvider(LocalLifecycleOwner provides AnyThreadLifecycle) {
                    Box(Modifier.fillMaxSize()) { SftpFilesTab(model) }
                }
            }
        }
        compose.waitForIdle()
        compose.onAllNodesWithContentDescription("File options")[0].performClick()
        compose.waitForIdle()

        compose.onNodeWithTag("sftp.file.openWith").assertExists()
        compose.onNodeWithTag("sftp.file.download").assertIsEnabled()
        compose.onNodeWithTag("sftp.file.rename").assertExists()
        compose.onNodeWithTag("sftp.file.edit").assertExists()
        assertEquals(0, compose.onAllNodesWithText("Delete node").fetchSemanticsNodes().size)

        compose.onNodeWithTag("sftp.file.more").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("sftp.file.copy").assertExists()
        compose.onNodeWithTag("sftp.file.cut").assertExists()
        compose.onNodeWithTag("sftp.file.copyPath").assertExists()
        compose.onNodeWithTag("sftp.file.compress").assertExists()

        compose.onNodeWithTag("sftp.file.delete").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Delete aaa.txt?").assertExists()
    }

    @Test
    fun pasteConflictsApplyToAllChoosesFromOneDropdown() = withSftpModel(
        seed = { model ->
            setModelState(
                model,
                "pasteConflicts",
                listOf(
                    TransferConflict(name = "a.txt", verdict = ConflictVerdict.DIFFERENT, sourceSize = 3, destSize = 5, sourceMtimeSeconds = 20, destMtimeSeconds = 10),
                    TransferConflict(name = "b.txt", verdict = ConflictVerdict.DIFFERENT, sourceSize = 7, destSize = 9, sourceMtimeSeconds = 20, destMtimeSeconds = 10),
                ),
            )
        },
    ) { model ->
        compose.setContent {
            MyApplicationTheme(darkTheme = false) {
                CompositionLocalProvider(LocalLifecycleOwner provides AnyThreadLifecycle) { PasteConflictDialog(model) }
            }
        }
        compose.waitForIdle()
        compose.onNodeWithTag("paste.applyAll").assertExists()
        compose.onNodeWithText("Continue").assertExists()
        compose.onNodeWithText("Cancel").assertExists()

        compose.onNodeWithTag("paste.applyAll").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("paste.applyAll.skip").performClick()
        compose.waitForIdle()
        assertEquals(listOf(ConflictAction.SKIP, ConflictAction.SKIP), model.pasteConflicts.map { it.action })

        // A single row can still be changed on its own.
        compose.onNodeWithTag("paste.conflict.a.txt.overwrite").performClick()
        compose.waitForIdle()
        assertEquals(ConflictAction.OVERWRITE, model.pasteConflicts[0].action)
        assertEquals(ConflictAction.SKIP, model.pasteConflicts[1].action)
    }

    private fun fixtureFiles() = listOf(
        SftpFile(name = "aaa.txt", isDirectory = false, size = 12, modDate = "2026-01-01"),
        SftpFile(name = "docs", isDirectory = true, size = 0, modDate = "2026-01-01"),
    )

    /** A real view model over a real (in-memory Robolectric) database, with one saved host. */
    @OptIn(ExperimentalCoroutinesApi::class)
    private fun withSftpModel(seed: (AppViewModel) -> Unit, body: (AppViewModel) -> Unit) = runBlocking {
        val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        Dispatchers.setMain(main)
        val store = ViewModelStore()
        val application = ApplicationProvider.getApplicationContext<Application>()
        val db = AppDatabase.getDatabase(application)
        try {
            withContext(Dispatchers.IO) { db.clearAllTables() }
            val repository = AppRepository(db)
            repository.insertServer(ServerEntity(name = "Fixture", host = "127.0.0.1", port = 1, username = "fixture"))
            val model = withContext(main) { AppViewModel(application, QuietHosts()) }
            store.put("sftp-button-audit", model)
            waitWhileOnMain(main, 10_000) { model.servers.value.isEmpty() }
            withContext(main) { seed(model) }
            body(model)
        } finally {
            try {
                clearViewModelsAndAwaitTerminalJobs(store, main)
                withContext(Dispatchers.IO) { db.clearAllTables() }
            } finally {
                Dispatchers.resetMain()
                main.close()
            }
        }
    }
}

/** Sets a delegated `mutableStateOf` property the view model keeps private-set, for arranging a screen. */
private fun setModelState(model: AppViewModel, property: String, value: Any?) {
    var type: Class<*>? = model.javaClass
    while (type != null) {
        val field = type.declaredFields.firstOrNull { it.name == "$property\$delegate" }
        if (field != null) {
            field.isAccessible = true
            @Suppress("UNCHECKED_CAST")
            (field.get(model) as MutableState<Any?>).value = value
            return
        }
        type = type.superclass
    }
    error("No delegated state field for $property on ${model.javaClass.name}")
}
