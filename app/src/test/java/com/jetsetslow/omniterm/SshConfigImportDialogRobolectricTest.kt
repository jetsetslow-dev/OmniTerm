package com.jetsetslow.omniterm

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.CredentialProfileEntity
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.data.SshConfigFile
import com.jetsetslow.omniterm.data.SshConfigHost
import com.jetsetslow.omniterm.data.SshKeyEntity
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.SshConfigImportDialog
import com.jetsetslow.omniterm.ui.theme.MyApplicationTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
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
 * The ssh_config import list decides "Already saved" exactly as the import does, so a row marked
 * saved is one the import leaves alone, and one it would refuse is marked saved: neither tickable
 * nor counted.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
@OptIn(ExperimentalCoroutinesApi::class)
class SshConfigImportDialogRobolectricTest {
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

    /** Saved on a profile whose login differs from the host row's stored user: the import refuses it. */
    @Test
    fun aHostSavedThroughAProfileIsMarkedSavedAndNotCounted() = withDialog(
        seed = { repository ->
            val profileId = repository.insertProfile(
                CredentialProfileEntity(profileName = "Profile fixture", username = "profile-user", authType = "password", password = "fixture-secret"),
            ).toInt()
            repository.insertServer(
                ServerEntity(
                    name = "Saved through profile", host = "saved.invalid", username = "stale-user",
                    authType = "profile", authProfileId = profileId,
                ),
            )
        },
        host = sshHost(alias = "saved", hostName = "saved.invalid", user = "profile-user"),
    ) {
        composeTestRule.waitUntil(10_000) { composeTestRule.onAllNodesWithText("Already saved").fetchSemanticsNodes().isNotEmpty() }
        composeTestRule.onNodeWithText("Import (0)").assertExists()
        composeTestRule.onNodeWithTag("sshConfigImport.host.saved").assertIsOff().assertIsNotEnabled()
    }

    /** The saved twin signs in with a password while the file's IdentityFile names a saved key: not saved. */
    @Test
    fun aHostWhoseSavedTwinSignsInDifferentlyIsNotMarkedSaved() = withDialog(
        seed = { repository ->
            repository.insertKey(
                SshKeyEntity(alias = "id_fixture", keyType = "ED25519", privateKey = "", publicKey = "fixture-public", fingerprint = "SHA256:fixture"),
            )
            repository.insertServer(
                ServerEntity(name = "Password host", host = "key.invalid", username = "deploy", authType = "password", authPassword = "fixture-secret"),
            )
        },
        host = sshHost(alias = "keyed", hostName = "key.invalid", user = "deploy", identityFile = "~/.ssh/id_fixture"),
    ) {
        composeTestRule.waitUntil(10_000) { composeTestRule.onAllNodesWithText("Import (1)").fetchSemanticsNodes().isNotEmpty() }
        composeTestRule.onAllNodesWithText("Already saved").assertCountEquals(0)
        composeTestRule.onNodeWithTag("sshConfigImport.host.keyed").assertIsOn()
    }

    /** The typed user makes the file's only host a saved one: the field stays, so it can be changed. */
    @Test
    fun theUserFieldStaysWhenTheTypedUserMatchesASavedHost() = withDialog(
        seed = { repository ->
            repository.insertServer(
                ServerEntity(name = "Root host", host = "nouser.invalid", username = "root", authType = "password"),
            )
        },
        host = sshHost(alias = "nouser", hostName = "nouser.invalid", user = ""),
    ) {
        composeTestRule.onNodeWithTag("sshConfigImport.defaultUser").performTextInput("root")
        composeTestRule.waitUntil(10_000) { composeTestRule.onAllNodesWithText("Already saved").fetchSemanticsNodes().isNotEmpty() }
        composeTestRule.onNodeWithText("Import (0)").assertIsNotEnabled()

        composeTestRule.onNodeWithTag("sshConfigImport.defaultUser").performTextReplacement("deploy")

        composeTestRule.waitUntil(10_000) { composeTestRule.onAllNodesWithText("Import (1)").fetchSemanticsNodes().isNotEmpty() }
        composeTestRule.onNodeWithText("Import (1)").assertIsEnabled()
    }

    private fun sshHost(
        alias: String,
        hostName: String,
        user: String,
        identityFile: String? = null,
    ) = SshConfigHost(
        alias = alias, hostName = hostName, port = 22, user = user, identityFile = identityFile,
        jump = null, forwardAgent = false, compression = false, keepAliveSeconds = null, notes = emptyList(),
    )

    private fun withDialog(
        seed: suspend (AppRepository) -> Unit,
        host: SshConfigHost,
        body: suspend () -> Unit,
    ) = runBlocking {
        val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        Dispatchers.setMain(main)
        val store = ViewModelStore()
        val application = ApplicationProvider.getApplicationContext<Application>()
        val db = AppDatabase.getDatabase(application)
        try {
            withContext(Dispatchers.IO) { db.clearAllTables() }
            val repository = AppRepository(db)
            seed(repository)
            val model = withContext(main) { AppViewModel(application, QuietHosts()) }
            store.put("test", model)
            composeTestRule.setContent {
                MyApplicationTheme {
                    CompositionLocalProvider(LocalLifecycleOwner provides AnyThreadLifecycle) {
                        SshConfigImportDialog(model, SshConfigFile(listOf(host), emptyList())) {}
                    }
                }
            }
            body()
        } finally {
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
