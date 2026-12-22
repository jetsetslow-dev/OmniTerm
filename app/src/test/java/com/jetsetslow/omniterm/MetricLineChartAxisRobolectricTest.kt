package com.jetsetslow.omniterm

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.jetsetslow.omniterm.ui.MetricLineChart
import com.jetsetslow.omniterm.ui.theme.MyApplicationTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assume.assumeFalse
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The chart's Y axis labels at font 1.8: the 28 dp gutter cut "100" to "10" and "50" to "5".
 * They must be readable in full at every font scale.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w320dp-h800dp")
class MetricLineChartAxisRobolectricTest {

    @get:Rule val compose = createComposeRule()

    @Before
    fun skipOnAarch64() {
        assumeFalse(
            "Robolectric native runtime is not available on Linux aarch64 hosts.",
            System.getProperty("os.name").equals("Linux", ignoreCase = true) &&
                System.getProperty("os.arch").equals("aarch64", ignoreCase = true),
        )
    }

    /** [density] null is the device's own. */
    private fun assertAxisReadable(scale: Float, density: Float? = null, maxY: Float = 100f) {
        compose.setContent {
            val own = LocalDensity.current
            MyApplicationTheme {
                CompositionLocalProvider(LocalDensity provides Density(density ?: own.density, fontScale = scale)) {
                    Box(Modifier.width(320.dp)) {
                        MetricLineChart(points = listOf(10f, 40f, 20f), label = "CPU", maxY = maxY)
                    }
                }
            }
        }
        compose.waitForIdle()
        val layouts = compose.onRoot().fetchSemanticsNode().textLayouts()
        val axis = layouts.filter { it.layoutInput.text.text in setOf("${maxY.toInt()}", "${(maxY / 2).toInt()}", "0") }
        assertEquals("all three Y axis labels are laid out", 3, axis.size)
        axis.forEach {
            assertFalse(
                "cut at scale $scale: '${it.layoutInput.text.text}' (${it.size}, constraints ${it.layoutInput.constraints})",
                it.isCut() || it.runsPastItsWidth(),
            )
        }
    }

    @Test fun theAxisLabelsAreWholeAt180Percent() = assertAxisReadable(1.8f)

    @Test fun theAxisLabelsAreWholeAt200Percent() = assertAxisReadable(2.0f)

    /** Common phones have 2.625 px per dp, where a width in dp can come back a pixel short; long labels, past the 28 dp minimum. */
    @Test fun theAxisLabelsAreWholeAtAnUnevenDensity() = assertAxisReadable(1.8f, density = 2.625f, maxY = 10_000f)

    /** At normal text the chart keeps the height it always had: 56 dp from the top label to the bottom of the last. */
    @Test
    fun theChartKeepsItsHeightAtNormalText() {
        assertAxisReadable(1f)
        val labels = compose.onRoot(useUnmergedTree = true).fetchSemanticsNode().let { root ->
            generateSequence(listOf(root)) { level -> level.flatMap { it.children }.ifEmpty { null } }.flatten().toList()
        }.filter { node -> node.children.isEmpty() && node.textLayouts().singleOrNull()?.layoutInput?.text?.text in setOf("100", "0") }
        assertEquals(2, labels.size)
        val height = labels.maxOf { it.boundsInRoot.bottom } - labels.minOf { it.boundsInRoot.top }
        assertEquals(with(compose.density) { 56.dp.toPx() }, height, 1f)
    }
}
