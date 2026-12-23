package com.jetsetslow.omniterm

import android.app.Application
import android.app.ForegroundServiceStartNotAllowedException
import android.app.Service
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.mcp.McpSettings
import com.jetsetslow.omniterm.mcp.McpService
import kotlinx.coroutines.CompletableDeferred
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
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest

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

            // And it stays exactly one when the retry loop also fires after that bind: the loop
            // ends at its next wake-up, once its recheck sees the healthy bind.
            withTimeout(15_000) { checkNotNull(service.listenRetryJob).join() }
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

    /**
     * After process death Android restarts the service with a null intent (START_STICKY). The
     * stored setting decides: off, the service stops and nothing is turned on; it never starts
     * the MCP server by itself.
     */
    @Test
    fun aStickyRestartWithMcpOffStopsAndTurnsNothingOn() = runBlocking {
        val application = ApplicationProvider.getApplicationContext<Application>()
        val db = AppDatabase.getDatabase(application)
        withContext(Dispatchers.IO) { db.clearAllTables() }
        val repository = AppRepository(db)
        repository.insertSetting(McpSettings.ENABLED, "false")

        val controller = Robolectric.buildService(McpService::class.java)
        val service = controller.create().get()
        try {
            val result = service.onStartCommand(null, 0, 1)
            assertThat(result).isEqualTo(Service.START_STICKY)
            withTimeout(5_000) {
                while (!shadowOf(service).isStoppedBySelf) delay(50)
            }
            assertThat(McpService.state.value.running).isFalse()
            assertThat(repository.getSetting(McpSettings.ENABLED)).isEqualTo("false")
        } finally {
            controller.destroy()
        }
        Unit
    }

    /**
     * A sticky restart comes from the background, where Android may refuse the foreground start
     * (ForegroundServiceStartNotAllowedException). The service then stops quietly, not sticky, so
     * the refusal cannot become a crash and a restart loop.
     */
    @Test
    fun aStickyRestartRefusedTheForegroundStopsWithoutCrashing() = runBlocking {
        val application = ApplicationProvider.getApplicationContext<Application>()
        val db = AppDatabase.getDatabase(application)
        withContext(Dispatchers.IO) { db.clearAllTables() }
        AppRepository(db).insertSetting(McpSettings.ENABLED, "true")

        val controller = Robolectric.buildService(McpService::class.java)
        val service = controller.create().get()
        try {
            shadowOf(service).setThrowInStartForeground(ForegroundServiceStartNotAllowedException("started from the background"))
            val result = service.onStartCommand(null, 0, 1)
            assertThat(result).isEqualTo(Service.START_NOT_STICKY)
            assertThat(shadowOf(service).isStoppedBySelf).isTrue()
            assertThat(McpService.state.value.running).isFalse()
        } finally {
            controller.destroy()
        }
        Unit
    }

    /**
     * The bind-retry loop rechecks listenFailed after its backoff wait: a settings change
     * that binds successfully during the backoff must not be listened (and its healthy
     * server closed) a second time when the backoff elapses. A socket held open to the
     * healthy server across the backoff window proves continuity — a rebind would close
     * it — and still answers after the window. Destroy then leaves nothing running.
     */
    @Test
    fun aRetryFiringAfterASuccessfulSettingsChangeDoesNotRebindTheHealthyServer() = runBlocking {
        val application = ApplicationProvider.getApplicationContext<Application>()
        val db = AppDatabase.getDatabase(application)
        withContext(Dispatchers.IO) { db.clearAllTables() }
        val repository = AppRepository(db)
        val token = "omt_retry-token-for-the-test"
        val tokenHash = MessageDigest.getInstance("SHA-256").digest(token.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

        val holder = ServerSocket(0)
        val busyPort = holder.localPort
        val freePort = ServerSocket(0).use { it.localPort }
        repository.insertSetting(McpSettings.ENABLED, "true")
        repository.insertSetting(McpSettings.TOKEN_HASH, tokenHash)
        repository.insertSetting(McpSettings.PORT, busyPort.toString())
        repository.insertSetting(McpSettings.HOSTS, "")

        val controller = Robolectric.buildService(McpService::class.java)
        val service = controller.create().get()
        // Parks the retry loop at its recheck until the test releases it, so a wake-up is
        // provably pending while the held socket below is open (not by phase luck).
        val retryEntered = CompletableDeferred<Unit>()
        val retryRelease = CompletableDeferred<Unit>()
        service.listenRetryGate = {
            retryEntered.complete(Unit)
            retryRelease.await()
        }
        var held: Socket? = null
        try {
            service.onStartCommand(null, 0, 1)
            withTimeout(15_000) {
                while (McpService.state.value.problem == null) delay(50)
            }
            assertThat(McpService.state.value.running).isFalse()
            assertThat(service.liveServerCount).isEqualTo(0)

            // Retry parked first: the port change then binds the free port through the settings
            // collector while it waits, before the held socket opens and releases it.
            withTimeout(15_000) { retryEntered.await() }
            repository.insertSetting(McpSettings.PORT, freePort.toString())
            withTimeout(15_000) {
                while (!McpService.state.value.running) delay(50)
            }
            assertThat(McpService.state.value.port).isEqualTo(freePort)
            assertThat(service.liveServerCount).isEqualTo(1)

            // Held open while the gated retry wake-up runs its recheck: had the loop listened
            // again, the healthy server this connection is on would have been replaced.
            val heldSocket = Socket("127.0.0.1", freePort).apply { soTimeout = 10_000 }
            held = heldSocket
            retryRelease.complete(Unit)
            // The loop ends at this wake-up (a rebind, had there been one, completes first):
            // once it has, the request below meets whichever server the wake-up left live.
            withTimeout(15_000) { checkNotNull(service.listenRetryJob).join() }
            assertThat(service.liveServerCount).isEqualTo(1)
            assertThat(McpService.state.value.port).isEqualTo(freePort)

            val body = """{"jsonrpc":"2.0","id":1,"method":"tools/list"}"""
            val head = "POST /mcp HTTP/1.1\r\nHost: 127.0.0.1:$freePort\r\nAuthorization: Bearer $token\r\n" +
                "Content-Type: application/json\r\nContent-Length: ${body.length}\r\nConnection: close\r\n\r\n"
            heldSocket.getOutputStream().write((head + body).toByteArray(Charsets.ISO_8859_1))
            heldSocket.getOutputStream().flush()
            val text = heldSocket.getInputStream().readBytes().toString(Charsets.ISO_8859_1)
            assertWithMessage("the held connection still answers on the same server: $text")
                .that(text.lineSequence().first()).contains("200")
        } finally {
            runCatching { held?.close() }
            runCatching { holder.close() }
            controller.destroy()
            withTimeout(5_000) {
                while (McpService.state.value.running) delay(50)
            }
            // Nothing resurrects the running state after destroy.
            delay(1_500)
            assertThat(McpService.state.value.running).isFalse()
            assertThat(service.liveServerCount).isEqualTo(0)
        }
        Unit
    }

    /**
     * The settings collector records a bind's result only after the bind returns, and the
     * retry loop decides from that record: released in between, it must not close the server
     * the bind just made healthy. The collector is held right after the bind (its result not
     * yet recorded), the retry is released and joined, and the connection held on that
     * server still answers.
     */
    @Test
    fun aRetryReleasedBeforeTheBindIsRecordedDoesNotRebindTheHealthyServer() = runBlocking {
        val application = ApplicationProvider.getApplicationContext<Application>()
        val db = AppDatabase.getDatabase(application)
        withContext(Dispatchers.IO) { db.clearAllTables() }
        val repository = AppRepository(db)
        val token = "omt_retry-token-for-the-test"
        val tokenHash = MessageDigest.getInstance("SHA-256").digest(token.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

        val holder = ServerSocket(0)
        val busyPort = holder.localPort
        val freePort = ServerSocket(0).use { it.localPort }
        repository.insertSetting(McpSettings.ENABLED, "true")
        repository.insertSetting(McpSettings.TOKEN_HASH, tokenHash)
        repository.insertSetting(McpSettings.PORT, busyPort.toString())
        repository.insertSetting(McpSettings.HOSTS, "")

        val controller = Robolectric.buildService(McpService::class.java)
        val service = controller.create().get()
        val retryEntered = CompletableDeferred<Unit>()
        val retryRelease = CompletableDeferred<Unit>()
        service.listenRetryGate = {
            retryEntered.complete(Unit)
            retryRelease.await()
        }
        val settled = CompletableDeferred<Unit>()
        val settleRelease = CompletableDeferred<Unit>()
        service.listenSettledGate = {
            // The freed port's bind; the failed one before it has no port to show.
            if (McpService.state.value.port == freePort) {
                settled.complete(Unit)
                settleRelease.await()
            }
        }
        var held: Socket? = null
        try {
            service.onStartCommand(null, 0, 1)
            withTimeout(15_000) {
                while (McpService.state.value.problem == null) delay(50)
            }
            withTimeout(15_000) { retryEntered.await() }
            repository.insertSetting(McpSettings.PORT, freePort.toString())
            // Bound, but not recorded yet: a retry released here still reads the old failure.
            withTimeout(15_000) { settled.await() }
            assertThat(McpService.state.value.running).isTrue()

            val heldSocket = Socket("127.0.0.1", freePort).apply { soTimeout = 10_000 }
            held = heldSocket
            retryRelease.complete(Unit)
            // Joined before the record is cleared, so the retry has made its decision.
            withTimeout(15_000) { checkNotNull(service.listenRetryJob).join() }
            settleRelease.complete(Unit)

            val body = """{"jsonrpc":"2.0","id":1,"method":"tools/list"}"""
            val head = "POST /mcp HTTP/1.1\r\nHost: 127.0.0.1:$freePort\r\nAuthorization: Bearer $token\r\n" +
                "Content-Type: application/json\r\nContent-Length: ${body.length}\r\nConnection: close\r\n\r\n"
            heldSocket.getOutputStream().write((head + body).toByteArray(Charsets.ISO_8859_1))
            heldSocket.getOutputStream().flush()
            val text = heldSocket.getInputStream().readBytes().toString(Charsets.ISO_8859_1)
            assertWithMessage("the held connection still answers on the same server: $text")
                .that(text.lineSequence().first()).contains("200")
        } finally {
            runCatching { held?.close() }
            runCatching { holder.close() }
            settleRelease.complete(Unit)
            controller.destroy()
            withTimeout(5_000) {
                while (McpService.state.value.running) delay(50)
            }
            assertThat(service.liveServerCount).isEqualTo(0)
        }
        Unit
    }
}
