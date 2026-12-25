package com.jetsetslow.omniterm

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.TunnelEntity
import com.jetsetslow.omniterm.data.TunnelKinds
import com.jetsetslow.omniterm.data.tunnel.CurrentWifi
import com.jetsetslow.omniterm.data.tunnel.TunnelStatus
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.HomeWifiCard
import com.jetsetslow.omniterm.ui.TunnelCard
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
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.concurrent.Executors

/**
 * VPN tunnels after the button audit: the card keeps its state action and Edit and deletes only
 * from its menu, and the Wi-Fi and import actions are the trailing icons of their fields.
 * Covers BT-51 and BT-52.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
@OptIn(ExperimentalCoroutinesApi::class)
class VpnButtonAuditRobolectricTest {
    @get:Rule val compose = createComposeRule()
    @get:Rule val keyStore = TestAndroidKeyStore()

    @Before
    fun skipOnAarch64() {
        assumeFalse(
            "Robolectric native runtime is not available on Linux aarch64 hosts.",
            System.getProperty("os.name").equals("Linux", ignoreCase = true) &&
                System.getProperty("os.arch").equals("aarch64", ignoreCase = true),
        )
    }

    @After
    fun noWifiLeftBehind() {
        CurrentWifi.set(CurrentWifi.State())
    }

    @Test
    fun theTunnelCardShowsItsActionsAndDisablesDeleteWithItsReasonWhileRunning() {
        var deleted = false
        show {
            TunnelCard(
                tunnel = TunnelEntity(id = 7, name = "Lab tunnel", config = "fixture"),
                status = TunnelStatus(connections = 1, lastHandshake = 0, bytesIn = 0, bytesOut = 0),
                problem = null,
                users = null,
                homeWifiNow = null,
                onConnect = {},
                onEdit = {},
                onStop = {},
                onDelete = { deleted = true },
            )
        }
        compose.onNodeWithTag("vpn.stop.7").assertExists()
        compose.onNodeWithTag("vpn.edit.7").assertExists()
        compose.onNodeWithTag("vpn.more.7").assertDoesNotExist()
        compose.onNodeWithTag("vpn.delete.7").assertExists().assertIsNotEnabled()
        compose.onNodeWithText(activityString(R.string.vpn_delete_running)).assertExists()
        assertFalse("a disabled Delete ran", deleted)
    }

    @Test
    fun aStoppedTunnelsDeleteStillAsksFirst() = withTool { model, repository ->
        val id = runBlocking { repository.insertTunnel(TunnelEntity(name = "Lab tunnel", config = "[Interface]\n# fixture\n")) }
        show { VpnTunnelsToolView(model, inPopup = true) }
        // The card's last line to load: arriving after the scroll below, it would push the button off the screen.
        awaitTag("vpn.users.$id")
        compose.onNodeWithTag("vpn.delete.$id").performScrollTo().assertIsEnabled().performClick()
        awaitTag("usage.confirm")
    }

    @Test
    fun theWifiAndImportActionsAreTrailingIconsAndTheWifiOneAddsTheCurrentNetwork() = withTool { model, _ ->
        val application = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(application).grantPermissions(android.Manifest.permission.ACCESS_FINE_LOCATION)
        CurrentWifi.set(CurrentWifi.State(onWifi = true, name = "fixture-wifi"))
        show { VpnTunnelsToolView(model, inPopup = true) }
        awaitTag("vpn.wifi.name")

        compose.onNodeWithText(activityString(R.string.vpn_direct_wifi_add_current)).assertDoesNotExist()
        compose.onNodeWithTag("vpn.wifi.current")
            .assert(hasContentDescription(activityString(R.string.vpn_direct_wifi_add_current)))
            .performScrollTo()
            .performClick()
        awaitTag("vpn.wifi.item.fixture-wifi")
        compose.runOnIdle { model.openVpnEditor(null, TunnelKinds.WIREGUARD) }
        awaitTag("vpn.import")
        assertEquals("the editor has no Wi-Fi list of its own", 1, compose.onAllNodesWithTag("vpn.wifi.name").fetchSemanticsNodes().size)

        compose.onNodeWithText(activityString(R.string.vpn_import)).assertDoesNotExist()
        compose.onNodeWithTag("vpn.import")
            .assert(hasContentDescription(activityString(R.string.vpn_import)))
    }

    /** Entered once, at the top of the screen, for every tunnel; each change is saved as it is made. */
    @Test
    fun theOneHomeListIsShownOnceAndSaidOnEveryTunnelsCard() = withTool { model, repository ->
        val ids = runBlocking { listOf("Lab", "Office").map { repository.insertTunnel(TunnelEntity(name = it, config = "[Interface]\n# $it\n")) } }
        CurrentWifi.set(CurrentWifi.State(onWifi = true, name = "fixture-wifi"))
        show { VpnTunnelsToolView(model, inPopup = true) }
        ids.forEach { awaitTag("vpn.users.$it") }
        compose.onNodeWithText("the hosts and shares of every tunnel connect directly", substring = true).assertExists()
        ids.forEach { compose.onNodeWithTag("vpn.direct.$it").assertDoesNotExist() }

        compose.onNodeWithTag("vpn.wifi.name").performScrollTo().performTextInput(" fixture-wifi ")
        compose.onNodeWithTag("vpn.wifi.add").performClick()
        ids.forEach { awaitTag("vpn.direct.$it") }
        assertEquals("fixture-wifi", runBlocking { repository.homeWifi() })

        compose.onNodeWithTag("vpn.wifi.item.fixture-wifi").performScrollTo().performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("vpn.direct.${ids[0]}").fetchSemanticsNodes().isEmpty() }
        assertEquals("", runBlocking { repository.homeWifi() })
    }

    @Test
    @Config(qualifiers = "w320dp-h711dp")
    fun theHomeListKeepsWholeWordsOnANarrowPhoneWithLargeText() {
        RuntimeEnvironment.setFontScale(2f)
        show { Column(Modifier.verticalScroll(rememberScrollState())) { HomeWifiCard(listOf("Home", "Office")) { _, _, _ -> } } }
        val layouts = compose.onNodeWithTag("vpn.wifi", useUnmergedTree = true).fetchSemanticsNode().textLayouts()
        assertTrue("nothing laid out", layouts.size > 5)
        assertEquals("cut or split", emptyList<String>(), layouts.filter { it.splitsAWord() || it.isCut() }.map { it.layoutInput.text.text })
    }

    private fun show(content: @Composable () -> Unit) {
        compose.setContent {
            MyApplicationTheme {
                CompositionLocalProvider(LocalLifecycleOwner provides AnyThreadLifecycle) { content() }
            }
        }
    }

    private fun awaitTag(tag: String) {
        compose.waitUntil(10_000) {
            compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun activityString(id: Int): String =
        ApplicationProvider.getApplicationContext<Application>().getString(id)

    private fun withTool(block: (AppViewModel, AppRepository) -> Unit) {
        val main: CoroutineDispatcher = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        Dispatchers.setMain(main)
        val store = ViewModelStore()
        val application = ApplicationProvider.getApplicationContext<Application>()
        val database = AppDatabase.getDatabase(application)
        val repository = AppRepository(database)
        try {
            val model = runBlocking {
                withContext(Dispatchers.IO) { database.clearAllTables() }
                withContext(main) { AppViewModel(application) }
            }
            store.put("test", model)
            block(model, repository)
        } finally {
            runBlocking {
                try {
                    clearViewModelsAndAwaitTerminalJobs(store, main)
                    withContext(Dispatchers.IO) { database.clearAllTables() }
                } finally {
                    Dispatchers.resetMain()
                    (main as java.io.Closeable).close()
                }
            }
        }
    }
}
