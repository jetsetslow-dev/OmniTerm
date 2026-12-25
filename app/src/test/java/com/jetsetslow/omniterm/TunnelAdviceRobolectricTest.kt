package com.jetsetslow.omniterm

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.onNodeWithTag
import com.jetsetslow.omniterm.data.TunnelEntity
import com.jetsetslow.omniterm.data.TunnelKinds
import com.jetsetslow.omniterm.data.tunnel.TunnelStates
import com.jetsetslow.omniterm.data.tunnel.TunnelStatus
import com.jetsetslow.omniterm.ui.TunnelCard
import com.jetsetslow.omniterm.ui.theme.MyApplicationTheme
import org.junit.Assume.assumeFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * A Tailscale tunnel whose control server is a Headscale older than 0.29.8 says so on its card,
 * quietly and while it runs (the tunnel library's advice): it is no failure, so it is not shown as
 * the tunnel's problem, and the tunnel's buttons stay.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class TunnelAdviceRobolectricTest {

    @get:Rule val composeTestRule = createComposeRule()

    @Test
    fun aTunnelShowsItsAdviceWhileRunningAndNothingWithoutIt() {
        assumeFalse("Robolectric native runtime is not available on Linux aarch64 hosts.", isLinuxAarch64())
        val tunnel = TunnelEntity(id = 7, name = "Home tailnet", kind = TunnelKinds.TAILSCALE, config = "")
        val advice = "This Headscale server is version 0.27.1. Update Headscale to 0.29.8 or newer."
        val running = TunnelStatus(0, 0, 0, 0, TunnelStates.RUNNING, addresses = "100.64.0.2", advice = advice)
        val status = mutableStateOf(running)
        composeTestRule.setContent {
            MyApplicationTheme {
                TunnelCard(
                    tunnel = tunnel, status = status.value, problem = null, users = emptyList(), homeWifiNow = null,
                    onConnect = {}, onEdit = {}, onStop = {}, onDelete = {},
                )
            }
        }
        composeTestRule.onNodeWithTag("vpn.advice.7").assertTextEquals(advice)
        composeTestRule.onNodeWithTag("vpn.problem.7").assertDoesNotExist()
        composeTestRule.onNodeWithTag("vpn.stop.7").assertExists()

        status.value = running.copy(advice = "")
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("vpn.advice.7").assertDoesNotExist()
    }

    private fun isLinuxAarch64(): Boolean =
        System.getProperty("os.name").equals("Linux", ignoreCase = true) &&
            System.getProperty("os.arch").equals("aarch64", ignoreCase = true)
}
