package com.jetsetslow.omniterm

import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.performTextInput
import com.jetsetslow.omniterm.ui.PathTextField
import com.jetsetslow.omniterm.ui.theme.MyApplicationTheme
import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Before
import org.junit.Test
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.junit.runners.model.Statement
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * A Compose rule leaves nothing on the main looper when it finishes. Closing a focused text field
 * in the rule's teardown queued Compose's main-thread work after the test's last idle; Robolectric
 * dropped it before the next test, and every later screen in the sandbox stopped updating (the
 * status-bar test then saw the bars stay as the first frame drew them).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class ComposeRuleTeardownRobolectricTest {

    @Before
    fun skipOnAarch64() {
        assumeFalse(
            "Robolectric native runtime is not available on Linux aarch64 hosts.",
            System.getProperty("os.name").equals("Linux", ignoreCase = true) &&
                System.getProperty("os.arch").equals("aarch64", ignoreCase = true),
        )
    }

    @Test
    fun aComposeRuleLeavesNothingQueuedForTheNextTest() {
        assertTrue("Compose's main dispatcher runs work before the rule starts", composeMainDispatcherRuns())
        val rule = createComposeRule()
        val typing = object : Statement() {
            override fun evaluate() {
                rule.setContent {
                    MyApplicationTheme {
                        var path by remember { mutableStateOf("/srv") }
                        PathTextField(value = path, onValueChange = { path = it }, autofocus = true)
                    }
                }
                rule.onNode(hasSetTextAction()).performTextInput("/logs")
                rule.onNode(hasSetTextAction()).assertTextEquals("/srv/logs")
            }
        }
        rule.apply(typing, Description.createTestDescription(javaClass, "typing in a focused field")).evaluate()
        assertTrue(
            "work was due on the main looper after the rule's teardown; Robolectric drops it before the next test",
            shadowOf(Looper.getMainLooper()).isIdle,
        )
    }

    /**
     * A wait on a plain flag sees what reaches Main while it waits. Compose's own wait draws frames
     * but leaves Robolectric's main looper alone, so an answer that came after the tap had settled
     * stayed queued until the wait ran out (saving an SNMP device, on a busy CI run, 2026-12-28).
     */
    @Test
    fun aWaitSeesAnAnswerThatReachesMainWhileItWaits() {
        val rule = createComposeRule()
        val waiting = object : Statement() {
            override fun evaluate() {
                rule.setContent { MyApplicationTheme { } }
                var looks = 0
                var answered = false
                rule.waitUntil(2_000) {
                    if (++looks == 2) Handler(Looper.getMainLooper()).post { answered = true }
                    answered
                }
            }
        }
        rule.apply(waiting, Description.createTestDescription(javaClass, "waiting for an answer on Main")).evaluate()
    }

    @Test
    fun everyTestUsesTheProjectsComposeRule() {
        val root = generateSequence(File("").absoluteFile) { it.parentFile }
            .map { File(it, "app/src/test/java") }
            .first { it.isDirectory }
        // Compose's own rules, v2 or not, with content or empty: each is used through the project's.
        val direct = Regex("""import androidx\.compose\.ui\.test\.junit4\.(v2\.)?create(Empty)?ComposeRule\s*$""", RegexOption.MULTILINE)
        val found = root.walkTopDown()
            .filter { it.isFile && it.extension == "kt" && direct.containsMatchIn(it.readText()) }
            .map { it.relativeTo(root).path }
            .toList()
        assertTrue("tests using Compose's rule directly instead of createComposeRule() or createEmptyComposeRule() in ComposeMainThread.kt:\n" + found.joinToString("\n"), found.isEmpty())
    }

    /**
     * A Compose test runs in Robolectric's native graphics, as 30 of 34 did. One in the legacy
     * graphics sandbox shares it with `AppLockUserExitRobolectricTest`, which must stay there (it
     * runs down to API 24, below what native graphics supports), and one that ran before it there
     * left Compose's main dispatcher stuck for it: its four tests failed with "Compose's main
     * dispatcher is stuck" (2026-11-23, after HostScanLayoutRobolectricTest or
     * BookmarkTunnelBadgeRobolectricTest; passing with either in native graphics).
     */
    @Test
    fun everyComposeTestRunsInNativeGraphics() {
        val root = generateSequence(File("").absoluteFile) { it.parentFile }
            .map { File(it, "app/src/test/java") }
            .first { it.isDirectory }
        val usesRule = Regex("""=\s*create(Empty)?ComposeRule\(\)""")
        val legacy = root.walkTopDown()
            .filter { it.isFile && it.extension == "kt" && it.name != "ComposeMainThread.kt" }
            .filter { usesRule.containsMatchIn(it.readText()) && !it.readText().contains("GraphicsMode.Mode.NATIVE") }
            .map { it.relativeTo(root).path }
            .toList()
        assertTrue("Compose tests in the legacy graphics sandbox (add @GraphicsMode(GraphicsMode.Mode.NATIVE)):\n" + legacy.joinToString("\n"), legacy.isEmpty())
    }
}
