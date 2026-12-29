package com.jetsetslow.omniterm

import android.app.Application
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.Automation
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.data.RunNotify
import com.jetsetslow.omniterm.data.mcp.McpSettings
import com.jetsetslow.omniterm.mcp.McpOptions
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.TerminalSessionManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.Executors
import org.junit.Assume.assumeFalse

/**
 * U3-3: widening the AI assistant (MCP) scope — sharing another host, allowing any
 * command, or reaching the server through a host — needs the same re-authentication as
 * widening an automation token (see AutomationGrantScopeReauthRobolectricTest, whose
 * staging this mirrors). Narrowing applies at once.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class McpScopeReauthRobolectricTest {

    @get:Rule val keyStore = TestAndroidKeyStore()

    private lateinit var main: ExecutorCoroutineDispatcher

    @Before
    fun skipOnAarch64() {
        assumeFalse(
            "Robolectric native runtime is not available on Linux aarch64 hosts.",
            System.getProperty("os.name").equals("Linux", ignoreCase = true) &&
                System.getProperty("os.arch").equals("aarch64", ignoreCase = true),
        )
    }

    private data class Fixture(
        val model: AppViewModel,
        val repository: AppRepository,
        val a: Int,
        val b: Int,
    )

    private fun withFixture(block: suspend (Fixture) -> Unit) = runBlocking {
        val executor = Executors.newSingleThreadExecutor()
        main = executor.asCoroutineDispatcher()
        Dispatchers.setMain(main)
        val store = ViewModelStore()
        try {
            TerminalSessionManager.clearAll()
            val application = ApplicationProvider.getApplicationContext<Application>()
            val db = AppDatabase.getDatabase(application)
            withContext(Dispatchers.IO) { db.clearAllTables() }
            val repository = AppRepository(db)
            val a = repository.insertServer(ServerEntity(name = "host a", host = "a.invalid", username = "fixture")).toInt()
            val b = repository.insertServer(ServerEntity(name = "host b", host = "b.invalid", username = "fixture")).toInt()
            lateinit var model: AppViewModel
            withContext(main) {
                model = AppViewModel(application)
                store.put("vm", model)
            }
            waitWhileOnMain(main, 10_000) { !model.securitySettingsLoaded }
            block(Fixture(model, repository, a, b))
        } finally {
            try {
                clearViewModelsAndAwaitTerminalJobs(store, main)
            } finally {
                Dispatchers.resetMain()
                executor.shutdown()
            }
        }
    }

    private suspend fun onMain(block: () -> Unit) = withContext(main) { block() }

    @Test
    fun addingAHostDoesNotWriteUntilReauthenticated() = withFixture { f ->
        f.repository.insertSetting(McpSettings.HOSTS, Automation.joinServerIds(listOf(f.a)))
        onMain { f.model.changeMcpOptions { it.copy(hostIds = setOf(f.a, f.b)) } }
        awaitPending(f)
        assertEquals(
            "a widening must not be stored before re-authentication",
            Automation.joinServerIds(listOf(f.a)),
            f.repository.getSetting(McpSettings.HOSTS),
        )
        assertNotNull("a widening must stage the re-authentication check", f.model.pendingMcpScope)
    }

    @Test
    fun wideningAppliesOnceReauthenticated() = withFixture { f ->
        f.repository.insertSetting(McpSettings.HOSTS, Automation.joinServerIds(listOf(f.a)))
        onMain { f.model.changeMcpOptions { it.copy(hostIds = setOf(f.a, f.b)) } }
        awaitPending(f)
        onMain { f.model.confirmPendingMcpScope() }
        awaitStored(f, McpSettings.HOSTS, Automation.joinServerIds(listOf(f.a, f.b)))
        assertNull(f.model.pendingMcpScope)
        assertNull(f.model.mcpScopeNotice)
    }

    @Test
    fun narrowingAppliesWithNoReauthentication() = withFixture { f ->
        f.repository.insertSetting(McpSettings.HOSTS, Automation.joinServerIds(listOf(f.a, f.b)))
        onMain { f.model.changeMcpOptions { it.copy(hostIds = setOf(f.a)) } }
        awaitStored(f, McpSettings.HOSTS, Automation.joinServerIds(listOf(f.a)))
        assertNull("no re-authentication prompt for a narrowing", f.model.pendingMcpScope)
        assertNull(f.model.mcpScopeNotice)
    }

    /** PL-5: a host's own menu asks the same check to let assistants see it, and never touches the other hosts. */
    @Test
    fun oneHostsAccessIsCheckedWhenTurnedOnAndGoesAtOnceWhenTurnedOff() = withFixture { f ->
        f.repository.insertSetting(McpSettings.HOSTS, Automation.joinServerIds(listOf(f.a)))
        onMain { f.model.setMcpHostAccess(f.b, true) }
        awaitPending(f)
        assertEquals(Automation.joinServerIds(listOf(f.a)), f.repository.getSetting(McpSettings.HOSTS))
        onMain { f.model.confirmPendingMcpScope() }
        awaitStored(f, McpSettings.HOSTS, Automation.joinServerIds(listOf(f.a, f.b)))

        onMain { f.model.setMcpHostAccess(f.a, false) }
        awaitStored(f, McpSettings.HOSTS, Automation.joinServerIds(listOf(f.b)))
        assertNull("no check for a narrowing", f.model.pendingMcpScope)
    }

    @Test
    fun turningAnyCommandOnStagesAndCancellingLeavesItOff() = withFixture { f ->
        onMain { f.model.changeMcpOptions { it.copy(anyCommand = true) } }
        awaitPending(f)
        assertNotNull(f.model.pendingMcpScope)
        assertTrue("no widening is stored before re-authentication", f.repository.getSetting(McpSettings.ANY_COMMAND) != "true")

        onMain { f.model.cancelPendingMcpScope() }
        assertNull(f.model.pendingMcpScope)
        assertEquals(appString(R.string.mcp_widen_cancelled), f.model.mcpScopeNotice)
        assertTrue(f.repository.getSetting(McpSettings.ANY_COMMAND) != "true")

        onMain { f.model.changeMcpOptions { it.copy(anyCommand = true) } }
        awaitPending(f)
        onMain { f.model.confirmPendingMcpScope() }
        awaitStored(f, McpSettings.ANY_COMMAND, "true")
    }

    @Test
    fun settingAReachHostStagesAndAppliesOnceReauthenticated() = withFixture { f ->
        onMain { f.model.changeMcpOptions { it.copy(tunnelHostId = f.b, tunnelPort = 47823) } }
        awaitPending(f)
        assertNotNull(f.model.pendingMcpScope)
        assertTrue(f.repository.getSetting(McpSettings.TUNNEL_HOST) != f.b.toString())

        onMain { f.model.confirmPendingMcpScope() }
        awaitStored(f, McpSettings.TUNNEL_HOST, f.b.toString())
        awaitStored(f, McpSettings.TUNNEL_PORT, "47823")
    }

    /** The screen saves everything it changed as one: one check for all of it, and nothing of it without the check. */
    @Test
    fun aSaveOfSeveralChangesAsksOnceAndStoresAllOrNothing() = withFixture { f ->
        f.repository.insertSetting(McpSettings.HOSTS, Automation.joinServerIds(listOf(f.a)))
        val save = { options: McpOptions ->
            options.copy(hostIds = setOf(f.b), anyCommand = true, port = 47822, tunnelHostId = f.b, tunnelPort = 47823, notify = RunNotify.ALWAYS)
        }
        onMain { f.model.changeMcpOptions(save) }
        awaitPending(f)
        val pending = checkNotNull(f.model.pendingMcpScope)
        assertEquals(setOf(f.b), pending.options.newHosts(pending.stored))
        assertTrue(pending.options.allowsAnyCommand(pending.stored))
        assertEquals(f.b, pending.options.newReachHost(pending.stored))
        onMain { f.model.cancelPendingMcpScope() }
        assertEquals("cancelled, so also the port and the host taken away stay", Automation.joinServerIds(listOf(f.a)), f.repository.getSetting(McpSettings.HOSTS))
        assertNull(f.repository.getSetting(McpSettings.PORT))
        assertNull(f.repository.getSetting(McpSettings.NOTIFY))

        onMain { f.model.changeMcpOptions(save) }
        awaitPending(f)
        onMain { f.model.confirmPendingMcpScope() }
        awaitStored(f, McpSettings.HOSTS, f.b.toString())
        awaitStored(f, McpSettings.ANY_COMMAND, "true")
        awaitStored(f, McpSettings.PORT, "47822")
        awaitStored(f, McpSettings.TUNNEL_HOST, f.b.toString())
        awaitStored(f, McpSettings.TUNNEL_PORT, "47823")
        awaitStored(f, McpSettings.NOTIFY, RunNotify.ALWAYS)
        assertNull("asked once", f.model.pendingMcpScope)
    }

    @Test
    fun aSecondWideningWhileOneIsPendingDoesNotOverwriteIt() = withFixture { f ->
        f.repository.insertSetting(McpSettings.HOSTS, Automation.joinServerIds(listOf(f.a)))
        onMain { f.model.changeMcpOptions { it.copy(hostIds = setOf(f.a, f.b)) } }
        awaitPending(f)
        val first = checkNotNull(f.model.pendingMcpScope)

        onMain { f.model.changeMcpOptions { it.copy(anyCommand = true) } }
        waitWhileOnMain(main, 10_000) { f.model.mcpScopeNotice == null }
        assertEquals(appString(R.string.mcp_widen_already_pending), f.model.mcpScopeNotice)
        val pending = checkNotNull(f.model.pendingMcpScope) { "the first staging must survive" }
        assertEquals(first.generation, pending.generation)
        assertEquals(setOf(f.a, f.b), pending.options.hostIds)
        assertEquals(Automation.joinServerIds(listOf(f.a)), f.repository.getSetting(McpSettings.HOSTS))
    }

    @Test
    fun aScopeChangedDuringReauthenticationIsRefusedNotApplied() = withFixture { f ->
        f.repository.insertSetting(McpSettings.HOSTS, Automation.joinServerIds(listOf(f.a)))
        onMain { f.model.changeMcpOptions { it.copy(hostIds = setOf(f.a, f.b)) } }
        awaitPending(f)

        val c = f.repository.insertServer(
            ServerEntity(name = "host c", host = "c.invalid", username = "fixture"),
        ).toInt()
        f.repository.insertSetting(McpSettings.HOSTS, Automation.joinServerIds(listOf(f.a, c)))

        onMain { f.model.confirmPendingMcpScope() }
        waitWhileOnMain(main, 10_000) { f.model.mcpScopeNotice == null }
        assertEquals(appString(R.string.mcp_scope_changed), f.model.mcpScopeNotice)
        assertNull(f.model.pendingMcpScope)
        assertEquals(Automation.joinServerIds(listOf(f.a, c)), f.repository.getSetting(McpSettings.HOSTS))
    }

    private suspend fun awaitPending(f: Fixture) = waitWhileOnMain(main, 10_000) { f.model.pendingMcpScope == null }

    private suspend fun awaitStored(f: Fixture, key: String, value: String) {
        withTimeout(10_000) {
            while (f.repository.getSetting(key) != value) delay(20)
        }
    }

    private fun appString(resId: Int): String =
        ApplicationProvider.getApplicationContext<Application>().getString(resId)
}
