package com.jetsetslow.omniterm

import android.app.Application
import android.appwidget.AppWidgetManager
import android.content.Intent
import android.os.Looper
import androidx.compose.ui.test.onAllNodesWithText
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.ui.HostDisplay
import com.jetsetslow.omniterm.ui.widget.OmniTermWidgetConfigActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The widget's host picker lists saved hosts by name. A host saved without a name has only its
 * address, which "Hide sensitive info" must keep off the screen.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class WidgetConfigHostPickerRobolectricTest {

    @get:Rule val compose = createEmptyComposeRule()

    private val application = ApplicationProvider.getApplicationContext<Application>()
    private val database = AppDatabase.getDatabase(application)
    private val repository = AppRepository(database)
    private var serverId = 0
    private var activity: ActivityController<OmniTermWidgetConfigActivity>? = null

    @Before
    fun setUp() {
        assumeFalse(
            "Robolectric native runtime is not available on Linux aarch64 hosts.",
            System.getProperty("os.name").equals("Linux", ignoreCase = true) &&
                System.getProperty("os.arch").equals("aarch64", ignoreCase = true),
        )
        HostDisplay.hideSensitiveInfo = false
        runBlocking {
            withContext(Dispatchers.IO) { database.clearAllTables() }
            serverId = repository.insertServer(
                ServerEntity(name = "", host = ADDRESS, username = "deploy"),
            ).toInt()
        }
    }

    @After
    fun tearDown() {
        activity?.let { runCatching { it.pause().stop().destroy() } }
        activity = null
        HostDisplay.hideSensitiveInfo = false
        runBlocking { withContext(Dispatchers.IO) { database.clearAllTables() } }
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun hidingOnKeepsAnUnnamedHostsAddressOutOfThePicker() {
        open(hiding = true)
        awaitHostRow()
        assertTrue(
            "the address is shown while hiding: ${texts()}",
            compose.onAllNodesWithText(ADDRESS).fetchSemanticsNodes().isEmpty(),
        )
    }

    @Test
    fun hidingOffStillShowsTheAddress() {
        open(hiding = false)
        awaitHostRow()
        assertTrue(
            "the address is missing without hiding: ${texts()}",
            compose.onAllNodesWithText(ADDRESS).fetchSemanticsNodes().isNotEmpty(),
        )
    }

    @Test
    fun aNamedHostKeepsItsNameWhileHiding() {
        runBlocking { repository.updateServer(ServerEntity(id = serverId, name = "prod-db", host = ADDRESS, username = "deploy")) }
        open(hiding = true)
        awaitHostRow()
        assertTrue("the name is missing: ${texts()}", compose.onAllNodesWithText("prod-db").fetchSemanticsNodes().isNotEmpty())
        assertTrue(
            "the address is shown while hiding: ${texts()}",
            compose.onAllNodesWithText(ADDRESS).fetchSemanticsNodes().isEmpty(),
        )
    }

    private fun open(hiding: Boolean) {
        runBlocking {
            repository.insertSetting("hide_sensitive_info", hiding.toString())
        }
        val intent = Intent(application, OmniTermWidgetConfigActivity::class.java)
            .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, 1)
        activity = Robolectric.buildActivity(OmniTermWidgetConfigActivity::class.java, intent).setup()
    }

    /** The list has loaded once the host's row is there: its name, its masked name or its address. */
    private fun awaitHostRow() {
        compose.waitUntil(10_000) {
            listOf("host", "prod-db", ADDRESS).any {
                compose.onAllNodesWithText(it).fetchSemanticsNodes().isNotEmpty()
            }
        }
    }

    private fun texts(): String = listOf("host", "prod-db", ADDRESS).joinToString(", ") {
        "$it: ${compose.onAllNodesWithText(it).fetchSemanticsNodes().size}"
    }

    private companion object {
        const val ADDRESS = "10.0.0.8"
    }
}
