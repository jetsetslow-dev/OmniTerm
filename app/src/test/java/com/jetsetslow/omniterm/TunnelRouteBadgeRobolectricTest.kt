package com.jetsetslow.omniterm

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import com.jetsetslow.omniterm.data.tunnel.LiveRoute
import com.jetsetslow.omniterm.ui.TUNNEL_BADGE_TAG
import com.jetsetslow.omniterm.ui.TunnelRouteBadge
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

/**
 * The one tunnel badge every screen shows (owner, 2026-11-23, item 4): there only while the
 * connection goes through a tunnel, and named for a screen reader even where it is the icon alone.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class TunnelRouteBadgeRobolectricTest {

    @get:Rule val composeTestRule = createComposeRule()

    @Before
    fun skipOnAarch64() {
        assumeFalse(
            "Robolectric native runtime is not available on Linux aarch64 hosts.",
            System.getProperty("os.name").equals("Linux", ignoreCase = true) &&
                System.getProperty("os.arch").equals("aarch64", ignoreCase = true),
        )
    }

    @Test
    fun theBadgeNamesItsTunnelAndGoesWhenTheConnectionGoesDirect() {
        var route by mutableStateOf<LiveRoute?>(LiveRoute(3, "home-wg"))
        composeTestRule.setContent { MyApplicationTheme { TunnelRouteBadge(route) } }
        composeTestRule.onNodeWithContentDescription("Connected through tunnel home-wg").assertExists()
        route = null
        composeTestRule.waitForIdle()
        assertEquals("no badge for a direct connection", 0, composeTestRule.onAllNodesWithTag(TUNNEL_BADGE_TAG).fetchSemanticsNodes().size)
    }

    /** Where a row has no room for the name, the icon alone still says which tunnel. */
    @Test
    fun theCompactBadgeIsNamedForAScreenReader() {
        composeTestRule.setContent { MyApplicationTheme { TunnelRouteBadge(LiveRoute(3, "office-nebula"), compact = true) } }
        composeTestRule.onNodeWithTag(TUNNEL_BADGE_TAG).assertExists()
        composeTestRule.onNodeWithContentDescription("Connected through tunnel office-nebula").assertExists()
    }
}
