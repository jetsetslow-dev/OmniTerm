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
import com.jetsetslow.omniterm.mcp.McpServerState
import com.jetsetslow.omniterm.mcp.McpService
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.IOException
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
     * A retry that wakes after a settings change has bound a new port must leave that healthy
     * server alone. The loop is held just before its locked step while the change binds and a
     * connection opens; a rebind would close that connection, so its answer proves there was none.
     */
    @Test
    fun aRetryFiringAfterASuccessfulSettingsChangeDoesNotRebindTheHealthyServer() = withBusyPort {
        val heldSocket = moveToFreePortWhileTheRetryIsHeld()
        releaseTheRetryAndCheck(heldSocket)
    }

    /**
     * The same, with the old port free again: a retry that decided on that port before the change
     * would bind it, and take the server away from the port the settings now name.
     */
    @Test
    fun aRetryFromBeforeAPortChangeDoesNotMoveTheServerBackToTheOldPort() = withBusyPort {
        val heldSocket = moveToFreePortWhileTheRetryIsHeld()
        holder.close()
        releaseTheRetryAndCheck(heldSocket)
    }

    /**
     * A retry binds the old port just as the settings change to a port that is in use. Its
     * success is the older news: held right after its bind, it goes on only once the settings
     * collector is done with the failed change, and the new port must still be retried.
     */
    @Test
    fun aBusyNewPortIsRetriedAlthoughAnOlderRetrySucceededLate() = withBusyPort {
        val nextHolder = ServerSocket(0)
        val nextPort = nextHolder.localPort
        val bound = CompletableDeferred<Unit>()
        val boundRelease = CompletableDeferred<Unit>()
        service.afterListenRetry = {
            bound.complete(Unit)
            boundRelease.await()
        }
        try {
            holder.close()
            retryRelease.complete(Unit)
            withTimeout(15_000) { bound.await() }
            assertThat(McpService.state.value.port).isEqualTo(busyPort)

            repository.insertSetting(McpSettings.PORT, nextPort.toString())
            awaitState { !it.running && it.problem != null }
            // The collector takes one change at a time and reports a missing tunnel host last,
            // so this text says it is done with the failed port as well.
            repository.insertSetting(McpSettings.TUNNEL_HOST, "999")
            val hostGone = service.getString(R.string.mcp_tunnel_host_gone)
            awaitState { it.problem == hostGone }
            boundRelease.complete(Unit)

            nextHolder.close()
            val up = withTimeoutOrNull(15_000) { McpService.state.first { it.running } }
            assertWithMessage("the new port is bound once it is free").that(up?.port).isEqualTo(nextPort)
            assertThat(service.liveServerCount).isEqualTo(1)
        } finally {
            boundRelease.complete(Unit)
            runCatching { nextHolder.close() }
        }
    }

    private suspend fun awaitState(wanted: (McpServerState) -> Boolean) {
        withTimeout(15_000) { McpService.state.first(wanted) }
    }

    /** A started service whose port is in use, with its retry loop held before its first retry. */
    private class BusyPort(
        val service: McpService,
        val repository: AppRepository,
        val holder: ServerSocket,
        val busyPort: Int,
        val token: String,
        val retryRelease: CompletableDeferred<Unit>,
    )

    private fun withBusyPort(test: suspend BusyPort.() -> Unit) = runBlocking {
        val application = ApplicationProvider.getApplicationContext<Application>()
        val db = AppDatabase.getDatabase(application)
        withContext(Dispatchers.IO) { db.clearAllTables() }
        val repository = AppRepository(db)
        val token = "omt_retry-token-for-the-test"
        val tokenHash = MessageDigest.getInstance("SHA-256").digest(token.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        val holder = ServerSocket(0)
        val busyPort = holder.localPort
        repository.insertSetting(McpSettings.ENABLED, "true")
        repository.insertSetting(McpSettings.TOKEN_HASH, tokenHash)
        repository.insertSetting(McpSettings.PORT, busyPort.toString())
        repository.insertSetting(McpSettings.HOSTS, "")

        val controller = Robolectric.buildService(McpService::class.java)
        val service = controller.create().get()
        val retryEntered = CompletableDeferred<Unit>()
        val retryRelease = CompletableDeferred<Unit>()
        service.beforeListenRetry = {
            retryEntered.complete(Unit)
            retryRelease.await()
        }
        try {
            service.onStartCommand(null, 0, 1)
            awaitState { it.problem != null }
            assertThat(McpService.state.value.running).isFalse()
            assertThat(service.liveServerCount).isEqualTo(0)
            withTimeout(15_000) { retryEntered.await() }
            BusyPort(service, repository, holder, busyPort, token, retryRelease).test()
        } finally {
            runCatching { holder.close() }
            controller.destroy()
            awaitState { !it.running }
            // Nothing resurrects the running state after destroy.
            delay(1_500)
            assertThat(McpService.state.value.running).isFalse()
            assertThat(service.liveServerCount).isEqualTo(0)
        }
    }

    /** Changes the setting to a free port and returns a connection to the server bound there. */
    private suspend fun BusyPort.moveToFreePortWhileTheRetryIsHeld(): Socket {
        val freePort = ServerSocket(0).use { it.localPort }
        repository.insertSetting(McpSettings.PORT, freePort.toString())
        awaitState { it.running }
        assertThat(McpService.state.value.port).isEqualTo(freePort)
        assertThat(service.liveServerCount).isEqualTo(1)
        return Socket("127.0.0.1", freePort).apply { soTimeout = 10_000 }
    }

    /** Lets the held retry run to the loop's end; the server [held] is on must have outlived it. */
    private suspend fun BusyPort.releaseTheRetryAndCheck(held: Socket) = held.use {
        val port = held.port
        retryRelease.complete(Unit)
        withTimeout(15_000) { checkNotNull(service.listenRetryJob).join() }

        val body = """{"jsonrpc":"2.0","id":1,"method":"tools/list"}"""
        val head = "POST /mcp HTTP/1.1\r\nHost: 127.0.0.1:$port\r\nAuthorization: Bearer $token\r\n" +
            "Content-Type: application/json\r\nContent-Length: ${body.length}\r\nConnection: close\r\n\r\n"
        val text = try {
            held.getOutputStream().write((head + body).toByteArray(Charsets.ISO_8859_1))
            held.getInputStream().readBytes().toString(Charsets.ISO_8859_1)
        } catch (dropped: IOException) {
            dropped.toString()
        }
        assertWithMessage("the held connection still answers on the same server")
            .that(text.lineSequence().first()).contains("200")
        assertThat(service.liveServerCount).isEqualTo(1)
        assertThat(McpService.state.value.port).isEqualTo(port)
    }
}
