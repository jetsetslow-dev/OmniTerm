package com.jetsetslow.omniterm

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.onNodeWithText
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.jetsetslow.omniterm.automation.FleetSchedules
import com.jetsetslow.omniterm.data.FleetScheduleEntity
import com.jetsetslow.omniterm.data.QuickScriptEntity
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.FleetScheduleDraft
import com.jetsetslow.omniterm.ui.FleetSchedulesView
import com.jetsetslow.omniterm.ui.KeyedEditorDraftSlot
import com.jetsetslow.omniterm.ui.theme.MyApplicationTheme
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.junit.Assume.assumeFalse
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * A schedule card's script line: while the saved scripts have not been read yet it must not
 * claim the script was deleted, and once they have been read a missing script is said so.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp")
class FleetScheduleCardRobolectricTest {

    @get:Rule val compose = createComposeRule()

    @Before
    fun skipOnAarch64() {
        assumeFalse(
            "Robolectric native runtime is not available on Linux aarch64 hosts.",
            System.getProperty("os.name").equals("Linux", ignoreCase = true) &&
                System.getProperty("os.arch").equals("aarch64", ignoreCase = true),
        )
    }

    private val schedule = FleetScheduleEntity(
        id = 7, name = "Nightly fixture", scriptId = 42, mode = "Servers", enabled = false,
    )
    private val script = QuickScriptEntity(
        id = 42, emoji = "", name = "Uptime fixture", command = "true", color = "cyan",
    )

    private fun model(
        scripts: StateFlow<List<QuickScriptEntity>>,
        read: androidx.compose.runtime.MutableState<Boolean>,
    ): AppViewModel = mockk(relaxed = true) {
        every { fleetSchedules } returns MutableStateFlow(listOf(schedule))
        every { quickScripts } returns scripts
        every { quickScriptsRead } answers { read.value }
        every { fleetScheduleRunNowBusy } returns mutableStateMapOf<Int, Boolean>()
        every { fleetScheduleRunNowOutcomes } returns mutableStateMapOf<Int, FleetSchedules.RunNowOutcome>()
        every { fleetScheduleEditorDrafts } returns KeyedEditorDraftSlot<FleetScheduleDraft> { it.key }
        every { pendingFleetScheduleDelete } returns null
    }

    private fun show(model: AppViewModel) {
        compose.setContent {
            MyApplicationTheme {
                CompositionLocalProvider(LocalLifecycleOwner provides AnyThreadLifecycle) {
                    FleetSchedulesView(model, emptyList())
                }
            }
        }
    }

    @Test
    fun whileScriptsAreUnreadTheCardDoesNotClaimTheScriptWasDeleted() {
        val read = mutableStateOf(false)
        show(model(MutableStateFlow(emptyList()), read))
        compose.onNodeWithText("Checking…").assertExists()
        compose.onNodeWithText("Its script was deleted").assertDoesNotExist()
        compose.runOnIdle { read.value = true }
        compose.onNodeWithText("Its script was deleted").assertExists()
        compose.onNodeWithText("Checking…").assertDoesNotExist()
    }

    @Test
    fun onceScriptsAreReadAMissingScriptIsSaidToBeDeleted() {
        show(model(MutableStateFlow(emptyList()), mutableStateOf(true)))
        compose.onNodeWithText("Its script was deleted").assertExists()
        compose.onNodeWithText("Checking…").assertDoesNotExist()
    }

    @Test
    fun aPresentScriptIsShownByName() {
        show(model(MutableStateFlow(listOf(script)), mutableStateOf(true)))
        compose.onNodeWithText("Uptime fixture").assertExists()
        compose.onNodeWithText("Its script was deleted").assertDoesNotExist()
    }
}
