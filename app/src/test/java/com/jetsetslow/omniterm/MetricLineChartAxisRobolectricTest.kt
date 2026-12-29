package com.jetsetslow.omniterm

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.jetsetslow.omniterm.ui.DAY_MS
import com.jetsetslow.omniterm.ui.MetricLineChart
import com.jetsetslow.omniterm.ui.chartEndpointLabels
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

    /** The start and end of a 30-day chart ran into each other ("02:28Dec 29"), and the end one wrapped into three lines. */
    private fun assertEndpointsApart(scale: Float, lines: Int) {
        val end = 1_798_000_000_000L
        val (first, last) = chartEndpointLabels(listOf(end - 30 * DAY_MS, end))
        compose.setContent {
            val own = LocalDensity.current
            MyApplicationTheme {
                CompositionLocalProvider(LocalDensity provides Density(own.density, fontScale = scale)) {
                    Box(Modifier.width(250.dp)) {
                        MetricLineChart(points = listOf(10f, 40f), timestamps = listOf(end - DAY_MS, end), window = end - 30 * DAY_MS to end)
                    }
                }
            }
        }
        val (from, to) = listOf(first, last).map { compose.onNodeWithText(it, useUnmergedTree = true).fetchSemanticsNode() }
        val chart = compose.onRoot().fetchSemanticsNode().boundsInRoot
        // Where the letters are, not the boxes around them.
        fun edges(node: SemanticsNode) = node.textLayouts().single().let { text ->
            val rows = 0 until text.lineCount
            node.positionInRoot.x + rows.minOf(text::getLineLeft) to node.positionInRoot.x + rows.maxOf(text::getLineRight)
        }
        val gap = with(compose.density) { 4.dp.toPx() }
        assertTrue("the two dates touch: ${edges(from)} and ${edges(to)}", edges(to).first - edges(from).second >= gap)
        assertEquals("the end date sits at the chart's end", chart.left + with(compose.density) { 250.dp.toPx() }, edges(to).second, 2f)
        listOf(from, to).forEach { assertEquals("lines at scale $scale", lines, it.textLayouts().single().lineCount) }
    }

    @Test fun theDatesStayApartAt200Percent() = assertEndpointsApart(2f, lines = 2)

    @Test fun theDatesFitOnOneLineAtNormalText() = assertEndpointsApart(1f, lines = 1)
}
