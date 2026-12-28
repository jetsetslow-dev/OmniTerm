package com.jetsetslow.omniterm

import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.jetsetslow.omniterm.ui.MetricBar
import com.jetsetslow.omniterm.ui.MetricBarRow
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

/** A host card's CPU, RAM, DISK and TEMP figures keep their labels at every text size. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h800dp")
class MetricBarRowRobolectricTest {
    @get:Rule val compose = createComposeRule()

    @Before
    fun skipOnAarch64() {
        assumeFalse(
            "Robolectric native runtime is not available on Linux aarch64 hosts.",
            System.getProperty("os.name").equals("Linux", ignoreCase = true) &&
                System.getProperty("os.arch").equals("aarch64", ignoreCase = true),
        )
    }

    @Test fun fourFitOnOneLineAtTheNormalSize() = assertEquals(1, linesOf(width = 363, fontScale = 1f))

    @Test fun largeTextOnANarrowScreenTakesTwoLines() = assertEquals(2, linesOf(width = 272, fontScale = 2f))

    /** Shows the row, checks that no label or value is cut, and returns how many lines it took. */
    private fun linesOf(width: Int, fontScale: Float): Int {
        compose.setContent {
            MyApplicationTheme {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
                    MetricBarRow(Modifier.width(width.dp)) {
                        FIGURES.forEach { (label, value) -> MetricBar(value, label, Modifier.weight(1f), percent = 50f) }
                    }
                }
            }
        }
        FIGURES.flatMap { it.toList() }.forEach { text ->
            val layouts = mutableListOf<TextLayoutResult>()
            val node = compose.onNodeWithText(text, useUnmergedTree = true).fetchSemanticsNode()
            node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(layouts)
            assertFalse("\"$text\" is cut at $width dp and text size $fontScale", layouts.single().isLineEllipsized(0))
        }
        return FIGURES.map { (label, _) ->
            compose.onNodeWithText(label, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot.top
        }.distinct().size
    }

    private companion object {
        val FIGURES = listOf("CPU" to "100%", "RAM" to "87%", "DISK" to "99%", "TEMP" to "65°C")
    }
}
