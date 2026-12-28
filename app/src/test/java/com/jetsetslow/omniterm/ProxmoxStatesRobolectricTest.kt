package com.jetsetslow.omniterm

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.jetsetslow.omniterm.data.Proxmox
import com.jetsetslow.omniterm.data.ProxmoxServerEntity
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.KeyedEditorDraftSlot
import com.jetsetslow.omniterm.ui.ProxmoxServerDraft
import com.jetsetslow.omniterm.ui.ProxmoxToolView
import com.jetsetslow.omniterm.ui.theme.MyApplicationTheme
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.runs
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assume.assumeFalse
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The Proxmox screen's states (audit rows ST-TO-5 and ST-TO-6): the snapshot section says when it
 * is reading, says why it failed (even with no message) and can be retried; a failed refresh does
 * not leave the previous overview on screen as if it were current.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp")
class ProxmoxStatesRobolectricTest {
    @get:Rule val compose = createComposeRule()

    @Before
    fun skipOnAarch64() {
        assumeFalse(
            "Robolectric native runtime is not available on Linux aarch64 hosts.",
            System.getProperty("os.name").equals("Linux", ignoreCase = true) &&
                System.getProperty("os.arch").equals("aarch64", ignoreCase = true),
        )
    }

    private val server = ProxmoxServerEntity(
        id = 3, name = "Lab", host = "127.0.0.1", port = 8006, tokenId = "u@pve!t", tokenSecret = "s",
    )

    private fun guest(vmid: Int = 100, template: Boolean = false) = Proxmox.Guest(
        node = "pve1", vmid = vmid, type = "qemu", name = "web", status = "running",
        cpu = null, cpus = null, memUsed = null, memTotal = null, uptime = null, template = template,
    )

    private fun overview(guests: List<Proxmox.Guest>) = Proxmox.Overview("8.4.1", emptyList(), guests, emptyList())

    private class Fixture(val server: ProxmoxServerEntity, overview: Proxmox.Overview) {
        val views = mutableStateMapOf(server.id to AppViewModel.ProxmoxView(overview = overview))
        val snapshotCallbacks = mutableListOf<(Result<List<Proxmox.Snapshot>>) -> Unit>()
        val model: AppViewModel = mockk(relaxed = true) {
            every { proxmoxServers } returns MutableStateFlow(listOf(server))
            every { proxmoxServerDrafts } returns KeyedEditorDraftSlot<ProxmoxServerDraft> { it.key }
            every { proxmoxViews } returns views
            every { activeAlerts } returns MutableStateFlow(emptyList())
            every { proxmoxBusy } returns null
            every { refreshProxmox(any()) } just runs
            every { proxmoxSnapshots(any(), any(), any()) } answers {
                snapshotCallbacks += thirdArg<(Result<List<Proxmox.Snapshot>>) -> Unit>()
            }
        }
    }

    private fun show(model: AppViewModel) {
        compose.setContent {
            MyApplicationTheme {
                CompositionLocalProvider(LocalLifecycleOwner provides AnyThreadLifecycle) { ProxmoxToolView(model) }
            }
        }
    }

    /** ST-TO-5: the snapshots section shows no loading state, no error without a message, no retry. */
    @Test
    fun theSnapshotsSectionLoadsSaysWhyItFailedAndRetries() {
        // A template guest: its dialog shows the snapshot section without the text fields, whose
        // animations never let Compose idle under Robolectric.
        val fixture = Fixture(server, overview(listOf(guest(vmid = 9000, template = true))))
        show(fixture.model)
        compose.onNodeWithTag("proxmox.guest.3.9000").performScrollTo().performClick()
        compose.onNodeWithTag("proxmox.snap.loading").assertExists()
        compose.runOnIdle { fixture.snapshotCallbacks.last()(Result.failure(RuntimeException())) }
        compose.onNodeWithTag("proxmox.snap.error").assertExists()
        compose.onNodeWithText("RuntimeException").assertExists()
        compose.onNodeWithTag("proxmox.snap.retry").performClick()
        compose.waitUntil(5_000) { fixture.snapshotCallbacks.size == 2 }
        compose.runOnIdle { fixture.snapshotCallbacks.last()(Result.success(emptyList())) }
        compose.onNodeWithText("No snapshots.").assertExists()
    }

    @Test
    fun aNodeWhoseBackupsAreUnreadIsNamedInsteadOfNoBackups() {
        val fixture = Fixture(server, overview(listOf(guest())).copy(partial = "pve2: timeout"))
        show(fixture.model)
        compose.onNodeWithTag("proxmox.partial.3").assertExists()
        compose.onNodeWithText("pve2: timeout").assertExists()
        compose.onNodeWithTag("proxmox.guest.3.100").assertExists()
    }

    /** ST-TO-6: a failed refresh left the previous overview on screen as if it were current. */
    @Test
    fun aFailedRefreshKeepsTheOldOverviewAndDatesIt() {
        val fixture = Fixture(server, overview(listOf(guest())))
        show(fixture.model)
        compose.onNodeWithTag("proxmox.stale.3").assertDoesNotExist()
        val current = fixture.views.getValue(server.id)
        compose.runOnIdle {
            fixture.views[server.id] = current.copy(error = "Connection refused", readAt = 1_700_000_000_000)
        }
        compose.onNodeWithTag("proxmox.stale.3").assertExists()
        compose.onNodeWithText("Below is the last good read, from", substring = true).assertExists()
        compose.onNodeWithTag("proxmox.guest.3.100").assertExists()
        compose.runOnIdle { fixture.views[server.id] = current.copy(readAt = 1_700_000_060_000) }
        compose.onNodeWithTag("proxmox.stale.3").assertDoesNotExist()
    }
}
