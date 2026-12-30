package com.jetsetslow.omniterm

import android.app.Application
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.ui.AppViewModel
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import org.junit.Assume.assumeFalse
import java.util.concurrent.Executors

/** Runs [check] with a real model on an empty database, once its stored settings are read. */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
internal fun withLoadedModel(check: (AppViewModel, CoroutineDispatcher, AppRepository) -> Unit) {
    assumeFalse(
        "Robolectric native runtime is not available on Linux aarch64 hosts.",
        System.getProperty("os.name").equals("Linux", ignoreCase = true) &&
            System.getProperty("os.arch").equals("aarch64", ignoreCase = true),
    )
    val application = ApplicationProvider.getApplicationContext<Application>()
    val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    Dispatchers.setMain(main)
    val store = ViewModelStore()
    val db = AppDatabase.getDatabase(application)
    try {
        val model = runBlocking {
            withContext(Dispatchers.IO) { db.clearAllTables() }
            val model = withContext(main) { AppViewModel(application, QuietHosts()) }
            store.put("test", model)
            waitWhileOnMain(main, 10_000) { !model.securitySettingsLoaded }
            model
        }
        check(model, main, AppRepository(db))
    } finally {
        runBlocking {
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
