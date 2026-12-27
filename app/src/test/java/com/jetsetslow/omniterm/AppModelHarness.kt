package com.jetsetslow.omniterm

import android.app.Application
import android.net.Uri
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.BackupSelection
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertTrue
import org.robolectric.Shadows.shadowOf
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executors

private const val PASSPHRASE = "app-model-harness-backup-passphrase"
private val application: Application get() = ApplicationProvider.getApplicationContext()

/** Runs [block] with a real view model on its own main thread over an empty database, and cleans up. */
@OptIn(ExperimentalCoroutinesApi::class)
internal fun withAppModel(block: suspend (AppViewModel, CoroutineDispatcher, AppRepository) -> Unit) = runBlocking {
    val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    Dispatchers.setMain(main)
    val store = ViewModelStore()
    val db = AppDatabase.getDatabase(application)
    try {
        withContext(Dispatchers.IO) { db.clearAllTables() }
        val model = withContext(main) { AppViewModel(application) }
        store.put("app-model", model)
        block(model, main, AppRepository(db))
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

/** An encrypted backup of everything [model] has, for [restoreBackup]. */
internal suspend fun exportBackup(model: AppViewModel, main: CoroutineDispatcher): String {
    val uri = Uri.parse("content://backup-fixture/app-model.json")
    val bytes = ByteArrayOutputStream()
    shadowOf(application.contentResolver).registerOutputStream(uri, bytes)
    val exported = CompletableDeferred<Pair<Boolean, String>>()
    withContext(main) { model.exportBackup(uri, PASSPHRASE, application, BackupSelection()) { ok, text -> exported.complete(ok to text) } }
    val (ok, text) = withTimeout(10_000) { exported.await() }
    assertTrue(text, ok)
    waitWhileOnMain(main) { model.backupExportRunning }
    return bytes.toString(Charsets.UTF_8)
}

/** Restores [backup], encrypted by [exportBackup] or plain, and returns what the app says of it. */
internal suspend fun restoreBackup(model: AppViewModel, main: CoroutineDispatcher, backup: String): String {
    val restored = CompletableDeferred<Pair<Boolean, String>>()
    withContext(main) { model.restoreEncryptedBackup(backup, PASSPHRASE, BackupSelection()) { ok, text -> restored.complete(ok to text) } }
    val (ok, text) = withTimeout(10_000) { restored.await() }
    assertTrue(text, ok)
    waitWhileOnMain(main) { model.backupRestoreRunning }
    return text
}
