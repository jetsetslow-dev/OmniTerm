package com.jetsetslow.omniterm

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.jetsetslow.omniterm.ui.CheckboxRow
import com.jetsetslow.omniterm.ui.theme.MyApplicationTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.Config

/**
 * A labelled checkbox is one control with its label (#167 did this for the control-mode choice
 * only): a tap on the words toggles it, and a screen reader reads one checkbox named by them. The
 * server form's "Include in Fleet" and every other labelled option use this row.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ServerFormCheckboxRobolectricTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun aTapOnTheLabelOrItsDetailTogglesIt() {
        compose.setContent {
            MyApplicationTheme(darkTheme = false) {
                var on by remember { mutableStateOf(true) }
                CheckboxRow(on, { on = it }, "Include in Fleet", detail = "Off, Fleet leaves this host out.", tag = "server.inFleet")
            }
        }
        val row = compose.onNodeWithTag("server.inFleet")
        row.assertIsOn().assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Checkbox))
        compose.onNodeWithText("Include in Fleet").performClick()
        row.assertIsOff()
        compose.onNodeWithText("Off, Fleet leaves this host out.").performClick()
        row.assertIsOn()
    }
}
