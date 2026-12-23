package com.jetsetslow.omniterm

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.data.TunnelKinds
import com.jetsetslow.omniterm.ui.AddTunnelDialog
import com.jetsetslow.omniterm.ui.HostPowerDialog
import com.jetsetslow.omniterm.ui.theme.MyApplicationTheme
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeFalse
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** At large text on a phone held sideways, a dialog's body scrolls and says that there is more. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w800dp-h360dp-land")
class LargeTextDialogsRobolectricTest {

    @get:Rule val compose = createComposeRule()

    @Before
    fun largeText() {
        assumeFalse(
            "Robolectric native runtime is not available on Linux aarch64 hosts.",
            System.getProperty("os.name").equals("Linux", ignoreCase = true) &&
                System.getProperty("os.arch").equals("aarch64", ignoreCase = true),
        )
        RuntimeEnvironment.setFontScale(1.8f)
    }

    @Test
    fun everyTunnelKindCanBeReached() {
        var picked = ""
        compose.setContent { MyApplicationTheme { AddTunnelDialog(onDismiss = {}, onPick = { picked = it }) } }

        compose.onNodeWithText("More below", substring = true).assertIsDisplayed()
        compose.onNodeWithTag("vpn.add.access").performScrollTo().assertIsDisplayed().performClick()

        compose.runOnIdle { assertEquals(TunnelKinds.CLOUDFLARE_ACCESS, picked) }
    }

    @Test
    fun theShutDownQuestionCanBeReadToItsEnd() {
        compose.setContent {
            MyApplicationTheme {
                HostPowerDialog(
                    srv = ServerEntity(name = "A host with a fairly long name", host = "host.invalid", username = "fixture"),
                    shutDown = true, command = "sudo poweroff", canWake = false, onConfirm = {}, onDismiss = {},
                )
            }
        }

        compose.onNodeWithText("More below", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Shut down").assertIsDisplayed()
        compose.onNodeWithText("sudo poweroff", substring = true).performScrollTo()
    }
}
