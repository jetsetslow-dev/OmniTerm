package com.jetsetslow.omniterm

import android.app.Application
import android.net.Uri
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.ui.AppViewModel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.Executors

/**
 * A file pick cancelled while the file is still being copied onto the phone: when the copy ends
 * it must not come back as the pick, and its local copy must not stay on disk.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@OptIn(ExperimentalCoroutinesApi::class)
class FleetPushPickRobolectricTest {
    @Test
    fun cancellingWhileTheFileIsCopiedDropsThePick() = runBlocking {
        val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        Dispatchers.setMain(main)
        val store = ViewModelStore()
        val application = ApplicationProvider.getApplicationContext<Application>()
        val db = AppDatabase.getDatabase(application)
        val started = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Unit>()
        val bytes = "listen 8080\nworkers 4\n".toByteArray()
        var at = 0
        val slow = object : java.io.InputStream() {
            override fun read(): Int {
                if (at == 0 && !started.isCompleted) {
                    started.complete(Unit)
                    kotlinx.coroutines.runBlocking { gate.await() }
                }
                return if (at < bytes.size) bytes[at++].toInt() and 0xff else -1
            }
        }
        try {
            withContext(Dispatchers.IO) { db.clearAllTables() }
            val model = withContext(main) { AppViewModel(application, QuietHosts()) }
            store.put("push", model)
            val uri = Uri.parse("content://fixture/app.conf")
            shadowOf(application.contentResolver).registerInputStream(uri, slow)

            withContext(main) { model.pickFleetPushFile(uri) }
            withTimeout(10_000) { started.await() }
            // The dialog's Cancel, while the copy is still reading.
            withContext(main) { model.clearFleetPushPick() }
            gate.complete(Unit)

            waitWhileOnMain(main, 5_000) { model.fleetPushReading }
            assertNull("a cancelled copy does not come back as the pick", model.fleetPushPick)
            assertTrue(
                "the cancelled copy is not kept on disk",
                File(application.cacheDir, "fleet-push").listFiles().orEmpty().isEmpty(),
            )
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
