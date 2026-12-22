package com.jetsetslow.omniterm

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.data.SshKeyEntity
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.AuthKeysToolView
import com.jetsetslow.omniterm.ui.theme.MyApplicationTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeFalse
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.concurrent.Executors

/**
 * The in-use dialog's editors survive a rotation: the delete dialog for a key, the host editor it
 * opens, and what was typed in it. A rotation is a save of the instance state, a disposal and a
 * restore (StateRestorationTester), with the ViewModel kept as the activity's is.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
@OptIn(ExperimentalCoroutinesApi::class)
class InUseEditorRotationRobolectricTest {
    @get:Rule val composeTestRule = createComposeRule()
    @get:Rule val keyStore = TestAndroidKeyStore()

    @Before
    fun skipOnAarch64() {
        assumeFalse(
            "Robolectric native runtime is not available on Linux aarch64 hosts.",
            System.getProperty("os.name").equals("Linux", ignoreCase = true) &&
                System.getProperty("os.arch").equals("aarch64", ignoreCase = true),
        )
    }

    @Test
    fun aHostEditorOpenedFromAnInUseDialogKeepsItsEditsAcrossRotation() = withAuthScreen { model, repository, restoration ->
        val key = runBlocking { repository.getAllKeys().single() }
        val hostId = runBlocking { repository.getAllServers().single().id }
        composeTestRule.onNodeWithTag("authKeys.delete.${key.id}").performClick()
        assertAHostEditSurvivesRotation(hostId, restoration)
    }

    /** The same from the key's "Used by 1 host" line, which opens the list without a delete. */
    @Test
    fun aHostEditorOpenedFromAUsedByListKeepsItsEditsAcrossRotation() = withAuthScreen { _, repository, restoration ->
        val key = runBlocking { repository.getAllKeys().single() }
        val hostId = runBlocking { repository.getAllServers().single().id }
        awaitTag("authKeys.usedBy.${key.id}")
        composeTestRule.onNodeWithTag("authKeys.usedBy.${key.id}", useUnmergedTree = true).performClick()
        assertAHostEditSurvivesRotation(hostId, restoration)
    }

    private fun assertAHostEditSurvivesRotation(hostId: Int, restoration: StateRestorationTester) {
        awaitTag("usage.dialog")
        composeTestRule.onNodeWithTag("usage.user.host.$hostId").performClick()
        awaitEditor()

        field("Display Name (Unique)").performTextClearance()
        field("Display Name (Unique)").performTextInput("Rotation fixture")

        restoration.emulateSavedInstanceStateRestore()

        awaitEditor()
        assertEquals("Rotation fixture", editableText("Display Name (Unique)"))
    }

    /** The text typed into the field labelled [label] (assertTextEquals would include the label). */
    private fun editableText(label: String): String =
        field(label).fetchSemanticsNode().config[SemanticsProperties.EditableText].text

    private fun field(label: String) = composeTestRule.onNode(hasSetTextAction() and hasText(label))

    private fun awaitEditor() {
        composeTestRule.waitUntil(10_000) {
            composeTestRule.onAllNodes(hasSetTextAction() and hasText("Display Name (Unique)")).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun awaitTag(tag: String) {
        composeTestRule.waitUntil(10_000) {
            composeTestRule.onAllNodes(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun withAuthScreen(body: (AppViewModel, AppRepository, StateRestorationTester) -> Unit) {
        val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        Dispatchers.setMain(main)
        val store = ViewModelStore()
        val application = ApplicationProvider.getApplicationContext<Application>()
        val db = AppDatabase.getDatabase(application)
        try {
            runBlocking {
                withContext(Dispatchers.IO) { db.clearAllTables() }
                val repository = AppRepository(db)
                repository.insertKey(
                    SshKeyEntity(alias = "fixture key", keyType = "ED25519", privateKey = "", publicKey = "fixture-public", fingerprint = "SHA256:fixture"),
                )
                repository.insertServer(
                    ServerEntity(name = "Key host", host = "key.invalid", username = "fixture-user", authType = "key", authKeyAlias = "fixture key"),
                )
                val model = withContext(main) { AppViewModel(application, QuietHosts()) }
                store.put("test", model)
                val restoration = StateRestorationTester(composeTestRule)
                restoration.setContent {
                    MyApplicationTheme {
                        CompositionLocalProvider(LocalLifecycleOwner provides AnyThreadLifecycle) {
                            AuthKeysToolView(model)
                        }
                    }
                }
                composeTestRule.waitForIdle()
                body(model, repository, restoration)
            }
        } finally {
            runBlocking {
                try {
                    clearViewModelsAndAwaitTerminalJobs(store, main)
                    withContext(Dispatchers.IO) { db.clearAllTables() }
                } finally {
                    Dispatchers.resetMain()
                    main.close()
                }
            }
        }
    }
}
