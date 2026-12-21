package com.jetsetslow.omniterm

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import com.jetsetslow.omniterm.ui.ScreenSwipeHost
import com.jetsetslow.omniterm.ui.ScrollToTopOnChange
import com.jetsetslow.omniterm.ui.rememberSwipeMotion
import com.jetsetslow.omniterm.ui.theme.MyApplicationTheme
import kotlinx.coroutines.runBlocking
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
 * Owner report Dec 21: Back, or a tab tapped again, showed the screen scrolled back to the top.
 * The screen host dropped every screen's saved state when it left, so each return started over.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h640dp")
class ScreenStateRetentionRobolectricTest {
    @get:Rule val composeRule = createComposeRule()

    @Before
    fun skipOnAarch64() {
        assumeFalse(
            "Robolectric native runtime is not available on Linux aarch64 hosts.",
            System.getProperty("os.name").equals("Linux", ignoreCase = true) &&
                System.getProperty("os.arch").equals("aarch64", ignoreCase = true),
        )
    }

    private enum class Place { List, Other, Popped }

    private var place by mutableStateOf(Place.List)
    private var folder by mutableStateOf("/")
    private var seed = 0
    private var otherBorn = -1
    private var poppedBorn = -1
    private var list: LazyListState? = null

    private fun show() {
        composeRule.setContent {
            MyApplicationTheme {
                ScreenSwipeHost(place, rememberSwipeMotion(), keep = { it != Place.Popped }) { shown ->
                    when (shown) {
                        Place.List -> {
                            val state = rememberLazyListState()
                            list = state
                            ScrollToTopOnChange(state, folder)
                            LazyColumn(Modifier.fillMaxSize(), state = state) {
                                items(200) { Text("Row $it") }
                            }
                        }
                        Place.Other, Place.Popped -> {
                            // Saved once, when this screen's state is first created.
                            val born = rememberSaveable { seed }
                            if (shown == Place.Other) otherBorn = born else poppedBorn = born
                            Text("$shown $born")
                        }
                    }
                }
            }
        }
        composeRule.waitForIdle()
    }

    private fun go(to: Place) {
        place = to
        composeRule.mainClock.advanceTimeBy(2_000)
        composeRule.waitForIdle()
    }

    private fun scrollListTo(index: Int) {
        composeRule.runOnIdle { runBlocking { list!!.scrollToItem(index) } }
        composeRule.waitForIdle()
    }

    @Test
    fun aListLeftAndReturnedToIsWhereTheUserLeftIt() {
        show()
        scrollListTo(60)
        go(Place.Other)
        go(Place.List)
        assertEquals(60, list!!.firstVisibleItemIndex)
    }

    @Test
    fun anotherFolderStillStartsAtTheTop() {
        show()
        scrollListTo(60)
        go(Place.Other)
        go(Place.List)
        folder = "/etc"
        composeRule.waitForIdle()
        assertEquals(0, list!!.firstVisibleItemIndex)
    }

    @Test
    fun aScreenBackHasClosedOpensFreshButAKeptOneDoesNot() {
        seed = 1
        show()
        go(Place.Other)
        go(Place.Popped)
        go(Place.List)
        seed = 2
        go(Place.Other)
        go(Place.Popped)
        assertEquals(1, otherBorn)
        assertEquals(2, poppedBorn)
    }
}
