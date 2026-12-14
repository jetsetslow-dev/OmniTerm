package com.jetsetslow.omniterm

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.HEALTH_SCORE_UNKNOWN
import com.jetsetslow.omniterm.data.ServerEntity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors

/**
 * At launch every host is reset to offline, with unknown health and sign-in, until this process
 * checks it again. That reset used to be launched on its own, unordered with the writes after it:
 * a probe or a terminal that reported while the reset still waited for a thread had its fresh
 * result wiped by it, and the host showed offline with unknown health until the next poll. The
 * repository now orders every status, health and sign-in write after the reset.
 *
 * The reset is held behind a busy thread here, as a loaded IO pool can hold it at launch.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ConnectionStateResetGateRobolectricTest {
    private lateinit var db: AppDatabase
    private lateinit var repository: AppRepository
    private val busy = Executors.newSingleThreadExecutor()
    private val release = CountDownLatch(1)
    private val scope = CoroutineScope(SupervisorJob())

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Application>(), AppDatabase::class.java).build()
        repository = AppRepository(db)
        // The reset queues behind this task until the test lets it go.
        busy.execute { release.await() }
    }

    @After
    fun tearDown() {
        release.countDown()
        scope.cancel()
        busy.shutdown()
        db.close()
    }

    @Test
    fun aProbeAndATerminalThatReportBeforeTheResetRunsKeepTheirResults() = runBlocking {
        val id = repository.insertServer(ServerEntity(name = "Gate fixture", host = "gate.invalid", username = "fixture")).toInt()
        val reset = repository.startConnectionStateReset(scope, busy.asCoroutineDispatcher())
        // Undispatched, each write has reached the database, or the wait for the reset, by the
        // time launch returns, and so before the reset can run.
        val probe = launch(Dispatchers.IO, start = CoroutineStart.UNDISPATCHED) {
            repository.updateConnectionState(id, "online", 87, 12)
        }
        val signIn = launch(Dispatchers.IO, start = CoroutineStart.UNDISPATCHED) {
            repository.updateAuthState(id, "ok", null)
        }
        release.countDown()
        withTimeout(10_000) { joinAll(reset, probe, signIn) }

        val row = checkNotNull(repository.getServerById(id))
        assertEquals("online", row.status)
        assertEquals(87, row.healthScore)
        assertEquals(12, row.lastLatency)
        assertEquals("ok", row.authStatus)
    }

    @Test
    fun theResetStillClearsWhatTheLastProcessLeft() = runBlocking {
        val id = repository.insertServer(
            ServerEntity(
                name = "Gate fixture", host = "gate.invalid", username = "fixture",
                status = "online", healthScore = 87, lastLatency = 9, authStatus = "failed", authError = "Permission denied",
            ),
        ).toInt()
        release.countDown()
        withTimeout(10_000) { repository.startConnectionStateReset(scope, busy.asCoroutineDispatcher()).join() }

        val row = checkNotNull(repository.getServerById(id))
        assertEquals("offline", row.status)
        assertEquals(HEALTH_SCORE_UNKNOWN, row.healthScore)
        assertEquals(0, row.lastLatency)
        assertEquals("unknown", row.authStatus)
        assertNull(row.authError)
    }

    @Test
    fun aResetCancelledBeforeItRanStillLetsTheWritesThrough() = runBlocking {
        val id = repository.insertServer(ServerEntity(name = "Gate fixture", host = "gate.invalid", username = "fixture")).toInt()
        val reset = repository.startConnectionStateReset(scope, busy.asCoroutineDispatcher())
        val probe = launch(Dispatchers.IO, start = CoroutineStart.UNDISPATCHED) { repository.updateHealthScore(id, 87) }
        // The ViewModel that started it is cleared before the reset had a thread.
        scope.cancel()
        release.countDown()
        withTimeout(10_000) { joinAll(reset, probe) }

        assertTrue(reset.isCancelled)
        assertEquals(87, checkNotNull(repository.getServerById(id)).healthScore)
    }
}
