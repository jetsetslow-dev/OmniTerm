package com.jetsetslow.omniterm

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.jetsetslow.omniterm.ui.DeviceFormDialog
import com.jetsetslow.omniterm.ui.theme.MyApplicationTheme
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeFalse
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog

/** Back on the SNMP and Proxmox form used to drop what was typed without a question. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class DeviceFormDialogBackRobolectricTest {

    @get:Rule val compose = createComposeRule()

    private var closed by mutableStateOf(0)

    @Before
    fun skipOnAarch64() {
        assumeFalse(
            "Robolectric native runtime is not available on Linux aarch64 hosts.",
            System.getProperty("os.name").equals("Linux", ignoreCase = true) &&
                System.getProperty("os.arch").equals("aarch64", ignoreCase = true),
        )
    }

    @Test
    fun backWithChangesAsksBeforeItCloses() {
        pressBackOnTheForm(changed = true)
        assertEquals("closed without asking", 0, closed)
        compose.onNodeWithText("Discard").performClick()
        compose.runOnIdle { assertEquals("Discard closes it", 1, closed) }
    }

    @Test
    fun backWithoutChangesClosesAtOnce() {
        pressBackOnTheForm(changed = false)
        assertEquals("closed", 1, closed)
        assertEquals("asked for nothing", 0, compose.onAllNodesWithText("Discard").fetchSemanticsNodes().size)
    }

    private fun pressBackOnTheForm(changed: Boolean) {
        compose.setContent {
            MyApplicationTheme {
                DeviceFormDialog("Add device", "device", null, false, { changed }, {}, { closed++ }) {}
            }
        }
        compose.waitForIdle()
        @Suppress("DEPRECATION")
        compose.runOnUiThread { ShadowDialog.getLatestDialog().onBackPressed() }
        compose.waitForIdle()
    }
}
