package com.jetsetslow.omniterm

import android.app.Application
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.BackupSelection
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.Executors

/**
 * proxyCommand is kept only for old backups: no connect path reads it, but a backup that still
 * carries it must restore without error, and the value must survive the round trip.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@OptIn(ExperimentalCoroutinesApi::class)
class ProxyCommandBackupRobolectricTest {
    @get:Rule val keyStore = TestAndroidKeyStore()

    @Test
    fun anOldBackupWithProxyCommandRestoresItWithoutError() = runBlocking {
        val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        Dispatchers.setMain(main)
        val store = ViewModelStore()
        val application = ApplicationProvider.getApplicationContext<Application>()
        val db = AppDatabase.getDatabase(application)
        val repo = AppRepository(db)
        try {
            withContext(Dispatchers.IO) { db.clearAllTables() }
            val model = withContext(main) { AppViewModel(application) }
            store.put("backup", model)
            // An old backup document: schema 1, one host, with the proxy command older
            // editor versions wrote.
            val oldBackup = """
                {
                  "format": "omniterm-backup",
                  "schema": 1,
                  "servers": [
                    {
                      "id": 7,
                      "name": "Old proxy fixture",
                      "host": "oldproxy.invalid",
                      "port": 22,
                      "username": "fixture-user",
                      "proxyCommand": "ssh -W %h:%p jump.invalid"
                    }
                  ]
                }
            """.trimIndent()

            val restored = CompletableDeferred<Pair<Boolean, String>>()
            withContext(main) {
                model.restoreEncryptedBackup(oldBackup, "", BackupSelection.NONE.copy(servers = true)) { ok, message ->
                    restored.complete(ok to message)
                }
            }
            val (restoreOk, restoreMessage) = withTimeout(10_000) { restored.await() }
            assertTrue(restoreMessage, restoreOk)
            waitWhileOnMain(main) { model.backupRestoreRunning }

            val host = repo.getAllServers().single { it.name == "Old proxy fixture" }
            assertEquals("ssh -W %h:%p jump.invalid", host.proxyCommand)
        } finally {
            try {
                clearViewModelsAndAwaitTerminalJobs(store, main)
                withContext(Dispatchers.IO) { db.clearAllTables() }
            } finally {
                Dispatchers.resetMain()
                main.close()
            }
        }
    }
}
