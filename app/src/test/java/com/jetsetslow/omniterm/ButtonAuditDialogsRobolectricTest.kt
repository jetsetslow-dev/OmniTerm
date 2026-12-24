package com.jetsetslow.omniterm

import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.data.TelnetHostEntity
import com.jetsetslow.omniterm.data.serial.SerialSettings
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.AttachTmuxDialog
import com.jetsetslow.omniterm.ui.HostTmuxListing
import com.jetsetslow.omniterm.ui.SerialConnectDialog
import com.jetsetslow.omniterm.ui.TelnetConnectDialog
import com.jetsetslow.omniterm.ui.theme.MyApplicationTheme
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assume.assumeFalse
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The serial and attach-tmux dialogs after the button audit: the serial line settings are one
 * summary row that opens every chip, and the tmux list is refreshed by a Refresh button that is
 * honest about not being a retry.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class ButtonAuditDialogsRobolectricTest {

    @get:Rule val compose = createComposeRule()

    @Before
    fun skipOnAarch64() {
        assumeFalse(
            "Robolectric native runtime is not available on Linux aarch64 hosts.",
            System.getProperty("os.name").equals("Linux", ignoreCase = true) &&
                System.getProperty("os.arch").equals("aarch64", ignoreCase = true),
        )
    }

    @Test
    fun serialLineSettingsAreOneSummaryThatOpensEveryChip() {
        val model = mockk<AppViewModel>(relaxed = true) {
            every { usbSerialAdapters() } returns emptyList()
            every { lastSerialSettings } returns SerialSettings()
        }
        compose.setContent { MyApplicationTheme { SerialConnectDialog(model) } }

        compose.onNodeWithTag("serial.baud").assertExists()
        compose.onNodeWithContentDescription("Common baud rates").performClick()
        compose.onNodeWithTag("serial.baud.9600").performClick()
        compose.onNodeWithTag("serial.baud").assertTextContains("9600")
        compose.onNodeWithText("Data bits").assertDoesNotExist()

        compose.onNodeWithTag("serial.line").performClick()

        compose.onNodeWithText("Data bits").assertExists()
        compose.onNodeWithText("Parity").assertExists()
        compose.onNodeWithText("Stop bits").assertExists()
        listOf("5", "6", "7", "8", "None", "Odd", "Even", "Mark", "Space", "1", "1.5", "2").forEach {
            compose.onNodeWithText(it).assertExists()
        }

        compose.onNodeWithText("7").performClick()
        compose.onNodeWithText("Even").performClick()
        compose.onNodeWithText("2").performClick()
        compose.onNodeWithTag("serial.line.done").performClick()

        compose.onNodeWithText("7-E-2").assertExists()
    }

    @Test
    fun deletingASavedTelnetConnectionAsksFirst() {
        val entry = TelnetHostEntity(id = 7, name = "Switch", host = "switch.invalid", port = 23)
        val model = mockk<AppViewModel>(relaxed = true) {
            every { telnetHosts } returns MutableStateFlow(listOf(entry))
            every { tunnels } returns MutableStateFlow(emptyList())
        }
        compose.setContent { MyApplicationTheme { TelnetConnectDialog(model) } }

        compose.onNodeWithTag("telnet.saved.7.delete").performClick()
        verify(exactly = 0) { model.deleteTelnetHost(any()) }
        compose.onNodeWithTag("confirm.ok").performClick()
        verify(exactly = 1) { model.deleteTelnetHost(entry) }
    }

    @Test
    fun attachTmuxOffersRefreshWhenNothingFailed() {
        val model = mockk<AppViewModel>(relaxed = true) {
            every { tmuxAttachServer } returns ServerEntity(id = 1, name = "fixture", host = "fixture.invalid", username = "fixture")
            every { tmuxAttachListing } returns HostTmuxListing(loading = false, sessions = emptyList())
        }
        compose.setContent { MyApplicationTheme { AttachTmuxDialog(model) } }

        compose.onNodeWithTag("tmux.attach.refresh").assertIsEnabled()
        compose.onNodeWithText("Refresh").assertExists()
        compose.onNodeWithText("Retry").assertDoesNotExist()
    }
}
