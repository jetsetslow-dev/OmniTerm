package com.jetsetslow.omniterm

import android.app.Application
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.CredentialProfileEntity
import com.jetsetslow.omniterm.data.NetworkShareEntity
import com.jetsetslow.omniterm.data.ProxmoxServerEntity
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.data.SharedResource
import com.jetsetslow.omniterm.data.SnmpDeviceEntity
import com.jetsetslow.omniterm.data.SshKeyEntity
import com.jetsetslow.omniterm.data.TunnelEntity
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.DeleteSharedResourceDialog
import com.jetsetslow.omniterm.ui.VpnTunnelsToolView
import com.jetsetslow.omniterm.ui.theme.MyApplicationTheme
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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
 * The delete dialog for a key, credential profile or tunnel: while something uses it, it refuses and
 * lists the users, each one opening its own editor in place; once nothing does, it asks and deletes.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
@OptIn(ExperimentalCoroutinesApi::class, ExperimentalTestApi::class)
class InUseDeleteDialogRobolectricTest {
    @get:Rule val composeTestRule = createComposeRule()
    @get:Rule val keyStore = TestAndroidKeyStore()

    private var open by mutableStateOf(true)
    private var deleted by mutableStateOf(false)

    @Test
    fun aKeyAHostUsesIsRefusedAndTheHostOpensForEditing() = withDialog(
        seed = { repo ->
            repo.insertKey(SshKeyEntity(alias = "fixture key", keyType = "ED25519", privateKey = "fixture-private", publicKey = "fixture-public", fingerprint = "SHA256:fixture"))
            repo.insertServer(ServerEntity(name = "Key host", host = "key.invalid", username = "fixture-user", authType = "key", authKeyAlias = "fixture key"))
            SharedResource.Key("fixture key") to "fixture key"
        },
    ) { repo, _ ->
        awaitTag("usage.dialog")
        composeTestRule.onNodeWithText("Key host", substring = true).assertExists()
        assertNotNull(runBlocking { repo.getKeyByAlias("fixture key") })

        val hostId = runBlocking { repo.getAllServers().single().id }
        composeTestRule.onNodeWithTag("usage.user.host.$hostId").performClick()
        composeTestRule.waitUntil(10_000) {
            composeTestRule.onAllNodes(hasSetTextAction() and hasText("Display Name (Unique)")).fetchSemanticsNodes().isNotEmpty()
        }

        // The user changes the host off the key; the dialog follows and now asks to delete.
        runBlocking {
            val host = repo.getAllServers().single()
            repo.updateServer(host.copy(authType = "password", authKeyAlias = null, authPassword = "fixture-secret"))
        }
        awaitTag("usage.confirm")
        composeTestRule.onNodeWithTag("usage.delete").performClick()
        composeTestRule.waitUntil(10_000) { deleted }
        assertNull(runBlocking { repo.getKeyByAlias("fixture key") })
    }

    @Test
    fun aProfileAShareUsesIsRefusedAndTheShareOpensForEditing() = withDialog(
        seed = { repo ->
            val id = repo.insertProfile(CredentialProfileEntity(profileName = "Share profile", username = "fixture-user", authType = "password", password = "fixture-secret")).toInt()
            repo.insertNetworkShare(NetworkShareEntity(name = "Media share", protocol = "SFTP", address = "media.invalid", port = 22, authProfileId = id, anonymous = false))
            SharedResource.Profile(id) to "Share profile"
        },
    ) { repo, model ->
        awaitTag("usage.dialog")
        composeTestRule.onNodeWithText("Media share", substring = true).assertExists()
        val shareId = runBlocking { repo.getAllNetworkShares().single().id }
        composeTestRule.onNodeWithTag("usage.user.share.$shareId").performClick()
        composeTestRule.waitUntil(10_000) { model.shareDialogDraft != null }
        assertTrue(runBlocking { repo.getAllProfiles().isNotEmpty() })
        assertFalse(deleted)
    }

    /** The tunnel list and the refusal read the same count: a card never says "nothing" for a tunnel that can't be deleted. */
    @Test
    fun aTunnelCardNamesTheDevicesThatStopItsDelete() = withDialog(
        seed = { repo ->
            val id = repo.insertTunnel(TunnelEntity(name = "Lab tunnel", config = "[Interface]\n# fixture\n"))
            repo.insertSnmpDevice(SnmpDeviceEntity(name = "Lab switch", host = "switch.invalid", tunnelId = id))
            repo.insertProxmoxServer(ProxmoxServerEntity(name = "Lab cluster", host = "pve.invalid", tunnelId = id))
            SharedResource.Tunnel(id) to "Lab tunnel"
        },
        content = { VpnTunnelsToolView(it, inPopup = true) },
    ) { _, _ ->
        composeTestRule.waitUntil(10_000) {
            composeTestRule.onAllNodes(hasText("Used by Lab switch, Lab cluster")).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun awaitTag(tag: String) {
        composeTestRule.waitUntil(10_000) {
            composeTestRule.onAllNodes(androidx.compose.ui.test.hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun withDialog(
        seed: suspend (AppRepository) -> Pair<SharedResource, String>,
        content: (@Composable (AppViewModel) -> Unit)? = null,
        body: (AppRepository, AppViewModel) -> Unit,
    ) {
        assumeFalse(
            "Robolectric native runtime is not available on Linux aarch64 hosts.",
            System.getProperty("os.name").equals("Linux", ignoreCase = true) &&
                System.getProperty("os.arch").equals("aarch64", ignoreCase = true),
        )
        val main: CoroutineDispatcher = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        Dispatchers.setMain(main)
        val store = ViewModelStore()
        val application = ApplicationProvider.getApplicationContext<Application>()
        val db = AppDatabase.getDatabase(application)
        val repo = AppRepository(db)
        try {
            runBlocking { withContext(Dispatchers.IO) { db.clearAllTables() } }
            val (resource, name) = runBlocking { seed(repo) }
            val model = runBlocking { withContext(main) { AppViewModel(application) } }
            store.put("test", model)
            open = true
            deleted = false
            composeTestRule.setContent {
                MyApplicationTheme {
                    CompositionLocalProvider(LocalLifecycleOwner provides AnyThreadLifecycle) {
                        if (content != null) {
                            content(model)
                        } else if (open) {
                            DeleteSharedResourceDialog(
                                viewModel = model, resource = resource, name = name,
                                title = "Delete $name?", body = "Nothing uses it.",
                                onDismiss = { open = false }, onDeleted = { deleted = true; open = false },
                            )
                        }
                    }
                }
            }
            body(repo, model)
        } finally {
            runBlocking {
                try {
                    clearViewModelsAndAwaitTerminalJobs(store, main)
                    withContext(Dispatchers.IO) { db.clearAllTables() }
                } finally {
                    Dispatchers.resetMain()
                    (main as java.io.Closeable).close()
                }
            }
        }
    }
}
