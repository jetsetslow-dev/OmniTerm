package com.jetsetslow.omniterm

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.jetsetslow.omniterm.ui.OmniSection
import com.jetsetslow.omniterm.ui.OmniSectionChips
import com.jetsetslow.omniterm.ui.theme.MyApplicationTheme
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

/**
 * Infra's section chips on a narrow phone at font 1.8: they wrapped to a second row, which made
 * the header tall. They must scroll in one row instead, with the selected chip in view.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w320dp-h800dp")
class OmniSectionChipsRobolectricTest {

    @get:Rule val compose = createComposeRule()

    @Before
    fun skipOnAarch64() {
        assumeFalse(
            "Robolectric native runtime is not available on Linux aarch64 hosts.",
            System.getProperty("os.name").equals("Linux", ignoreCase = true) &&
                System.getProperty("os.arch").equals("aarch64", ignoreCase = true),
        )
    }

    private val sections = listOf(
        OmniSection("Ansible", "infra.section.ansible"),
        OmniSection("Containers", "infra.section.containers"),
        OmniSection("Kubernetes", "infra.section.kubernetes"),
        OmniSection("Terraform", "infra.section.terraform"),
    )

    private fun show(selected: () -> Int, onSelect: (Int) -> Unit = {}) {
        compose.setContent {
            val density = LocalDensity.current
            MyApplicationTheme {
                CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 1.8f)) {
                    Box(Modifier.width(320.dp)) { OmniSectionChips(sections, selected(), onSelect) }
                }
            }
        }
        compose.waitForIdle()
    }

    /** Whole, not merely touching the visible part: what is cut off is cut from boundsInRoot. */
    private fun assertWhole(tag: String) {
        val node = compose.onNodeWithTag(tag).fetchSemanticsNode()
        assertEquals("$tag is cut off", node.size.width.toFloat(), node.boundsInRoot.width, 1f)
    }

    /** The screen can open on any section (a widget, a restored screen), before the row knows its own length. */
    @Test
    fun theChipSelectedOnOpeningIsWhole() {
        show({ 3 })
        assertWhole("infra.section.terraform")
    }

    @Test
    fun everyChipIsWholeWhenSelected() {
        var selected by mutableIntStateOf(0)
        show({ selected })
        for (index in listOf(1, 2, 3, 2, 1, 0)) {
            selected = index
            compose.waitForIdle()
            assertWhole(sections[index].testTag)
        }
    }

    @Test
    fun theChipsStayInOneRowAndTheSelectedOneIsVisible() {
        var selected by mutableIntStateOf(0)
        show({ selected }, { selected = it })
        val tops = sections.mapNotNull { section ->
            compose.onAllNodesWithTag(section.testTag).fetchSemanticsNodes().firstOrNull()?.boundsInRoot?.top
        }
        assertTrue("no chip was laid out", tops.isNotEmpty())
        assertEquals("the chips wrap to a second row", 1, tops.distinct().size)
        selected = 3
        compose.waitForIdle()
        compose.onNodeWithTag("infra.section.terraform").assertIsDisplayed()
    }
}
