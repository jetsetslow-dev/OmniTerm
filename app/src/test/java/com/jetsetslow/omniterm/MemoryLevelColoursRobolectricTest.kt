package com.jetsetslow.omniterm

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithTag
import com.jetsetslow.omniterm.data.HostMetrics
import com.jetsetslow.omniterm.ui.MEMORY_CHART_TAG
import com.jetsetslow.omniterm.ui.MEMORY_GAUGE_TAG
import com.jetsetslow.omniterm.ui.MemoryOccupancyCard
import com.jetsetslow.omniterm.ui.theme.MyApplicationTheme
import com.jetsetslow.omniterm.ui.theme.OmniStatusColors
import com.jetsetslow.omniterm.ui.theme.OmniTheme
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
import kotlin.math.abs

/**
 * Monitor's live memory gauge and chart are coloured by how full memory is, with the theme's status
 * colours: normal up to 70 %, warning above it, critical above 85 %. Both were the warning colour at
 * every level, so 30 % read as a problem (Unit B's device check).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class MemoryLevelColoursRobolectricTest {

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
    fun theGaugeAndTheChartTakeTheColourOfTheLevel() {
        var percent by mutableStateOf(30)
        lateinit var status: OmniStatusColors
        compose.setContent {
            MyApplicationTheme(darkTheme = false) {
                status = OmniTheme.status
                val metrics = HostMetrics(0f, percent * GIB / 100, GIB, 0, 0, 0f, 0f, 0f, 0, 0)
                MemoryOccupancyCard(metrics, listOf(20f, 25f, percent.toFloat()), listOf(1_000L, 2_000L, 3_000L))
            }
        }
        for ((level, expected) in listOf(30 to { status.ok }, 78 to { status.warn }, 92 to { status.error })) {
            percent = level
            compose.waitForIdle()
            val want = expected()
            assertEquals("gauge at $level %", want, gaugeFill())
            val others = listOf(status.ok, status.warn, status.error) - want
            val chart = chartPixels()
            assertTrue("the chart at $level % is drawn in its level's colour", chart.count { near(it, want) } >= 10)
            for (other in others) assertEquals("the chart at $level % has no $other", 0, chart.count { near(it, other) })
        }
    }

    private fun gaugeFill(): Color {
        val pixels = compose.onNodeWithTag(MEMORY_GAUGE_TAG).captureToImage().toPixelMap()
        // Inside the filled part (at least 30 % of the width), clear of the rounded end.
        return pixels[pixels.width / 8, pixels.height / 2]
    }

    private fun chartPixels(): List<Color> {
        val pixels = compose.onNodeWithTag(MEMORY_CHART_TAG).captureToImage().toPixelMap()
        return (0 until pixels.width).flatMap { x -> (0 until pixels.height).map { y -> pixels[x, y] } }
    }

    private fun near(a: Color, b: Color) =
        abs(a.red - b.red) < 0.02f && abs(a.green - b.green) < 0.02f && abs(a.blue - b.blue) < 0.02f && a.alpha > 0.98f

    private companion object {
        const val GIB = 1L shl 30
    }
}
