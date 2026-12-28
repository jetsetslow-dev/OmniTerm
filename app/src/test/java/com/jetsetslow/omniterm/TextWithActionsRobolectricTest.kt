package com.jetsetslow.omniterm

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.jetsetslow.omniterm.ui.TextWithActions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** A card's buttons leave its text room for whole words: beside it when both fit, else below it. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w400dp-h800dp")
class TextWithActionsRobolectricTest {

    @get:Rule val compose = createComposeRule()

    private fun show(width: Int, scale: Float) {
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, scale)) {
                Box(Modifier.width(width.dp)) {
                    TextWithActions(170.dp, 150.dp, text = { Text("Upgrade check") }) {
                        Box(Modifier.size(170.dp, 48.dp).testTag("buttons"))
                    }
                }
            }
        }
    }

    @Test
    fun buttonsStandBesideTheTextWhenBothFit() {
        show(360, 1f)
        val text = compose.onNodeWithText("Upgrade check").getUnclippedBoundsInRoot()
        val buttons = compose.onNodeWithTag("buttons").getUnclippedBoundsInRoot()
        assertTrue("$text $buttons", buttons.left >= text.right && buttons.top < text.bottom)
        assertEquals(360f, buttons.right.value, 1f)
    }

    @Test
    fun largeTextOnANarrowScreenPutsTheButtonsBelow() {
        show(264, 2f)
        val text = compose.onNodeWithText("Upgrade check").getUnclippedBoundsInRoot()
        val buttons = compose.onNodeWithTag("buttons").getUnclippedBoundsInRoot()
        assertTrue("$text $buttons", buttons.top >= text.bottom)
        assertEquals(264f, buttons.right.value, 1f)
    }
}
