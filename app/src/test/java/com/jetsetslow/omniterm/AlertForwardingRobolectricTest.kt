package com.jetsetslow.omniterm

import android.app.Application
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.data.AlertForwarding
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.HostChecks
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.data.ssh.SshCredentials
import com.jetsetslow.omniterm.data.ssh.SshTransport
import com.jetsetslow.omniterm.data.ssh.TerminalSession
import com.jetsetslow.omniterm.ui.AppViewModel
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlinx.coroutines.Job
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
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
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** Forwarded alerts follow the incident: one when it opens, one when it recovers, none while muted or off. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class AlertForwardingRobolectricTest {
    // The forwarding token is encrypted at rest (SecretStore), which needs a keystore.
    @get:Rule val keystore = TestAndroidKeyStore()

    @Test
    fun aWebhookHearsAnIncidentOpenAndRecover() = withModel { repository, model, hostId, host ->
        withContext(main) {
            model.saveAlertForwarding(AlertForwarding.Config(AlertForwarding.KIND_WEBHOOK, url = hookUrl))
            model.addAlertRule(hostId, HostChecks.HOST_OFFLINE, "/", 0f, "CRITICAL", "0m")
        }
        refreshUntil(model, hostId) { repository.getActiveAlerts().isNotEmpty() }
        val opened = posts.poll(10, TimeUnit.SECONDS)
        assertNotNull("the opening incident was forwarded", opened)
        for (part in listOf(""""event":"triggered"""", """"severity":"CRITICAL"""", """"host":"Lab"""", """"rule":"Host Offline"""", """"message":"Not reachable over SSH"""")) {
            assertTrue(opened, opened!!.contains(part))
        }
        waitWhileOnMain(main) { model.alertForwardStatus?.second?.ok != true }

        host.up = true
        refreshUntil(model, hostId) { repository.getActiveAlerts().isEmpty() }
        val recovered = posts.poll(10, TimeUnit.SECONDS)
        assertNotNull("the recovery was forwarded", recovered)
        assertTrue(recovered, recovered!!.contains(""""event":"resolved""""))
        assertTrue(recovered, recovered.contains(""""title":"Resolved: Lab""""))
        assertNull("one message each way", posts.poll(1, TimeUnit.SECONDS))
    }

    @Test
    fun aMutedIncidentRecoversQuietly() = withModel { repository, model, hostId, host ->
        withContext(main) {
            model.saveAlertForwarding(AlertForwarding.Config(AlertForwarding.KIND_WEBHOOK, url = hookUrl))
            model.addAlertRule(hostId, HostChecks.HOST_OFFLINE, "/", 0f, "CRITICAL", "0m")
        }
        refreshUntil(model, hostId) { repository.getActiveAlerts().isNotEmpty() }
        assertNotNull(posts.poll(10, TimeUnit.SECONDS))
        val alert = repository.getActiveAlerts().single()
        withContext(main) { model.muteAlertForOneHour(alert.id) }
        withTimeout(5_000) {
            while (repository.getActiveAlerts().single().mutedUntil <= System.currentTimeMillis()) delay(50)
        }

        host.up = true
        refreshUntil(model, hostId) { repository.getActiveAlerts().isEmpty() }
        assertNull("a muted incident's recovery is not forwarded", posts.poll(2, TimeUnit.SECONDS))
    }

    @Test
    fun nothingIsForwardedWhileForwardingIsOff() = withModel { repository, model, hostId, _ ->
        withContext(main) {
            // Turned off with the address still filled in: the address alone must not send.
            model.saveAlertForwarding(AlertForwarding.Config(AlertForwarding.KIND_OFF, url = hookUrl))
            model.addAlertRule(hostId, HostChecks.HOST_OFFLINE, "/", 0f, "CRITICAL", "0m")
        }
        refreshUntil(model, hostId) { repository.getActiveAlerts().isNotEmpty() }
        assertNull(posts.poll(2, TimeUnit.SECONDS))
        assertEquals(null, withContext(main) { model.alertForwardStatus })
    }

    @Test
    fun savingForwardingSurvivesSettingsReEmissionsAndReload() = withModel { repository, model, _, _ ->
        val config = AlertForwarding.Config(
            AlertForwarding.KIND_WEBHOOK, url = hookUrl, topic = "alerts", token = "tok", includeResolved = false,
        )
        withContext(main) { model.saveAlertForwarding(config) }
        // Shown at once, and kept while the writes land: a settings list read before they
        // landed (another setting's write forces one below) must not revert it to the old
        // config — the failure this pins is the collector there putting the stale row back.
        assertEquals(config, withContext(main) { model.alertForwarding })
        withTimeout(10_000) {
            while (repository.getSetting(AlertForwarding.SETTING_URL) != hookUrl ||
                repository.getSetting(AlertForwarding.SETTING_TOKEN) != "tok"
            ) delay(50)
        }
        repository.insertSetting("forwarding_probe", "1")
        delay(500)
        assertEquals(config, withContext(main) { model.alertForwarding })

        // Clearing the token goes through the same overlay and stays cleared.
        val cleared = config.copy(token = "")
        withContext(main) { model.saveAlertForwarding(cleared) }
        withTimeout(10_000) {
            while (!repository.getSetting(AlertForwarding.SETTING_TOKEN).isNullOrEmpty()) delay(50)
        }
        delay(500)
        assertEquals(cleared, withContext(main) { model.alertForwarding })
    }

    /**
     * Process death during a forwarding retry drops nothing: the attempt count and last outcome
     * are persisted before the wait, and the next ViewModel start surfaces that outcome and
     * resumes the remaining sends to the same target.
     */
    @Test
    fun aRetryInterruptedByProcessDeathIsResumedByTheNextStart() = runBlocking {
        val hits = java.util.concurrent.atomic.AtomicInteger(0)
        val succeed = java.util.concurrent.atomic.AtomicBoolean(false)
        val hook = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
        hook.createContext("/hook") { ex ->
            hits.incrementAndGet()
            posts.add(ex.requestBody.readBytes().toString(Charsets.UTF_8))
            ex.sendResponseHeaders(if (succeed.get()) 204 else 500, -1)
            ex.close()
        }
        hook.start()
        val url = "http://127.0.0.1:${hook.address.port}/hook"
        main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        Dispatchers.setMain(main)
        val application = ApplicationProvider.getApplicationContext<Application>()
        val db = AppDatabase.getDatabase(application)
        val firstStore = ViewModelStore()
        val secondStore = ViewModelStore()
        try {
            withContext(Dispatchers.IO) { db.clearAllTables() }
            val repository = AppRepository(db)
            val hostId = repository.insertServer(ServerEntity(name = "Lab", host = "lab.invalid", username = "fixture")).toInt()
            val host = SwitchableHost()
            val first = withContext(main) { AppViewModel(application, host) }
            firstStore.put("first", first)
            withContext(main) {
                first.saveAlertForwarding(AlertForwarding.Config(AlertForwarding.KIND_WEBHOOK, url = url))
                first.addAlertRule(hostId, HostChecks.HOST_OFFLINE, "/", 0f, "CRITICAL", "0m")
            }
            withTimeout(20_000) {
                while (repository.getSetting(AlertForwarding.SETTING_URL) != url) delay(50)
            }
            withTimeout(20_000) {
                while (repository.getActiveAlerts().isEmpty()) {
                    withContext(main) { first.refreshServer(hostId) }
                    delay(200)
                }
            }
            withTimeout(10_000) { while (hits.get() < 1) delay(50) }
            // The failed first send is persisted (attempts=1, retry due in 5s) before its wait:
            // wait for that record, then kill the first ViewModel inside the wait.
            withTimeout(4_000) {
                while (true) {
                    val stored = repository.getSetting(com.jetsetslow.omniterm.ui.FORWARD_PENDING_SETTING)
                    if (stored != null && org.json.JSONObject(stored).optInt("attempts", -1) == 1) break
                    delay(50)
                }
            }
            clearViewModelsAndAwaitTerminalJobs(firstStore, main)
            assertEquals("the retry never fired in the dead process", 1, hits.get())

            // The next start, with the target healthy and the persisted due time reached.
            succeed.set(true)
            val stored = repository.getSetting(com.jetsetslow.omniterm.ui.FORWARD_PENDING_SETTING)
            assertNotNull(stored)
            val due = org.json.JSONObject(stored!!).put("nextAt", System.currentTimeMillis()).toString()
            repository.insertSetting(com.jetsetslow.omniterm.ui.FORWARD_PENDING_SETTING, due)

            val second = withContext(main) { AppViewModel(application, host) }
            secondStore.put("second", second)
            withTimeout(15_000) { while (hits.get() < 2) delay(50) }
            val resumed = posts.poll(5, TimeUnit.SECONDS)
            assertNotNull("the resumed delivery arrived", resumed)
            assertTrue(resumed!!, resumed.contains(""""event":"triggered""""))
            waitWhileOnMain(main) { second.alertForwardStatus?.second?.ok != true }
            assertEquals(
                "the pending slot is cleared once the delivery lands",
                "",
                repository.getSetting(com.jetsetslow.omniterm.ui.FORWARD_PENDING_SETTING) ?: "",
            )
        } finally {
            hook.stop(0)
            try {
                clearViewModelsAndAwaitTerminalJobs(secondStore, main)
            } finally {
                Dispatchers.resetMain()
                main.close()
            }
        }
    }

    /**
     * The one retarget rule, resumed: a delivery a dead process left mid-retry is a pending
     * retry, so after a restart it goes to the CURRENT forwarding target (retargeted in the
     * database while the process was dead) — exactly as a live retry does — not dropped for
     * no longer matching its original target, and not sent to the original again.
     */
    @Test
    fun aRetryResumedAfterARestartGoesToTheCurrentTarget() = runBlocking {
        val hits1 = java.util.concurrent.atomic.AtomicInteger(0)
        val hits2 = java.util.concurrent.atomic.AtomicInteger(0)
        fun hook(hits: java.util.concurrent.atomic.AtomicInteger, status: Int) =
            HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0).apply {
                createContext("/hook") { ex ->
                    hits.incrementAndGet()
                    posts.add(ex.requestBody.readBytes().toString(Charsets.UTF_8))
                    ex.sendResponseHeaders(status, -1)
                    ex.close()
                }
                start()
            }
        val hook1 = hook(hits1, 500)
        val hook2 = hook(hits2, 204)
        val url1 = "http://127.0.0.1:${hook1.address.port}/hook"
        val url2 = "http://127.0.0.1:${hook2.address.port}/hook"
        main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        Dispatchers.setMain(main)
        val application = ApplicationProvider.getApplicationContext<Application>()
        val db = AppDatabase.getDatabase(application)
        val firstStore = ViewModelStore()
        val secondStore = ViewModelStore()
        try {
            withContext(Dispatchers.IO) { db.clearAllTables() }
            val repository = AppRepository(db)
            val hostId = repository.insertServer(ServerEntity(name = "Lab", host = "lab.invalid", username = "fixture")).toInt()
            val host = SwitchableHost()
            val first = withContext(main) { AppViewModel(application, host) }
            firstStore.put("first", first)
            withContext(main) {
                first.saveAlertForwarding(AlertForwarding.Config(AlertForwarding.KIND_WEBHOOK, url = url1))
                first.addAlertRule(hostId, HostChecks.HOST_OFFLINE, "/", 0f, "CRITICAL", "0m")
            }
            withTimeout(20_000) {
                while (repository.getSetting(AlertForwarding.SETTING_URL) != url1) delay(50)
            }
            withTimeout(20_000) {
                while (repository.getActiveAlerts().isEmpty()) {
                    withContext(main) { first.refreshServer(hostId) }
                    delay(200)
                }
            }
            withTimeout(10_000) { while (hits1.get() < 1) delay(50) }
            withTimeout(4_000) {
                while (true) {
                    val stored = repository.getSetting(com.jetsetslow.omniterm.ui.FORWARD_PENDING_SETTING)
                    if (stored != null && org.json.JSONObject(stored).optInt("attempts", -1) == 1) break
                    delay(50)
                }
            }
            clearViewModelsAndAwaitTerminalJobs(firstStore, main)
            assertEquals(1, hits1.get())

            // Retarget while dead, in the database (no collector advancing a cached config).
            repository.insertSetting(AlertForwarding.SETTING_URL, url2)
            val stored = repository.getSetting(com.jetsetslow.omniterm.ui.FORWARD_PENDING_SETTING)
            assertNotNull(stored)
            val due = org.json.JSONObject(stored!!).put("nextAt", System.currentTimeMillis()).toString()
            repository.insertSetting(com.jetsetslow.omniterm.ui.FORWARD_PENDING_SETTING, due)

            val second = withContext(main) { AppViewModel(application, host) }
            secondStore.put("second", second)
            withTimeout(15_000) { while (hits2.get() < 1) delay(50) }
            assertEquals("the original target gets no resumed send", 1, hits1.get())
            // The first queued post was the original (failed) send; the resumed one is next.
            assertNotNull(posts.poll(5, TimeUnit.SECONDS))
            val resumed = posts.poll(5, TimeUnit.SECONDS)
            assertNotNull("the resumed delivery arrived at the new target", resumed)
            assertTrue(resumed!!, resumed.contains(""""event":"triggered""""))
            waitWhileOnMain(main) { second.alertForwardStatus?.second?.ok != true }
            assertEquals(
                "the pending slot is cleared once the resumed delivery lands on the new target",
                "",
                repository.getSetting(com.jetsetslow.omniterm.ui.FORWARD_PENDING_SETTING) ?: "",
            )
        } finally {
            hook1.stop(0)
            hook2.stop(0)
            try {
                clearViewModelsAndAwaitTerminalJobs(secondStore, main)
            } finally {
                Dispatchers.resetMain()
                main.close()
            }
        }
    }

    /**
     * Two incidents opening together forward ONE delivery at a time: the pending retry lives
     * in one persisted slot, so concurrent deliveries overwrote each other's slot and the
     * first finish cleared the second's pending retry. With the delivery mutex, the second
     * POST does not even start until the gated first delivery completes — and both land.
     */
    @Test
    fun concurrentForwardingsAreSerialisedAndBothDeliver() = runBlocking {
        val gate = java.util.concurrent.CountDownLatch(1)
        val firstHeld = java.util.concurrent.CountDownLatch(1)
        val arrivals = java.util.concurrent.CopyOnWriteArrayList<String>()
        val hook = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
        hook.createContext("/hook") { ex ->
            val body = ex.requestBody.readBytes().toString(Charsets.UTF_8)
            arrivals += body
            if (arrivals.size == 1) {
                firstHeld.countDown()
                gate.await(10, TimeUnit.SECONDS)
            }
            ex.sendResponseHeaders(204, -1)
            ex.close()
        }
        hook.start()
        val url = "http://127.0.0.1:${hook.address.port}/hook"
        main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        Dispatchers.setMain(main)
        val application = ApplicationProvider.getApplicationContext<Application>()
        val db = AppDatabase.getDatabase(application)
        val store = ViewModelStore()
        try {
            withContext(Dispatchers.IO) { db.clearAllTables() }
            val repository = AppRepository(db)
            val hostId = repository.insertServer(ServerEntity(name = "Lab", host = "lab.invalid", username = "fixture")).toInt()
            val model = withContext(main) { AppViewModel(application, SwitchableHost()) }
            store.put("test", model)
            withContext(main) {
                model.saveAlertForwarding(AlertForwarding.Config(AlertForwarding.KIND_WEBHOOK, url = url))
                model.addAlertRule(hostId, HostChecks.HOST_OFFLINE, "/", 0f, "CRITICAL", "0m")
                model.addAlertRule(hostId, HostChecks.HOST_OFFLINE, "/", 0f, "WARNING", "0m")
            }
            withTimeout(20_000) {
                while (repository.getActiveAlerts().size < 2) {
                    withContext(main) { model.refreshServer(hostId) }
                    delay(200)
                }
            }
            assertTrue("the first delivery is held open at the hook", firstHeld.await(5, TimeUnit.SECONDS))
            // While it is held, the second delivery must not have started (serialized), and
            // the single pending slot still names the in-flight delivery, not an overwrite.
            delay(900)
            assertEquals("only the first delivery in flight", 1, arrivals.size)
            val stored = repository.getSetting(com.jetsetslow.omniterm.ui.FORWARD_PENDING_SETTING) ?: ""
            assertTrue("pending slot holds the in-flight delivery: $stored", stored.isNotBlank())

            gate.countDown()
            withTimeout(10_000) { while (arrivals.size < 2) delay(50) }
            waitWhileOnMain(main) { model.alertForwardStatus?.second?.ok != true }
            // That status can be the first delivery's: it is set before the second POST even
            // starts, so the second delivery's own clear may still be on its way (a 1-CPU
            // repeat read its just-persisted entry here). Await that clear, bounded; a slot
            // that is never cleared, the defect this test exists for, still fails below.
            val clearDeadline = System.nanoTime() + 5_000L * 1_000_000
            while (!repository.getSetting(com.jetsetslow.omniterm.ui.FORWARD_PENDING_SETTING).isNullOrEmpty() &&
                System.nanoTime() < clearDeadline
            ) {
                delay(20)
            }
            assertEquals(
                "the pending slot is cleared once both deliveries land",
                "",
                repository.getSetting(com.jetsetslow.omniterm.ui.FORWARD_PENDING_SETTING) ?: "",
            )
        } finally {
            gate.countDown()
            hook.stop(0)
            try {
                clearViewModelsAndAwaitTerminalJobs(store, main)
            } finally {
                Dispatchers.resetMain()
                main.close()
            }
        }
    }

    /**
     * A delivery queued behind an in-flight one is PERSISTED in the bounded queue before it
     * waits its turn: killing the process while the first delivery is still held at the
     * hook resumes BOTH deliveries on the next start, in order, and clears the queue.
     */
    @Test
    fun aDeliveryQueuedBehindAStalledOneIsPersistedAndResumedAfterDeath() = runBlocking {
        val gate = java.util.concurrent.CountDownLatch(1)
        val firstHeld = java.util.concurrent.CountDownLatch(1)
        val succeed = java.util.concurrent.atomic.AtomicBoolean(false)
        val arrivals = java.util.concurrent.CopyOnWriteArrayList<String>()
        val hook = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
        hook.createContext("/hook") { ex ->
            val body = ex.requestBody.readBytes().toString(Charsets.UTF_8)
            arrivals += body
            if (arrivals.size == 1) {
                firstHeld.countDown()
                gate.await(10, TimeUnit.SECONDS)
            }
            ex.sendResponseHeaders(if (succeed.get()) 204 else 500, -1)
            ex.close()
        }
        hook.start()
        val url = "http://127.0.0.1:${hook.address.port}/hook"
        main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        Dispatchers.setMain(main)
        val application = ApplicationProvider.getApplicationContext<Application>()
        val db = AppDatabase.getDatabase(application)
        val firstStore = ViewModelStore()
        val secondStore = ViewModelStore()
        try {
            withContext(Dispatchers.IO) { db.clearAllTables() }
            val repository = AppRepository(db)
            val hostId = repository.insertServer(ServerEntity(name = "Lab", host = "lab.invalid", username = "fixture")).toInt()
            val model = withContext(main) { AppViewModel(application, SwitchableHost()) }
            firstStore.put("first", model)
            withContext(main) {
                model.saveAlertForwarding(AlertForwarding.Config(AlertForwarding.KIND_WEBHOOK, url = url))
                model.addAlertRule(hostId, HostChecks.HOST_OFFLINE, "/", 0f, "CRITICAL", "0m")
                model.addAlertRule(hostId, HostChecks.HOST_OFFLINE, "/", 0f, "WARNING", "0m")
            }
            withTimeout(20_000) {
                while (repository.getActiveAlerts().size < 2) {
                    withContext(main) { model.refreshServer(hostId) }
                    delay(200)
                }
            }
            assertTrue("the first delivery is held open at the hook", firstHeld.await(5, TimeUnit.SECONDS))
            // Both events enqueued: the persisted queue holds the in-flight head plus the
            // queued second delivery, even though only the first POST has started.
            withTimeout(10_000) {
                while (true) {
                    val stored = repository.getSetting(com.jetsetslow.omniterm.ui.FORWARD_PENDING_SETTING) ?: ""
                    if (stored.isBlank()) {
                        delay(50)
                        continue
                    }
                    val root = org.json.JSONObject(stored)
                    val queued = root.optJSONArray("queue")?.length() ?: 0
                    if (queued == 1 && root.optInt("dropped", -1) == 0) break
                    delay(50)
                }
            }
            assertEquals("only the first delivery in flight", 1, arrivals.size)

            // Kill the process while the first delivery is still held at the hook: cancel
            // the VM scope FIRST (sanctioned async-clear pattern), and only then let the
            // held send return its 500. The cancelled head then cannot persist a retry or
            // re-send, and the queued second delivery (cancelled at the delivery mutex)
            // cannot POST either — arrivals stays 1 deterministically. (Releasing the gate
            // first raced death against the head's 5s retry and the mutex grant under
            // full-suite load: Repeat-2 arrived a second POST before the clear landed.)
            coroutineScope {
                val clearing = async { clearViewModelsAndAwaitTerminalJobs(firstStore, main) }
                waitWhileOnMain(main, 10_000) { model.viewModelScope.coroutineContext[Job]?.isActive == true }
                gate.countDown()
                clearing.await()
            }
            assertEquals(1, arrivals.size)

            // Next start, target healthy and the persisted head due now: both deliveries land.
            succeed.set(true)
            val stored = repository.getSetting(com.jetsetslow.omniterm.ui.FORWARD_PENDING_SETTING)
            assertNotNull(stored)
            val root = org.json.JSONObject(stored!!)
            root.put("nextAt", System.currentTimeMillis())
            repository.insertSetting(com.jetsetslow.omniterm.ui.FORWARD_PENDING_SETTING, root.toString())

            val second = withContext(main) { AppViewModel(application, SwitchableHost()) }
            secondStore.put("second", second)
            withTimeout(20_000) { while (arrivals.size < 3) delay(50) }
            val resumedBodies = arrivals.drop(1)
            assertTrue(
                "both the in-flight alert and the queued one resumed: $resumedBodies",
                resumedBodies.any { """"severity":"CRITICAL""" in it } && resumedBodies.any { """"severity":"WARNING""" in it },
            )
            withTimeout(10_000) {
                while ((repository.getSetting(com.jetsetslow.omniterm.ui.FORWARD_PENDING_SETTING) ?: "") != "") delay(50)
            }
        } finally {
            gate.countDown()
            hook.stop(0)
            try {
                clearViewModelsAndAwaitTerminalJobs(secondStore, main)
            } finally {
                Dispatchers.resetMain()
                main.close()
            }
        }
    }

    /**
     * Retarget during the resume wait: a delivery a dead process left mid-retry, resumed
     * with its retry still in the future, rebuilds its first send from the CURRENT
     * settings after the wait — so a retarget landing during that wait, not the target it
     * was bound for at resume start, receives the resumed send. Live and resumed alike.
     */
    @Test
    fun aRetargetDuringTheResumeWaitReceivesTheFirstResumedSend() = runBlocking {
        val hits1 = java.util.concurrent.atomic.AtomicInteger(0)
        val hits2 = java.util.concurrent.atomic.AtomicInteger(0)
        fun hook(hits: java.util.concurrent.atomic.AtomicInteger, status: Int) =
            HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0).apply {
                createContext("/hook") { ex ->
                    hits.incrementAndGet()
                    posts.add(ex.requestBody.readBytes().toString(Charsets.UTF_8))
                    ex.sendResponseHeaders(status, -1)
                    ex.close()
                }
                start()
            }
        val hook1 = hook(hits1, 500)
        val hook2 = hook(hits2, 204)
        val url1 = "http://127.0.0.1:${hook1.address.port}/hook"
        val url2 = "http://127.0.0.1:${hook2.address.port}/hook"
        main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        Dispatchers.setMain(main)
        val application = ApplicationProvider.getApplicationContext<Application>()
        val db = AppDatabase.getDatabase(application)
        val firstStore = ViewModelStore()
        val secondStore = ViewModelStore()
        try {
            withContext(Dispatchers.IO) { db.clearAllTables() }
            val repository = AppRepository(db)
            val hostId = repository.insertServer(ServerEntity(name = "Lab", host = "lab.invalid", username = "fixture")).toInt()
            val host = SwitchableHost()
            val first = withContext(main) { AppViewModel(application, host) }
            firstStore.put("first", first)
            withContext(main) {
                first.saveAlertForwarding(AlertForwarding.Config(AlertForwarding.KIND_WEBHOOK, url = url1))
                first.addAlertRule(hostId, HostChecks.HOST_OFFLINE, "/", 0f, "CRITICAL", "0m")
            }
            withTimeout(20_000) {
                while (repository.getSetting(AlertForwarding.SETTING_URL) != url1) delay(50)
            }
            withTimeout(20_000) {
                while (repository.getActiveAlerts().isEmpty()) {
                    withContext(main) { first.refreshServer(hostId) }
                    delay(200)
                }
            }
            withTimeout(10_000) { while (hits1.get() < 1) delay(50) }
            withTimeout(4_000) {
                while (true) {
                    val stored = repository.getSetting(com.jetsetslow.omniterm.ui.FORWARD_PENDING_SETTING)
                    if (stored != null && org.json.JSONObject(stored).optInt("attempts", -1) == 1) break
                    delay(50)
                }
            }
            clearViewModelsAndAwaitTerminalJobs(firstStore, main)
            assertEquals(1, hits1.get())

            // Resume with the retry due in ~2.5s, and retarget in the database DURING the
            // resumed wait (no collector advancing a cached config first).
            val stored = repository.getSetting(com.jetsetslow.omniterm.ui.FORWARD_PENDING_SETTING)
            assertNotNull(stored)
            val due = org.json.JSONObject(stored!!).put("nextAt", System.currentTimeMillis() + 2_500L).toString()
            repository.insertSetting(com.jetsetslow.omniterm.ui.FORWARD_PENDING_SETTING, due)

            val second = withContext(main) { AppViewModel(application, host) }
            secondStore.put("second", second)
            delay(400)
            repository.insertSetting(AlertForwarding.SETTING_URL, url2)

            withTimeout(20_000) { while (hits2.get() < 1) delay(50) }
            assertEquals("the original target gets no resumed send", 1, hits1.get())
            assertNotNull(posts.poll(5, TimeUnit.SECONDS))
            val resumed = posts.poll(5, TimeUnit.SECONDS)
            assertNotNull("the resumed delivery arrived at the new target", resumed)
            assertTrue(resumed!!, resumed.contains(""""event":"triggered""""))
            waitWhileOnMain(main) { second.alertForwardStatus?.second?.ok != true }
            assertEquals(
                "the pending queue is cleared once the resumed delivery lands on the new target",
                "",
                repository.getSetting(com.jetsetslow.omniterm.ui.FORWARD_PENDING_SETTING) ?: "",
            )
        } finally {
            hook1.stop(0)
            hook2.stop(0)
            try {
                clearViewModelsAndAwaitTerminalJobs(secondStore, main)
            } finally {
                Dispatchers.resetMain()
                main.close()
            }
        }
    }

    private lateinit var main: ExecutorCoroutineDispatcher
    private lateinit var hookUrl: String
    private val posts = LinkedBlockingQueue<String>()

    private suspend fun refreshUntil(model: AppViewModel, hostId: Int, done: suspend () -> Boolean) {
        withTimeout(20_000) {
            while (!done()) {
                withContext(main) { model.refreshServer(hostId) }
                delay(200)
            }
        }
    }

    private fun withModel(body: suspend (AppRepository, AppViewModel, Int, SwitchableHost) -> Unit) = runBlocking {
        val hook = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
        hook.createContext("/hook") { ex ->
            posts.add(ex.requestBody.readBytes().toString(Charsets.UTF_8))
            ex.sendResponseHeaders(204, -1)
            ex.close()
        }
        hook.start()
        hookUrl = "http://127.0.0.1:${hook.address.port}/hook"
        // Real time: AppViewModel deliberately does database work on Dispatchers.IO.
        main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        Dispatchers.setMain(main)
        val store = ViewModelStore()
        try {
            val application = ApplicationProvider.getApplicationContext<Application>()
            val db = AppDatabase.getDatabase(application)
            withContext(Dispatchers.IO) { db.clearAllTables() }
            val repository = AppRepository(db)
            // .invalid never resolves, so the direct port probe fails and the SSH route is tried.
            val hostId = repository.insertServer(ServerEntity(name = "Lab", host = "lab.invalid", username = "fixture")).toInt()
            val host = SwitchableHost()
            val model = withContext(main) { AppViewModel(application, host) }
            store.put("test", model)
            body(repository, model, hostId, host)
        } finally {
            hook.stop(0)
            try {
                clearViewModelsAndAwaitTerminalJobs(store, main)
            } finally {
                Dispatchers.resetMain()
                main.close()
            }
        }
    }

    /** A Linux host that cannot be reached until [up], then answers with healthy metrics. */
    private class SwitchableHost : SshTransport {
        @Volatile var up = false

        override suspend fun exec(creds: SshCredentials, command: String, stdin: String?): String = when {
            !up -> "SSH Error: connect timed out"
            "echo '@MEM'" in command -> "@OS\nLinux\n@CPU\n100.0 id\n@MEM\nMem: 100 20 0 0 0 80\n@DISK\n/dev/root 100 10 90 10% /\n"
            else -> "Linux\n/bin/bash\n"
        }

        override suspend fun execStream(
            creds: SshCredentials,
            command: String,
            stdin: String?,
            onChunk: suspend (String) -> Unit,
        ): String = exec(creds, command, stdin)

        override suspend fun testConnection(creds: SshCredentials): String? = if (up) null else "connect timed out"

        override suspend fun openShell(
            creds: SshCredentials,
            cols: Int,
            rows: Int,
            onPhaseChange: ((String) -> Unit)?,
        ): TerminalSession = error("No shell is opened in these tests")
    }
}
