package com.jetsetslow.omniterm

import android.app.Application
import androidx.compose.runtime.MutableState
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.data.SftpFile
import com.jetsetslow.omniterm.data.ssh.SshTransport
import com.jetsetslow.omniterm.ui.AppViewModel
import java.util.concurrent.Executors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext

internal fun fixtureFiles() = listOf(
    SftpFile(name = "aaa.txt", isDirectory = false, size = 12, modDate = "2026-01-01"),
    SftpFile(name = "docs", isDirectory = true, size = 0, modDate = "2026-01-01"),
)

/** A real view model over a real (in-memory Robolectric) database, with one saved host. */
@OptIn(ExperimentalCoroutinesApi::class)
internal fun withSftpModel(
    transport: SshTransport = QuietHosts(),
    seed: (AppViewModel) -> Unit = {},
    body: (AppViewModel) -> Unit,
) = runBlocking {
    val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    Dispatchers.setMain(main)
    val store = ViewModelStore()
    val application = ApplicationProvider.getApplicationContext<Application>()
    val db = AppDatabase.getDatabase(application)
    try {
        withContext(Dispatchers.IO) { db.clearAllTables() }
        val repository = AppRepository(db)
        repository.insertServer(ServerEntity(name = "Fixture", host = "127.0.0.1", port = 1, username = "fixture"))
        val model = withContext(main) { AppViewModel(application, transport) }
        store.put("files-screen", model)
        waitWhileOnMain(main, 10_000) { model.servers.value.isEmpty() }
        withContext(main) { seed(model) }
        body(model)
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

/** Sets a delegated `mutableStateOf` property the view model keeps private-set, for arranging a screen. */
internal fun setModelState(model: AppViewModel, property: String, value: Any?) {
    var type: Class<*>? = model.javaClass
    while (type != null) {
        val field = type.declaredFields.firstOrNull { it.name == "$property\$delegate" }
        if (field != null) {
            field.isAccessible = true
            @Suppress("UNCHECKED_CAST")
            (field.get(model) as MutableState<Any?>).value = value
            return
        }
        type = type.superclass
    }
    error("No delegated state field for $property on ${model.javaClass.name}")
}
