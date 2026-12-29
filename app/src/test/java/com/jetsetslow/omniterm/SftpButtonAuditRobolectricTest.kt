package com.jetsetslow.omniterm

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.espresso.Espresso
import com.jetsetslow.omniterm.data.ConflictAction
import com.jetsetslow.omniterm.data.ConflictVerdict
import com.jetsetslow.omniterm.data.NetworkShareEntity
import com.jetsetslow.omniterm.data.TransferConflict
import com.jetsetslow.omniterm.data.tunnel.LiveRoutes
import com.jetsetslow.omniterm.data.tunnel.TunnelManager
import com.jetsetslow.omniterm.ui.NetworkShareCard
import com.jetsetslow.omniterm.ui.PasteConflictDialog
import com.jetsetslow.omniterm.ui.SftpFilesTab
import com.jetsetslow.omniterm.ui.theme.MyApplicationTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The Files surfaces show every action the width has room for; only what does not fit is in the More
 * menu, and a destructive action asks first either way.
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
    fun aShareCardShowsEachOfItsActions() {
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
        compose.onNodeWithContentDescription("Test share").performClick()
        compose.onNodeWithContentDescription("Edit share").performClick()
        compose.onNodeWithTag("share.delete.11").performClick()
        compose.waitForIdle()
        assertEquals(1, deleted)
        assertEquals(1, tested)
        assertEquals(1, edited)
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
        compose.onNodeWithTag("share.delete.21").performClick()
        compose.waitForIdle()
        assertEquals(1, deleted)
    }

    @Test
    @Config(sdk = [35], qualifiers = "w411dp-h891dp")
    fun theFilesToolbarFillsItsWidthAndPutsOnlyTheRestInMore() = withSftpModel(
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
        compose.onNodeWithContentDescription("Search this directory").assertExists()
        compose.onNodeWithContentDescription("Show folder sizes").assertExists()
        // No room is left over beside More for another button.
        val more = compose.onNodeWithTag("sftp.toolbar.more").fetchSemanticsNode().boundsInRoot
        val last = compose.onNodeWithTag("sftp.toolbar.sort").fetchSemanticsNode().boundsInRoot
        with(compose.density) { assertTrue("${more.left - last.right} px free", more.left - last.right < 48.dp.toPx()) }

        compose.onNodeWithTag("sftp.toolbar.sort").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("sftp.sort.name.up").assertExists()
        Espresso.pressBack()
        compose.waitForIdle()

        compose.onNodeWithTag("sftp.toolbar.more").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("sftp.toolbar.hidden").assertExists()
        compose.onNodeWithTag("sftp.toolbar.dualPane").assertExists()
        compose.onNodeWithTag("sftp.toolbar.newFolder").assertExists()
        compose.onNodeWithTag("sftp.toolbar.newFile").assertExists()
        compose.onNodeWithTag("sftp.toolbar.selectAll").assertExists()
        compose.onNodeWithTag("sftp.toolbar.bookmark").assertExists()
        compose.onNodeWithTag("sftp.toolbar.sudo").assert(hasText("Turn on sudo mode"))
    }

    @Test
    @Config(sdk = [35], qualifiers = "w411dp-h891dp")
    fun theSelectionBarShowsEveryActionAndDeleteStillAsks() = withSftpModel(
        seed = { model ->
            setModelState(model, "sftpPath", "/home/fixture")
            setModelState(model, "sftpEntries", fixtureFiles())
            model.sftpToggleSelect(model.sftpPicks.keyOf(model.sftpEntries.first { it.name == "aaa.txt" }))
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
        compose.onNodeWithContentDescription("Copy").assertExists()
        compose.onNodeWithContentDescription("Cut").assertExists()
        assertEquals(0, compose.onAllNodesWithTag("sftp.selection.more").fetchSemanticsNodes().size)

        // The four archive formats share one button.
        compose.onNodeWithTag("sftp.selection.archive").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("ZIP archive (.zip)").assertExists()
        compose.onNodeWithTag("sftp.selection.archive.7z").assertExists()
        Espresso.pressBack()
        compose.waitForIdle()

        // Delete still asks before anything is deleted.
        compose.onNodeWithTag("sftp.selection.delete").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Delete 1 item?").assertExists()
    }

    @Test
    fun theFileOptionsDialogShowsEveryActionAndDeleteStillAsks() = withSftpModel(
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
        compose.onNodeWithTag("sftp.file.copy").assertExists()
        compose.onNodeWithTag("sftp.file.cut").assertExists()
        compose.onNodeWithTag("sftp.file.copyPath").assertExists()
        compose.onNodeWithTag("sftp.file.compress").assertExists()

        compose.onNodeWithTag("sftp.file.delete").performScrollTo().performClick()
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
}
