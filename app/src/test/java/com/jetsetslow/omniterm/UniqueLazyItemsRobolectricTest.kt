package com.jetsetslow.omniterm

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import com.jetsetslow.omniterm.data.RemoteParsers
import com.jetsetslow.omniterm.data.SimDockerImage
import com.jetsetslow.omniterm.ui.uniqueItems
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Containers → Images crashed while scrolling: `docker images` lists an image once per tag, so one
 * image ID came twice, and the list keyed its rows by ID. The same listing, scrolled to its end,
 * crashes a plain keyed LazyColumn and not one built with `uniqueItems`.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class UniqueLazyItemsRobolectricTest {
    @get:Rule val composeTestRule = createComposeRule()

    /** Twenty images, then one image under two tags, as `docker images` lists them. */
    private val images: List<SimDockerImage> = RemoteParsers.parseDockerImages(
        (1..20).joinToString("\n") { "docker\tsha256:${"%012x".format(it)}abcdef\tapp$it\tlatest\t10MB\t2 days ago" } +
            "\ndocker\tsha256:20efdcdbcc28aaaa\tghcr.io/example/web\tlatest\t187MB\t3 weeks ago" +
            "\ndocker\tsha256:20efdcdbcc28aaaa\tghcr.io/example/web\t1.4\t187MB\t3 weeks ago",
    )

    private lateinit var state: LazyListState

    @Test
    fun anImageUnderTwoTagsScrollsIntoViewWithUniqueItems() {
        assumeFalse("Robolectric native runtime is not available on Linux aarch64 hosts.", isLinuxAarch64())
        assertEquals("the image is listed once per tag", 2, images.count { it.id == "20efdcdbcc28" })
        composeTestRule.setContent {
            state = rememberLazyListState()
            LazyColumn(state = state, modifier = Modifier.height(300.dp)) {
                // The key the Images list used before: runtime and ID only, the worst case.
                uniqueItems(images, key = { "${it.runtime}:${it.id}" }) { img ->
                    Text("${img.repository}:${img.tag}", Modifier.fillMaxWidth().height(60.dp))
                }
            }
        }
        scrollToEnd()

        composeTestRule.onNodeWithText("ghcr.io/example/web:latest").assertExists()
        composeTestRule.onNodeWithText("ghcr.io/example/web:1.4").assertExists()
        assertTrue(state.layoutInfo.visibleItemsInfo.last().index == images.lastIndex)
    }

    /** Negative control: the same rows in a plain keyed LazyColumn crash as the owner's phone did. */
    @Test
    fun aPlainKeyedListCrashesOnTheSameImages() {
        assumeFalse("Robolectric native runtime is not available on Linux aarch64 hosts.", isLinuxAarch64())
        val crash = assertThrows(IllegalArgumentException::class.java) {
            composeTestRule.setContent {
                state = rememberLazyListState()
                LazyColumn(state = state, modifier = Modifier.height(300.dp)) {
                    items(images, key = { "${it.runtime}:${it.id}" }) { img ->
                        Text("${img.repository}:${img.tag}", Modifier.fillMaxWidth().height(60.dp))
                    }
                }
            }
            scrollToEnd()
        }
        assertTrue(crash.message, crash.message.orEmpty().contains("Key \"docker:20efdcdbcc28\" was already used"))
    }

    private fun scrollToEnd() {
        composeTestRule.waitForIdle()
        // Row by row, as a finger would, so each row passes through the list's look-ahead cache.
        for (index in 0..images.lastIndex) {
            composeTestRule.runOnIdle { runBlocking { state.scrollToItem(index) } }
        }
        composeTestRule.waitForIdle()
    }

    private fun isLinuxAarch64(): Boolean =
        System.getProperty("os.name").equals("Linux", ignoreCase = true) &&
            System.getProperty("os.arch").equals("aarch64", ignoreCase = true)
}
