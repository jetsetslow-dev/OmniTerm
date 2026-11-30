package com.jetsetslow.omniterm

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.input.ImeAction
import com.jetsetslow.omniterm.ui.FindBarInput
import com.jetsetslow.omniterm.ui.OmniPasswordField
import com.jetsetslow.omniterm.ui.OmniSecretField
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
 * The password and find fields moved off the value-based text fields Compose 1.13 deprecates, and
 * keep their callers' plain-String contract: typing reaches the caller, a value the caller sets
 * replaces the text, a value it keeps differently (trimmed, refused) is what shows, a password
 * stays hidden until shown, a filter keeps only what it allows, and the keyboard's action sees the
 * text as typed. The password-field and find-field cases also pass on the value-based fields.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class ValueTextFieldsRobolectricTest {

    @get:Rule val compose = createComposeRule()

    @Before
    fun skipOnAarch64() {
        assumeFalse(
            "Robolectric native runtime is not available on Linux aarch64 hosts.",
            System.getProperty("os.name").equals("Linux", ignoreCase = true) &&
                System.getProperty("os.arch").equals("aarch64", ignoreCase = true),
        )
    }

    /** The text as the field draws it (a hidden password as dots). */
    private fun shown(tag: String): String {
        val layouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithTag(tag).fetchSemanticsNode().config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(layouts)
        return layouts.firstOrNull()?.layoutInput?.text?.text.orEmpty()
    }

    @Test
    fun aPasswordIsHiddenUntilShownAndFollowsItsCaller() {
        var value by mutableStateOf("")
        var keepAs: (String) -> String = { it }
        compose.setContent {
            MyApplicationTheme(darkTheme = false) {
                OmniPasswordField(value, { value = keepAs(it) }, "Password", Modifier.testTag(PW))
            }
        }
        compose.onNodeWithTag(PW).performTextInput("hunter2")
        compose.waitForIdle()
        assertEquals("typing reaches the caller", "hunter2", value)
        assertTrue("marked as a password", compose.onNodeWithTag(PW).fetchSemanticsNode().config.contains(SemanticsProperties.Password))
        assertEquals("hidden, one dot a letter", 7, shown(PW).length)
        assertFalse("hidden: ${shown(PW)}", shown(PW).contains("hunter"))

        compose.onNodeWithContentDescription("Show password").performClick()
        compose.waitForIdle()
        assertEquals("shown once Show is tapped", "hunter2", shown(PW))

        value = ""
        compose.waitForIdle()
        assertEquals("a value the caller sets replaces the text", "", shown(PW))

        keepAs = { it.trim() }
        compose.onNodeWithTag(PW).performTextInput("abc ")
        compose.waitForIdle()
        assertEquals("abc", value)
        assertEquals("what the caller kept is what shows", "abc", shown(PW))

        keepAs = { value }
        compose.onNodeWithTag(PW).performTextInput("x")
        compose.waitForIdle()
        assertEquals("abc", value)
        assertEquals("a refused edit does not stay on screen", "abc", shown(PW))
    }

    @Test
    fun aFindFieldFollowsItsCallerAndSearchesWhatWasTyped() {
        var query by mutableStateOf("")
        var searched: String? = null
        compose.setContent {
            MyApplicationTheme(darkTheme = false) {
                FindBarInput(query, { query = it }, "Find", Modifier, Modifier.testTag(FIND), onSearch = { searched = query })
            }
        }
        compose.onNodeWithTag(FIND).performTextInput("error")
        compose.onNodeWithTag(FIND).performImeAction()
        compose.waitForIdle()
        assertEquals("error", query)
        assertEquals("Search sees the text as typed", "error", searched)
        query = "warn"
        compose.waitForIdle()
        assertEquals("warn", shown(FIND))
    }

    @Test
    fun aFilteredSecretKeepsWhatItAllowsAndItsActionSeesTheTextTyped() {
        var pin by mutableStateOf("")
        var submitted: String? = null
        compose.setContent {
            MyApplicationTheme(darkTheme = false) {
                OmniSecretField(
                    value = pin,
                    onValueChange = { pin = it },
                    filter = { s -> s.filter(Char::isDigit).take(4) },
                    imeAction = ImeAction.Done,
                    onImeAction = { submitted = pin },
                    modifier = Modifier.testTag(PIN),
                )
            }
        }
        compose.onNodeWithTag(PIN).performTextInput("12a345")
        compose.onNodeWithTag(PIN).performImeAction()
        compose.waitForIdle()
        assertEquals("1234", pin)
        assertEquals("Done sees the PIN as typed", "1234", submitted)
        assertEquals("four hidden digits", 4, shown(PIN).length)
        assertFalse("hidden: ${shown(PIN)}", shown(PIN).contains("1"))
    }

    private companion object {
        const val PW = "values.password"
        const val FIND = "values.find"
        const val PIN = "values.pin"
    }
}
