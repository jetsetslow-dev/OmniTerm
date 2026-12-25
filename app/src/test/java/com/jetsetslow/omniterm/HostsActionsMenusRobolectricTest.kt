package com.jetsetslow.omniterm

import android.app.Activity
import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.test.core.app.ApplicationProvider
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import com.jetsetslow.omniterm.billing.LicenseController
import com.jetsetslow.omniterm.billing.LicenseState
import com.jetsetslow.omniterm.billing.UnlockState
import com.jetsetslow.omniterm.data.PersistentSessionEntity
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.ui.FreePlanBanner
import com.jetsetslow.omniterm.ui.theme.MyApplicationTheme
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext
import androidx.compose.ui.platform.testTag
import org.robolectric.RuntimeEnvironment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The button audit's Hosts rows: frequent actions stay in the open, every action stays reachable, and
 * a destructive one still asks.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h800dp")
class HostsActionsMenusRobolectricTest {

    @get:Rule val compose = createComposeRule()

    @Before
    fun skipOnAarch64() {
        assumeFalse(
            "Robolectric native runtime is not available on Linux aarch64 hosts.",
            System.getProperty("os.name").equals("Linux", ignoreCase = true) &&
                System.getProperty("os.arch").equals("aarch64", ignoreCase = true),
        )
    }

    private fun fixtureHost() = ServerEntity(name = "Audit fixture", host = "audit.invalid", username = "fixture")

    /** BT-1: the sheet is one grouped list, so every action is still one tap after the card's menu. */
    @Test
    fun hostActionsSheetListsEveryActionUnderItsHeading() = withHostsScreen(compose, fixtureHost(), RecordingShellTransport()) {
        compose.pressTag("server.actions.$hostId")
        listOf("View", "Connect", "Diagnose", "Manage", "Remove").forEach { compose.onNodeWithText(it).assertExists() }
        listOf(
            "Open Terminal Console",
            "Edit Server Configuration",
            "Monitor Live Metrics",
            "History",
            "Infrastructure & Containers",
            "System specs",
            "Attach existing tmux…",
            "Install a key on this host",
            "Ping from this device",
            "Traceroute from this device",
            "Turn off auto refresh",
            "Copy SSH command",
            "Pin to home screen",
            "Duplicate Host (reuse credentials)",
            "Delete Server Host Connection",
        ).forEach { compose.onNodeWithText(it).assertExists() }
        compose.onNodeWithTag("hosts.wake_on_lan").assertExists()

        compose.onNodeWithTag("hosts.delete").performScrollTo().performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("confirm.ok").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("confirm.cancel").performClick()
    }

    /** BT-2: every bulk action stays visible, and Close is at the other end of the row from Delete. */
    @Test
    fun bulkBarKeepsItsActionsAndPutsCloseAwayFromDelete() = withHostsScreen(compose, fixtureHost(), RecordingShellTransport()) {
        withContext(main) {
            model.isMultiSelectMode = true
            model.selectedServerIdsForBulk.add(hostId)
        }
        compose.waitForIdle()
        listOf("bulk.edit", "bulk.test", "bulk.group").forEach { compose.onNodeWithTag(it).assertExists() }
        val close = compose.onNodeWithContentDescription("Cancel").fetchSemanticsNode().boundsInRoot
        val count = compose.onNodeWithText("1 selected").fetchSemanticsNode().boundsInRoot
        val delete = compose.onNodeWithTag("bulk.delete").fetchSemanticsNode().boundsInRoot
        assertTrue("Close ($close) is not before the count ($count)", close.right <= count.left)
        assertTrue("Delete ($delete) is not after the count ($count)", count.right <= delete.left)

        compose.onNodeWithTag("bulk.delete").performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("confirm.ok").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("confirm.cancel").performClick()
    }

    @Test
    @Config(sdk = [35], qualifiers = "w320dp-h640dp", fontScale = 2f)
    fun theBulkEditorsChoicesKeepTheirWordsWholeWithLargeText() = withHostsScreen(compose, fixtureHost(), RecordingShellTransport()) {
        withContext(main) {
            model.isMultiSelectMode = true
            model.selectedServerIdsForBulk.add(hostId)
            model.openBulkEditDialog()
        }
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("bulk.apply").fetchSemanticsNodes().isNotEmpty() }
        val split = listOf("bulk.color.change", "bulk.tunnel.change").flatMap { tag ->
            compose.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().flatMap { it.textLayouts() }.filter { it.splitsAWord() }.map { tag }
        }
        assertTrue("a word is split in $split", split.isEmpty())
    }

    /** The card size is its own button where the toolbar has room for it. */
    @Test
    @Config(sdk = [35], qualifiers = "w411dp-h891dp")
    fun hostsToolbarSwitchesTheCardSizeInOneTapOnANormalPhone() = withHostsScreen(compose, fixtureHost(), RecordingShellTransport()) {
        compose.onNodeWithContentDescription("Switch to Compact cards").assertExists()
        compose.pressTag("servers.density")
        compose.waitUntil(10_000) { compose.onAllNodesWithContentDescription("Switch to Comfortable cards").fetchSemanticsNodes().isNotEmpty() }
    }

    /** BT-4: with no room beside the others, the card size is in Sort's menu; multi-select stays one tap away. */
    @Test
    @Config(sdk = [35], qualifiers = "w320dp-h640dp")
    fun hostsToolbarKeepsMultiSelectAndLeavesDensityToTheSortMenuWhenNarrow() = withHostsScreen(compose, fixtureHost(), RecordingShellTransport()) {
        compose.onNodeWithTag("servers.filter").assertExists()
        compose.onNodeWithTag("servers.density").assertDoesNotExist()

        compose.pressTag("servers.sort")
        compose.onNodeWithText("Card size").assertExists()
        compose.onNodeWithTag("hosts.density.compact").performClick()
        compose.waitForIdle()

        compose.pressTag("servers.multi_select")
        assertTrue("multi-select mode did not turn on", withContext(main) { model.isMultiSelectMode })
    }

    /** BT-5: End session is the error primary; Forget sits on the dismiss side, before Cancel. */
    @Test
    fun savedSessionDialogPutsForgetBeforeCancelAndEndSessionLast() = withHostsScreen(
        compose,
        fixtureHost(),
        RecordingShellTransport(),
        seed = { repository ->
            val id = repository.getAllServers().single().id
            repository.upsertPersistentSession(PersistentSessionEntity("fixture-tmux-name", id, "Audit fixture"))
        },
    ) {
        waitWhileOnMain(main, 10_000) { model.restorablePersistentSessions.none { it.tmuxName == "fixture-tmux-name" } }
        withContext(main) { model.requestRemoveSavedSession(hostId, "fixture-tmux-name") }
        compose.waitForIdle()
        val forget = compose.onNodeWithText("Forget").fetchSemanticsNode().boundsInRoot
        val cancel = compose.onNodeWithText("Cancel").fetchSemanticsNode().boundsInRoot
        val end = compose.onNodeWithText("End session").fetchSemanticsNode().boundsInRoot
        assertTrue("Forget ($forget) is not before Cancel ($cancel)", forget.left < cancel.left)
        assertTrue("End session ($end) is not last", end.left > cancel.left)
    }

    /** BT-7: Copy is a title icon shown with output; the button says Cancel while closing would stop a command. */
    @Test
    fun actionStreamDialogSaysCancelWhileACommandRunsAndCloseAfter() = withHostsScreen(compose, fixtureHost(), RecordingShellTransport()) {
        withContext(main) {
            model.actionStreamOutput = "fixture output"
            model.actionStreamRunning = true
        }
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Copy").assertExists()
        compose.onNodeWithText("Cancel").assertExists()
        withContext(main) { model.actionStreamRunning = false }
        compose.waitForIdle()
        compose.onNodeWithText("Close").assertExists()
        compose.onNodeWithText("Cancel").assertDoesNotExist()
    }

    /** BT-8: the disconnect dialog's title, body and three actions come from string resources. */
    @Test
    fun disconnectDialogReadsItsTextFromResources() = withHostsScreen(compose, fixtureHost(), RecordingShellTransport()) {
        withContext(main) { model.showDisconnectTerminalDialog = true }
        compose.waitForIdle()
        val context = ApplicationProvider.getApplicationContext<Context>()
        compose.onNodeWithText(context.getString(R.string.terminal_disconnect_title_active)).assertExists()
        compose.onNodeWithText(context.getString(R.string.terminal_disconnect_body_single)).assertExists()
        compose.onNodeWithText(context.getString(R.string.disconnect)).assertExists()
        compose.onNodeWithText(context.getString(R.string.terminal_send_to_background)).assertExists()
        compose.onNodeWithText(context.getString(R.string.stay)).assertExists()
    }

    /** "Stay" is the way out without losing or moving a session, so it may not be squeezed away. */
    @Test
    @Config(sdk = [35], qualifiers = "w320dp-h711dp", fontScale = 2f)
    fun disconnectDialogKeepsStayReadableWithLargeText() = withHostsScreen(compose, fixtureHost(), RecordingShellTransport()) {
        withContext(main) { model.showDisconnectTerminalDialog = true }
        compose.waitForIdle()
        val stay = ApplicationProvider.getApplicationContext<Context>().getString(R.string.stay)
        val texts = compose.onNodeWithText(stay).assertIsDisplayed().fetchSemanticsNode().textLayouts()
        assertTrue("Stay is split or cut", texts.isNotEmpty() && texts.none { it.splitsAWord() || it.isCut() || it.runsPastItsWidth() })
    }

    private class FakeLicenseController(override val state: MutableStateFlow<LicenseState>) : LicenseController {
        override fun start() {}
        override fun refresh() {}
        override fun onResume() {}
        override fun launchPurchase(activity: Activity) {}
        override fun launchAdRemovalPurchase(activity: Activity) {}
        override fun close() {}
    }

    /** BT-6: Unlock stays the one primary offer; Restore and Remove ads move to a line below it. */
    @Test
    fun freePlanBannerKeepsUnlockPrimaryAndTheOtherOffersSecondary() {
        val license = LicenseState(
            enabled = true, loading = false, unlock = UnlockState.CONFIRMED_NONE, adsRemoved = false, productPrice = "€4.99", adRemovalPrice = "€1.99",
        )
        compose.setContent {
            MyApplicationTheme {
                Box(Modifier.width(1000.dp)) { FreePlanBanner(license, FakeLicenseController(MutableStateFlow(license))) }
            }
        }
        compose.waitForIdle()
        val unlock = compose.onNodeWithText("Unlock unlimited", substring = true).fetchSemanticsNode().boundsInRoot
        val restore = compose.onNodeWithText("Restore").fetchSemanticsNode().boundsInRoot
        val removeAds = compose.onNodeWithText("Remove ads", substring = true).fetchSemanticsNode().boundsInRoot
        assertTrue("Unlock ($unlock) is not above Restore ($restore)", unlock.bottom <= restore.top)
        assertTrue("Unlock ($unlock) is not above Remove ads ($removeAds)", unlock.bottom <= removeAds.top)
    }

    /** A small phone with the largest text: one line, which opens to every offer and closes again. */
    @Test
    @Config(qualifiers = "w320dp-h592dp")
    fun onALowScreenTheFreePlanBannerIsOneLineThatOpens() {
        RuntimeEnvironment.setFontScale(2f)
        val license = LicenseState(enabled = true, loading = false, unlock = UnlockState.CONFIRMED_NONE, adsRemoved = false, message = "Play is unavailable")
        var restored = 0
        val controller = object : LicenseController by FakeLicenseController(MutableStateFlow(license)) { override fun refresh() { restored++ } }
        compose.setContent {
            MyApplicationTheme { Box(Modifier.testTag("banner")) { FreePlanBanner(license, controller) } }
        }
        fun height() = compose.onNodeWithTag("banner").fetchSemanticsNode().boundsInRoot.height / compose.density.density
        assertTrue("closed it is ${height()} dp high", height() <= 64f)
        compose.onNodeWithTag("freePlan.open").performClick()
        for (offer in listOf("Unlock unlimited", "Remove ads", "Play is unavailable", "Restore")) compose.onNodeWithText(offer, substring = true).performScrollTo().assertIsDisplayed()
        assertTrue("open it is ${height()} dp high", height() <= 0.4f * 592 + 1)
        compose.onNodeWithText("Restore").performClick()
        assertEquals("Restore pressed", 1, restored)
        compose.onNodeWithTag("freePlan.open").performScrollTo().performClick()
        assertTrue("closed again it is ${height()} dp high", height() <= 64f)
    }
}
