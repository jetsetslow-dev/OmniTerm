package com.jetsetslow.omniterm

import android.app.Application
import android.os.Looper
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.SnmpDeviceEntity
import com.jetsetslow.omniterm.data.TunnelEntity
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.SnmpDeviceDialog
import com.jetsetslow.omniterm.ui.SnmpDeviceDraft
import com.jetsetslow.omniterm.ui.theme.MyApplicationTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The SNMP device form's "Reach it through" choice: tunnels carry no UDP yet, so the tunnel chips
 * are greyed out with their note. A tunnel already saved on a device is kept when the form saves,
 * and Direct can always be picked instead.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class SnmpTunnelPickerRobolectricTest {
    @get:Rule val compose = createComposeRule()
    @get:Rule val keyStore = TestAndroidKeyStore()

    @Test
    fun tunnelChipsAreDisabledWithTheNoteAndASavedTunnelIsKept() = withForm { home, save ->
        compose.onNodeWithTag("snmp.tunnel.none").assertIsEnabled()
        compose.onNodeWithTag("snmp.tunnel.$home").assertIsNotEnabled()
        compose.onNodeWithText("SNMP uses UDP, which tunnels do not carry yet", substring = true).assertExists()
        assertEquals("a saved tunnel is kept as it was", home, save().tunnelId)
    }

    @Test
    fun aDeviceWithASavedTunnelCanGoBackToDirect() = withForm { home, save ->
        compose.onNodeWithTag("snmp.tunnel.none").performScrollTo().performClick()
        compose.onNodeWithTag("snmp.tunnel.none").assertIsSelected()
        compose.onNodeWithTag("snmp.tunnel.$home").assertIsNotEnabled()
        assertNull("Direct is saved", save().tunnelId)
    }

    @Test
    fun changingTheFormClearsTheLastTestResult() = withForm { _, _ ->
        fun results() = compose.onAllNodes(hasTestTag("snmp.test.result")).fetchSemanticsNodes().size
        compose.onNodeWithTag("snmp.test").performScrollTo().performClick()
        compose.waitUntil(10_000) { results() == 1 }
        compose.onNodeWithTag("snmp.test.result").assertTextContains("VPN tunnel", substring = true)
        compose.onNodeWithTag("snmp.tunnel.none").performScrollTo().performClick()
        compose.onNodeWithTag("snmp.tunnel.none").assertIsSelected()
        assertEquals("the result of the tunnel is gone once Direct is picked", 0, results())
    }

    /** Opens the form of a device saved with a tunnel; [body] gets the tunnel id and a Save action. */
    private fun withForm(body: (home: Int, save: () -> SnmpDeviceEntity) -> Unit) {
        assumeFalse(
            "Robolectric native runtime is not available on Linux aarch64 hosts.",
            System.getProperty("os.name").equals("Linux", ignoreCase = true) &&
                System.getProperty("os.arch").equals("aarch64", ignoreCase = true),
        )
        val application = ApplicationProvider.getApplicationContext<Application>()
        val db = AppDatabase.getDatabase(application)
        val repo = AppRepository(db)
        val store = ViewModelStore()
        var model: AppViewModel? = null
        try {
            val (home, device) = runBlocking {
                withContext(Dispatchers.IO) { db.clearAllTables() }
                val home = repo.insertTunnel(TunnelEntity(name = "office-wg", config = ""))
                val id = repo.insertSnmpDevice(
                    SnmpDeviceEntity(name = "switch", host = "192.0.2.10", community = COMMUNITY, tunnelId = home),
                )
                home to repo.getAllSnmpDevices().single { it.id == id.toInt() }
            }
            val created = AppViewModel(application)
            model = created
            store.put("snmp", created)
            val done = AtomicBoolean(false)
            val draft = SnmpDeviceDraft(device)
            compose.setContent {
                MyApplicationTheme(darkTheme = false) {
                    SnmpDeviceDialog(created, draft) { done.set(true) }
                }
            }
            compose.waitUntil(10_000) {
                compose.onAllNodes(hasTestTag("snmp.tunnel.$home")).fetchSemanticsNodes().isNotEmpty()
            }
            body(home) {
                compose.onNodeWithTag("snmp.save").performClick()
                compose.waitForIdle()
                compose.waitUntil(10_000) { done.get() }
                runBlocking { repo.getAllSnmpDevices().single { it.id == device.id } }
            }
        } finally {
            model?.let {
                val modelJob = checkNotNull(it.viewModelScope.coroutineContext[Job])
                store.clear()
                // Cancelling the ViewModel finishes on Main: drain it before the next test.
                val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
                while (!modelJob.isCompleted && System.nanoTime() < deadline) {
                    shadowOf(Looper.getMainLooper()).idle()
                    Thread.sleep(10)
                }
                assertTrue("the SNMP ViewModel cleanup did not finish", modelJob.isCompleted)
            }
            runBlocking { withContext(Dispatchers.IO) { db.clearAllTables() } }
        }
    }

    private companion object {
        const val COMMUNITY = "fixture-community"
    }
}
