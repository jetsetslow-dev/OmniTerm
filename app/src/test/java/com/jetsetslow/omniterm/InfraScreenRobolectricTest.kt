package com.jetsetslow.omniterm

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import com.jetsetslow.omniterm.ui.InfraSectionPicker
import com.jetsetslow.omniterm.ui.OmniSection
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

/** Infra's navigation: the sections are one menu with the rest of them inside. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w320dp-h800dp")
class InfraScreenRobolectricTest {
    @get:Rule val compose = createComposeRule()

    @Before
    fun skipOnAarch64() = assumeFalse(
        "Robolectric native runtime is not available on Linux aarch64 hosts.",
        System.getProperty("os.name").equals("Linux", ignoreCase = true) &&
            System.getProperty("os.arch").equals("aarch64", ignoreCase = true),
    )

    private val sections = listOf(
        OmniSection("Ansible", "infra.section.ansible"),
        OmniSection("Containers", "infra.section.containers"),
        OmniSection("Kubernetes", "infra.section.kubernetes"),
        OmniSection("Terraform", "infra.section.terraform"),
    )

    /** One section is on screen; all four are in its menu, and picking one closes it on the new label. */
    @Test
    fun theSectionsAreOneMenu() {
        var selected by mutableStateOf(0)
        var picked = -1
        compose.setContent {
            MyApplicationTheme { InfraSectionPicker(sections, selected, onSelect = { selected = it; picked = it }) }
        }
        compose.onNodeWithTag("infra.section.picker").assertTextEquals("Ansible")
        sections.forEach { compose.onNodeWithTag(it.testTag).assertDoesNotExist() }
        compose.onNodeWithTag("infra.section.picker").performClick()
        compose.waitForIdle()
        sections.forEach { compose.onNodeWithTag(it.testTag).assertExists() }
        compose.onNodeWithTag("infra.section.terraform").performClick()
        compose.waitForIdle()
        assertEquals(3, picked)
        compose.onNodeWithTag("infra.section.picker").assertTextEquals("Terraform")
        compose.onAllNodesWithTag("infra.section.terraform").assertCountEquals(0)
    }
}
