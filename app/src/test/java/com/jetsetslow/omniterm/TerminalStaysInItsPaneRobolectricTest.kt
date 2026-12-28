package com.jetsetslow.omniterm

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import com.jetsetslow.omniterm.data.term.TerminalEmulator
import com.jetsetslow.omniterm.ui.TerminalCanvas
import com.jetsetslow.omniterm.ui.theme.MyApplicationTheme
import com.jetsetslow.omniterm.ui.theme.TerminalPalette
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
 * A split pane has its header (name, pick, background, close) above the terminal. The terminal
 * filled its background without a clip, so it painted over the header of its own pane.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class TerminalStaysInItsPaneRobolectricTest {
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
    fun theTerminalDoesNotPaintOverTheHeaderAboveIt() {
        compose.setContent {
            MyApplicationTheme {
                Column(Modifier.size(200.dp).testTag("pane")) {
                    Box(Modifier.fillMaxWidth().height(48.dp).background(Color.Red))
                    TerminalCanvas(
                        snapshot = TerminalEmulator(10, 4).snapshot(),
                        palette = TerminalPalette(background = Color.Blue, foreground = Color.Blue, cursor = Color.Blue),
                        cursorOn = false,
                        cellWidthPx = 10f,
                        cellHeightPx = 20f,
                        fontSizePx = 14f,
                        modifier = Modifier.fillMaxWidth().height(100.dp),
                    )
                }
            }
        }
        val pixels = compose.onNodeWithTag("pane").captureToImage().toPixelMap()
        val middle = pixels.width / 2
        assertEquals("the header", Color.Red, pixels[middle, pixels.height * 24 / 200])
        assertEquals("the terminal", Color.Blue, pixels[middle, pixels.height * 100 / 200])
    }
}
