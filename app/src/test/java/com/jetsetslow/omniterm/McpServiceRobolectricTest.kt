package com.jetsetslow.omniterm

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.mcp.McpSettings
import com.jetsetslow.omniterm.mcp.McpService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.ServerSocket

/**
 * The MCP service's binds are serialised and a failed bind leaves no live server behind: with
 * the port held by someone else the state says busy and no server instance is registered live;
 * a settings change during the retry backoff (a new token, then the freed port) converges on
 * exactly one live server bound to the current port, however the collector and the retry loop
 * interleave.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class McpServiceRobolectricTest {
    @get:Rule val keyStore = TestAndroidKeyStore()

    @Test
    fun aBusyPortThenASettingsChangeDuringBackoffLeavesExactlyOneLiveServer() = runBlocking {
        val application = ApplicationProvider.getApplicationContext<Application>()
        val db = AppDatabase.getDatabase(application)
        withContext(Dispatchers.IO) { db.clearAllTables() }
        val repository = AppRepository(db)

        val holder = ServerSocket(0)
        val busyPort = holder.localPort
        val freePort = ServerSocket(0).use { it.localPort }
        repository.insertSetting(McpSettings.ENABLED, "true")
        repository.insertSetting(McpSettings.TOKEN_HASH, "a".repeat(64))
        repository.insertSetting(McpSettings.PORT, busyPort.toString())
        repository.insertSetting(McpSettings.HOSTS, "")

        val controller = Robolectric.buildService(McpService::class.java)
        val service = controller.create().get()
        try {
            service.onStartCommand(null, 0, 1)
            withTimeout(15_000) {
                while (McpService.state.value.problem == null) delay(50)
            }
            var state = McpService.state.value
            assertThat(state.running).isFalse()
            assertThat(state.port).isNull()
            assertWithMessage("a failed bind's instance is closed and deregistered, not left live")
                .that(service.liveServerCount).isEqualTo(0)

            // A settings change during the backoff (collector and retry loop both bind):
            // first a token-only change (still busy), then the port freed.
            repository.insertSetting(McpSettings.TOKEN_HASH, "b".repeat(64))
            delay(1_500)
            assertThat(service.liveServerCount).isEqualTo(0)
            assertThat(McpService.state.value.running).isFalse()

            holder.close()
            repository.insertSetting(McpSettings.PORT, freePort.toString())
            withTimeout(15_000) {
                while (!McpService.state.value.running) delay(50)
            }
            state = McpService.state.value
            assertWithMessage("state is consistent with the one live server").that(state.port).isEqualTo(freePort)
            assertThat(state.problem).isNull()
            assertThat(service.liveServerCount).isEqualTo(1)

            // And it stays exactly one when the retry loop also fires during the backoff window.
            delay(2_500)
            assertThat(service.liveServerCount).isEqualTo(1)
            assertThat(McpService.state.value.port).isEqualTo(freePort)
        } finally {
            runCatching { holder.close() }
            controller.destroy()
            withTimeout(5_000) {
                // onDestroy resets the shared state.
                while (McpService.state.value.running) delay(50)
            }
        }
        Unit
    }
}
