package com.jetsetslow.omniterm

import android.app.Application
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.data.ssh.SshTransport
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.HostLimitRemoval
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import java.util.concurrent.Executors

/** A real view model on an empty real database, for the tests about the free build's host limit. */
internal class HostLimitFixture(
    val model: AppViewModel,
    val repository: AppRepository,
    val db: AppDatabase,
    private val main: CoroutineDispatcher,
) {
    suspend fun <T> onMain(block: () -> T): T = withContext(main) { block() }

    suspend fun until(condition: () -> Boolean) = waitWhileOnMain(main, 10_000) { !condition() }

    suspend fun addHosts(vararg names: String): List<Int> = names.map { name ->
        repository.insertServer(host(name, "${name.lowercase().replace(' ', '-')}.invalid")).toInt()
    }

    suspend fun hostNames(): List<String> = repository.getAllServers().map { it.name }.sorted()

    /** Whether the prompt shows once every read it may have started has had time to finish. */
    suspend fun promptShows(): Boolean {
        repeat(25) {
            if (onMain { model.hostLimitReconciliationRequired }) return true
            delay(20)
        }
        return false
    }

    /** Picks [keepId] in the dialog's place, once the prompt is up, and returns the list it shows. */
    suspend fun choose(keepId: Int) = run {
        until { model.hostLimitReconciliationRequired }
        onMain { model.chooseHostToKeep(keepId) }
        until { model.hostLimitRemoval?.keepId == keepId }
        checkNotNull(onMain { model.hostLimitRemoval })
    }

    /** "Keep selected", waited for. */
    suspend fun keep(removal: HostLimitRemoval) {
        onMain { model.keepOnlyHostAfterLimitChange(removal) }
        until { !model.hostLimitRemovalRunning }
    }

    companion object {
        fun host(name: String, address: String) =
            ServerEntity(name = name, host = address, username = "fixture", authType = "password", authPassword = "fixture-secret")
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
internal fun withHostLimitFixture(transport: SshTransport = QuietHosts(), block: suspend HostLimitFixture.() -> Unit) = runBlocking {
    val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    Dispatchers.setMain(main)
    val store = ViewModelStore()
    try {
        val application = ApplicationProvider.getApplicationContext<Application>()
        val db = AppDatabase.getDatabase(application)
        withContext(Dispatchers.IO) { db.clearAllTables() }
        val model = withContext(main) { AppViewModel(application, transport) }
        store.put("test", model)
        HostLimitFixture(model, AppRepository(db), db, main).block()
    } finally {
        try {
            clearViewModelsAndAwaitTerminalJobs(store, main)
        } finally {
            Dispatchers.resetMain()
            main.close()
        }
    }
}
