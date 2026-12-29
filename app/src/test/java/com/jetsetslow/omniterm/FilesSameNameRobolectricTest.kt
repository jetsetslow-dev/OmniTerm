package com.jetsetslow.omniterm

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.jetsetslow.omniterm.data.NetworkShareEntity
import com.jetsetslow.omniterm.data.SftpFile
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.SftpFilesTab
import com.jetsetslow.omniterm.ui.SftpScreen
import com.jetsetslow.omniterm.ui.theme.MyApplicationTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** A server that lists two entries with one name: each row is its own, and nothing is deleted or moved on a guess. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp")
class FilesSameNameRobolectricTest {
    @get:Rule val compose = createComposeRule()

    private val refusal = "Two entries here are named \"report.txt\". The server can’t tell them apart, so nothing was changed."

    @Before
    fun nativeRuntime() = assumeFalse(
        "Robolectric native runtime is not available on Linux aarch64 hosts.",
        System.getProperty("os.name").equals("Linux", ignoreCase = true) &&
            System.getProperty("os.arch").equals("aarch64", ignoreCase = true),
    )

    @Test
    fun inFilesOneRowIsTickedAndCutIsRefused() = withSftpModel(seed = ::seedFiles) { model ->
        showFiles(model)
        longPress("report.txt", 0)
        compose.onNodeWithText("1 selected").assertExists()

        compose.onNodeWithTag("sftp.selection.cut").performClick()
        compose.waitForIdle()
        assertEquals(refusal, model.sftpError)
        assertTrue(model.sftpClipboard.isEmpty())

        compose.onNodeWithTag("sftp.selection.copy").performClick()
        compose.waitForIdle()
        assertEquals(listOf("/home/fixture/report.txt"), model.sftpClipboard)
    }

    @Test
    fun aSingleFilesMenuCopiesAndCutsThatFile() = withSftpModel(seed = ::seedFiles) { model ->
        showFiles(model)
        menuAction("sftp.file.copy")
        assertEquals(listOf("/home/fixture/aaa.txt"), model.sftpClipboard)
        assertFalse(model.sftpClipboardIsMove)
        menuAction("sftp.file.cut")
        assertEquals(listOf("/home/fixture/aaa.txt"), model.sftpClipboard)
        assertTrue(model.sftpClipboardIsMove)
    }

    @Test
    fun inSharesOneRowIsTickedAndCutAndDeleteAreRefused() = withSftpModel(
        seed = { model ->
            setModelState(model, "browsingShare", NetworkShareEntity(id = 11, name = "media", address = "nas.invalid", sharePath = "media"))
            setModelState(model, "sharePath", "/films")
            setModelState(model, "shareEntries", sameNames())
            model.activeSftpTab = 2
        },
    ) { model ->
        show { SftpScreen(model) }
        longPress("report.txt", 1)
        compose.onNodeWithText("1 selected").assertExists()

        compose.onNodeWithTag("share.selection.cut").performClick()
        compose.waitForIdle()
        assertEquals(refusal, model.shareError)
        assertTrue(model.crossClipboard.isEmpty())

        compose.runOnUiThread { model.shareDeleteSelected() }
        compose.waitForIdle()
        assertEquals(refusal, model.shareError)
        assertFalse(model.shareOpRunning)
    }

    private fun sameNames() = listOf(
        SftpFile(name = "aaa.txt", isDirectory = false, size = 1, modDate = ""),
        SftpFile(name = "report.txt", isDirectory = false, size = 10, modDate = ""),
        SftpFile(name = "report.txt", isDirectory = false, size = 20, modDate = ""),
    )

    private fun seedFiles(model: AppViewModel) {
        model.selectedServerId = model.servers.value.single().id
        setModelState(model, "sftpPath", "/home/fixture")
        setModelState(model, "sftpEntries", sameNames())
    }

    private fun showFiles(model: AppViewModel) = show { SftpFilesTab(model) }

    private fun show(content: @androidx.compose.runtime.Composable () -> Unit) {
        compose.setContent {
            MyApplicationTheme(darkTheme = false) {
                CompositionLocalProvider(LocalLifecycleOwner provides AnyThreadLifecycle) { content() }
            }
        }
        compose.waitForIdle()
    }

    private fun longPress(name: String, row: Int) {
        val rows = compose.onAllNodesWithText(name)
        rows.assertCountEquals(2)
        rows[row].performSemanticsAction(SemanticsActions.OnLongClick)
        compose.waitForIdle()
    }

    /** The first row's menu: aaa.txt. */
    private fun menuAction(tag: String) {
        compose.onAllNodesWithContentDescription("File options")[0].performClick()
        compose.waitForIdle()
        compose.onNodeWithTag(tag).performScrollTo().performClick()
        compose.waitForIdle()
    }
}
