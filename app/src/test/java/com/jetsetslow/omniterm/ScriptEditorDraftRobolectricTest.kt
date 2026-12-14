package com.jetsetslow.omniterm

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.SaveableStateRegistry
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.jetsetslow.omniterm.ui.SharedScriptEditorDialog
import com.jetsetslow.omniterm.ui.theme.MyApplicationTheme
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Rotation keeps a script draft typed into the shared editor (the Fleet preset editor and
 * the Tools create-script sheet share it). Robolectric recreation does not carry the compose
 * rule's registry (see HostEditorActionsRobolectricTest), so rotation is simulated through
 * the same registry contract a real recreation uses: save, dispose, restore.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class ScriptEditorDraftRobolectricTest {
    @get:Rule val rule = createComposeRule()

    private var shown by mutableStateOf(true)
    private val draftState = mutableStateOf(DraftStateRegistry())

    @Test
    fun aTypedNameAndCommandSurviveSimulatedRotation() {
        assumeFalse(
            "Robolectric native runtime not available on Linux aarch64.",
            System.getProperty("os.name").equals("Linux", ignoreCase = true) &&
                System.getProperty("os.arch").equals("aarch64", ignoreCase = true),
        )
        rule.setContent {
            MyApplicationTheme(darkTheme = false) {
                CompositionLocalProvider(
                    LocalLifecycleOwner provides AnyThreadLifecycle,
                    LocalSaveableStateRegistry provides draftState.value.registry,
                ) {
                    if (shown) {
                        SharedScriptEditorDialog(
                            existing = null,
                            title = "Add script",
                            initialCommand = "echo shared",
                            onDismiss = { shown = false },
                            onSave = {},
                        )
                    }
                }
            }
        }
        rule.waitForIdle()
        labelledField("Script name").performTextInput("Rotation preset")
        assertEquals("echo shared", fieldText("Command"))

        spinDraft()

        rule.waitForIdle()
        assertEquals("Rotation preset", fieldText("Script name"))
        assertEquals("echo shared", fieldText("Command"))
    }

    /** Save the registry, take the dialog out of composition, restore under a fresh one. */
    private fun spinDraft() {
        val carried = draftState.value.persist()
        shown = false
        rule.waitForIdle()
        draftState.value = DraftStateRegistry(carried)
        shown = true
    }

    private fun labelledField(label: String): SemanticsNodeInteraction =
        rule.onNode(hasSetTextAction() and hasText(label))

    private fun fieldText(label: String): String =
        labelledField(label).fetchSemanticsNode().config[SemanticsProperties.EditableText].text

    private class DraftStateRegistry(restored: Map<String, List<Any?>> = emptyMap()) {
        val registry: SaveableStateRegistry = SaveableStateRegistry(restored) { true }
        fun persist(): Map<String, List<Any?>> = registry.performSave()
    }
}
