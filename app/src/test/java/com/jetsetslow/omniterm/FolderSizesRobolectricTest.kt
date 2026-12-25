package com.jetsetslow.omniterm

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.jetsetslow.omniterm.data.FolderSizes
import com.jetsetslow.omniterm.data.SftpFile
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.SftpFilesTab
import com.jetsetslow.omniterm.ui.classifySshConnectionFailure
import com.jetsetslow.omniterm.ui.theme.MyApplicationTheme
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Files' folder sizes, from the button to the rows: progress as they arrive, a total, and an end that is never silent. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp")
class FolderSizesRobolectricTest {
    @get:Rule val compose = createComposeRule()

    private val rest = CompletableDeferred<Unit>()
    private var secondReply = "omniterm_size 1 2048 0\n"
    private val hosts = QuietHosts().apply {
        streamHook = { _, send ->
            send("omniterm_size 0 1024 0\n")
            rest.await()
            if (secondReply.startsWith("omniterm")) send(secondReply)
            secondReply
        }
    }

    @Before
    fun needsNativeGraphics() = assumeFalse(
        "Robolectric native runtime is not available on Linux aarch64 hosts.",
        System.getProperty("os.name").equals("Linux", ignoreCase = true) &&
            System.getProperty("os.arch").equals("aarch64", ignoreCase = true),
    )

    private fun withFiles(body: (AppViewModel) -> Unit) = withSftpModel(
        transport = hosts,
        seed = { model ->
            setModelState(model, "sftpPath", "/srv")
            setModelState(
                model,
                "sftpEntries",
                listOf(
                    SftpFile(name = "movies", isDirectory = true, size = 4096, modDate = "2026-01-01"),
                    SftpFile(name = "music", isDirectory = true, size = 4096, modDate = "2026-01-01"),
                    SftpFile(name = "notes.txt", isDirectory = false, size = 1024 * 1024, modDate = "2026-01-01"),
                ),
            )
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
        compose.onNodeWithContentDescription("Show folder sizes").performClick()
        body(model)
    }

    private fun awaitText(text: String) = compose.waitUntil(10_000) {
        runCatching { compose.onNodeWithText(text, substring = true).assertExists() }.isSuccess
    }

    @Test
    fun sizesAppearOneByOneAndEndInATotal() = withFiles { model ->
        // movies is known, music is being measured: 1 MB file + 1 MB folder.
        awaitText("Measuring folder 2 of 2: music")
        compose.onNodeWithText("2.0 MB so far").assertExists()
        compose.onNodeWithText("Folder · 1.0 MB · 2026-01-01").assertExists()
        compose.onNodeWithText("Folder · measuring… · 2026-01-01").assertExists()

        rest.complete(Unit)
        awaitText("Total: 4.0 MB")
        compose.onNodeWithText("Folder · 2.0 MB · 2026-01-01").assertExists()
        assertEquals(FolderSizes.State.DONE, model.sftpShownFolderSizes?.state)
    }

    @Test
    fun stopKeepsWhatIsKnownAndSaysTheTotalIsAMinimum() = withFiles { model ->
        awaitText("Measuring folder 2 of 2: music")
        compose.onNodeWithTag("sftp.folderSizes.stop").performClick()
        awaitText("Stopped: 1 of 2 folders measured")
        compose.onNodeWithText("Total: at least 2.0 MB").assertExists()

        rest.complete(Unit)
        compose.onNodeWithTag("sftp.folderSizes.again").performClick()
        awaitText("Total: 4.0 MB")
        assertTrue(model.showSftpFolderSizes)
    }

    @Test
    fun aLostConnectionIsSaidAndKeepsWhatIsKnown() {
        secondReply = "SSH Error: connection reset"
        withFiles {
            awaitText("Measuring folder 2 of 2: music")
            rest.complete(Unit)
            awaitText("Stopped: 1 of 2 folders measured")
            awaitText(classifySshConnectionFailure("connection reset").userMessage)
            compose.onNodeWithText("Total: at least 2.0 MB").assertExists()
        }
    }

    @Test
    fun aFailureToStartIsSaidInsteadOfMeasuringForever() {
        hosts.streamHook = { _, _ -> error("The tunnel is down") }
        withFiles { model ->
            awaitText("The tunnel is down")
            assertEquals(FolderSizes.State.FAILED, model.sftpShownFolderSizes?.state)
            compose.onNodeWithTag("sftp.folderSizes.again").assertExists()
        }
    }

    @Test
    fun turningItOffStopsTheMeasurement() = withFiles { model ->
        awaitText("Measuring folder 2 of 2: music")
        compose.onNodeWithContentDescription("Hide folder sizes").performClick()
        compose.waitUntil(10_000) { model.sftpShownFolderSizes == null }
        assertNull(model.sftpShownFolderSizes)
    }
}
