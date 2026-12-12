package com.jetsetslow.omniterm

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.runtime.MutableState
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.data.term.TerminalEmulator
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.AutomationBusyBanner
import com.jetsetslow.omniterm.ui.OmniActionButton
import com.jetsetslow.omniterm.ui.ShellSession
import com.jetsetslow.omniterm.ui.TerminalInputQueue
import com.jetsetslow.omniterm.ui.TerminalSessionManager
import com.jetsetslow.omniterm.ui.TerminalTypingBanner
import com.jetsetslow.omniterm.ui.theme.MyApplicationTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.concurrent.Executors

/**
 * The banner/cap semantics shapes from the adversarial re-audit: each busy banner is ONE
 * merged TalkBack stop (a clickable Button carrying its label), never a Button node plus a
 * same-text child announcing twice. Also measures the 48.dp floors: assertHeightIsAtLeast
 * on the semantics node is the layout bounds — a floor that only enlarged the touch target
 * beyond the layout would fail here.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
@OptIn(ExperimentalCoroutinesApi::class)
class UiFixesSemanticsRobolectricTest {
    @get:Rule val compose = createComposeRule()

    private fun skipOnAarch64() {
        assumeFalse(
            "Robolectric native runtime is not available on Linux aarch64 hosts.",
            System.getProperty("os.name").equals("Linux", ignoreCase = true) &&
                System.getProperty("os.arch").equals("aarch64", ignoreCase = true),
        )
    }

    private fun withModel(block: (AppViewModel, ViewModelStore, kotlinx.coroutines.CoroutineDispatcher) -> Unit) {
        skipOnAarch64()
        val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        Dispatchers.setMain(main)
        val store = ViewModelStore()
        try {
            val model = runBlocking {
                withContext(main) {
                    TerminalSessionManager.clearAll()
                    AppViewModel(ApplicationProvider.getApplicationContext<Application>()).also {
                        store.put("vm", it)
                    }
                }
            }
            block(model, store, main)
        } finally {
            runBlocking {
                try {
                    clearViewModelsAndAwaitTerminalJobs(store, main)
                } finally {
                    Dispatchers.resetMain()
                    main.close()
                }
            }
        }
    }

    @Test
    fun typingBannerIsOneMergedButtonStop() = withModel { model, _, main ->
        val session = runBlocking {
            withContext(main) {
                ShellSession(0, "one", TypingFixtureTransport(), TerminalEmulator()).apply {
                    terminalInputQueue = TerminalInputQueue()
                    TerminalSessionManager.addSession(this)
                }.also { model.currentSessionId = it.id; model.selectTerminalTyping(setOf(it.id)) }
            }
        }
        compose.setContent {
            MyApplicationTheme(darkTheme = false) { Column { TerminalTypingBanner(model, session) } }
        }
        val label = "Typing to 1 terminal · tap for hosts"
        // Exactly one merged node carries the label (the clickable Button), not two stops.
        assertEquals(
            1,
            compose.onAllNodesWithText(label).fetchSemanticsNodes().size,
        )
        val node = compose.onAllNodesWithText(label).fetchSemanticsNodes().single()
        assertEquals(Role.Button, node.config[SemanticsProperties.Role])
        assertTrue("the merged banner carries its click", node.config.contains(SemanticsActions.OnClick))
        compose.onNodeWithTag("terminal.typing.banner.${session.id}")
            .assertHeightIsAtLeast(48.dp)
        compose.onAllNodesWithText(label).fetchSemanticsNodes().single()
        compose.onNodeWithTag("terminal.typing.banner.${session.id}").performClick()
        compose.waitForIdle()
        assertTrue("the tap opens the typing picker", model.showTerminalTypingPicker)
    }

    /** Sets a private-set delegated VM property through its backing state (test seam). */
    private fun AppViewModel.setBannerState(title: String) {
        fun <T> delegate(name: String, value: T) {
            val field = javaClass.getDeclaredField("$name\$delegate")
            field.isAccessible = true
            @Suppress("UNCHECKED_CAST")
            (field.get(this) as MutableState<T>).value = value
        }
        delegate("automationRunTitle", title)
        delegate("automationBusy", true)
    }

    @Test
    fun automationBusyBannerIsOneMergedButtonStop() = withModel { model, _, main ->
        runBlocking {
            withContext(main) { model.setBannerState("Ansible: demo") }
        }
        compose.setContent {
            MyApplicationTheme(darkTheme = false) { Column { AutomationBusyBanner(model) } }
        }
        assertEquals(
            1,
            compose.onAllNodesWithText("Ansible: demo").fetchSemanticsNodes().size,
        )
        val node = compose.onAllNodesWithText("Ansible: demo").fetchSemanticsNodes().single()
        assertEquals(Role.Button, node.config[SemanticsProperties.Role])
        assertTrue(node.config.contains(SemanticsActions.OnClick))
        compose.onNodeWithTag("automation.run.banner").assertHeightIsAtLeast(48.dp).performClick()
        compose.waitForIdle()
        assertTrue("the tap reopens the run output", model.automationOutputVisible)
    }

    @Test
    fun actionButtonFloorsHoldInLayout() {
        skipOnAarch64()
        compose.setContent {
            MyApplicationTheme(darkTheme = false) {
                Column {
                    OmniActionButton(
                        label = "Small action", onClick = {}, small = true,
                        modifier = Modifier.testTag("cta.small"),
                    )
                    OmniActionButton(
                        label = "Full action", onClick = {},
                        modifier = Modifier.testTag("cta.full"),
                    )
                }
            }
        }
        // The #8 measurement: minimumInteractiveComponentSize floors, as laid out.
        compose.onNodeWithTag("cta.small").assertHeightIsAtLeast(48.dp)
        compose.onNodeWithTag("cta.full").assertHeightIsAtLeast(48.dp)
    }
}
