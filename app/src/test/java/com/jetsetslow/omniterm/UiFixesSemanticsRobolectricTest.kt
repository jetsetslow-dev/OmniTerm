package com.jetsetslow.omniterm

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Layers
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MutableState
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertTouchHeightIsEqualTo
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.data.term.TerminalEmulator
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.AutomationBusyBanner
import com.jetsetslow.omniterm.ui.HostPickerDialog
import com.jetsetslow.omniterm.ui.OmniActionButton
import com.jetsetslow.omniterm.ui.OmniAppBar
import com.jetsetslow.omniterm.ui.OmniBottomNav
import com.jetsetslow.omniterm.ui.OmniLandscapeNav
import com.jetsetslow.omniterm.ui.OmniNavItem
import com.jetsetslow.omniterm.ui.Screen
import com.jetsetslow.omniterm.ui.ShellSession
import com.jetsetslow.omniterm.ui.TerminalOpenPicker
import com.jetsetslow.omniterm.ui.UpdatedAgoText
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

    @Test
    fun appBarWordmarkAndRailHomeAndTabsMeetThe48dpFloor() {
        skipOnAarch64()
        val items = listOf(
            OmniNavItem(Screen.Servers, "Servers", Icons.Filled.Dns),
            OmniNavItem(Screen.Infra, "Infra", Icons.Filled.Layers, "Containers"),
        )
        compose.setContent {
            MyApplicationTheme(darkTheme = false) {
                Column {
                    OmniAppBar(
                        alertCount = 0, keepScreenOn = false,
                        onHome = {}, onAlerts = {}, onToggleKeepScreenOn = {},
                    )
                    OmniLandscapeNav(
                        items = items,
                        isActive = { it == Screen.Infra },
                        onNavigate = {},
                        alertCount = 0, keepScreenOn = false, showFreePlan = false,
                        onHome = {}, onAlerts = {}, onToggleKeepScreenOn = {}, onUnlock = {},
                    )
                }
            }
        }
        compose.onNodeWithTag("appbar.wordmark").assertHeightIsAtLeast(48.dp)
        compose.onNodeWithTag("rail.home").assertHeightIsAtLeast(48.dp)
        // The rail destination is one merged Tab stop hearing its full name, not "Infra".
        assertEquals(
            1,
            compose.onAllNodesWithContentDescription("Containers").fetchSemanticsNodes().size,
        )
        compose.onNodeWithContentDescription("Containers")
            .assertIsSelected()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab))
            .assertHeightIsAtLeast(48.dp)
    }

    @Test
    fun bottomNavInfraUsesShortLabelWithFullDescription() {
        skipOnAarch64()
        val items = listOf(
            OmniNavItem(Screen.Servers, "Servers", Icons.Filled.Dns),
            OmniNavItem(Screen.Infra, "Infra", Icons.Filled.Layers, "Containers"),
        )
        compose.setContent {
            MyApplicationTheme(darkTheme = false) {
                OmniBottomNav(items = items, isActive = { it == Screen.Infra }, onNavigate = {})
            }
        }
        assertEquals(
            1,
            compose.onAllNodesWithContentDescription("Containers").fetchSemanticsNodes().size,
        )
        compose.onNodeWithContentDescription("Containers")
            .assertIsSelected()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab))
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
        assertEquals(1, compose.onAllNodesWithText("Infra").fetchSemanticsNodes().size)
    }

    @Test
    fun hostPickerAllClearTextsMeetThe48dpFloor() {
        skipOnAarch64()
        compose.setContent {
            MyApplicationTheme(darkTheme = false) {
                HostPickerDialog(
                    title = "Hosts",
                    servers = listOf(
                        ServerEntity(id = 1, name = "one", host = "one.invalid", username = "u"),
                        ServerEntity(id = 2, name = "two", host = "two.invalid", username = "u"),
                    ),
                    profiles = emptyList(),
                    selectedIds = setOf(1),
                    onToggle = {},
                    singleSelect = false,
                    allHostsOption = true,
                    isSelectable = { true },
                    onSelectAll = {},
                    onClear = {},
                    onDismiss = {},
                )
            }
        }
        compose.onNodeWithText("Select all").assertHeightIsAtLeast(48.dp)
        compose.onNodeWithText("Clear").assertHeightIsAtLeast(48.dp)
    }

    /**
     * OPEN keeps a 48 dp touch target without a 48 dp layout floor: the floor made the terminal
     * header's quick row a third taller (owner, 2026-12-14: "the top bar sizing in terminal for
     * quick shortcuts is too big"). TerminalTouchGesturesRobolectricTest pins the drawn height.
     */
    @Test
    fun shellSessionOpenMeetsThe48dpFloor() = withModel { model, _, _ ->
        compose.setContent {
            MyApplicationTheme(darkTheme = false) {
                CompositionLocalProvider(LocalLifecycleOwner provides AnyThreadLifecycle) {
                    TerminalOpenPicker(model, null, Modifier.width(80.dp))
                }
            }
        }
        compose.onNodeWithContentDescription("Open or switch terminal session")
            .assertTouchHeightIsEqualTo(48.dp)
    }

    @Test
    fun updatedAgoTextKeepsTickingWhileStarted() {
        skipOnAarch64()
        val lastStart = System.currentTimeMillis() - 4_000L
        compose.setContent {
            MyApplicationTheme(darkTheme = false) {
                UpdatedAgoText(lastStart)
            }
        }
        // The 1-second lifecycle-scoped tick advances the label in the foreground.
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText("Updated 6 s ago").fetchSemanticsNodes().isNotEmpty()
        }
    }
}
