package com.jetsetslow.omniterm

import android.app.Application
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.ui.AppViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeFalse
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.Executors

/**
 * The "Attach in control mode" checkbox is remembered per host (owner, 2026-11-22). A host never
 * chosen for follows Settings' default, also after that default changes; a host's own choice
 * stays, across a restart too.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@OptIn(ExperimentalCoroutinesApi::class)
class AttachInControlModeRobolectricTest {

    @Before
    fun skipOnAarch64() {
        assumeFalse(
            "Robolectric native runtime is not available on Linux aarch64 hosts.",
            System.getProperty("os.name").equals("Linux", ignoreCase = true) &&
                System.getProperty("os.arch").equals("aarch64", ignoreCase = true),
        )
    }

    @Test
    fun theChoiceIsRememberedPerHostAndOtherwiseFollowsTheDefault() = runBlocking {
        // A real Main dispatcher, and the model cleared and awaited afterwards: a ViewModel left
        // running into the next class races its resetMain (see clearViewModelsAndAwaitTerminalJobs).
        val main = Executors.newSingleThreadExecutor { Thread(it, "control-mode-main") }.asCoroutineDispatcher()
        Dispatchers.setMain(main)
        val store = ViewModelStore()
        val application = ApplicationProvider.getApplicationContext<Application>()
        val db = AppDatabase.getDatabase(application)
        val repo = AppRepository(db)
        try {
            withContext(Dispatchers.IO) { db.clearAllTables() }
            val a = repo.insertServer(host("Tmux A")).toInt()
            val b = repo.insertServer(host("Tmux B")).toInt()
            val model = withContext(main) { AppViewModel(application, QuietHosts()) }
            store.put("first", model)
            waitWhileOnMain(main, 10_000) { model.servers.value.size < 2 }
            withContext(main) {
                val hostA = model.servers.value.first { it.id == a }
                val hostB = model.servers.value.first { it.id == b }
                assertEquals("both start at the Settings default", false to false, model.tmuxControlModeFor(hostA) to model.tmuxControlModeFor(hostB))
            }

            repo.updateTmuxControlMode(a, true)
            waitWhileOnMain(main, 10_000) { model.servers.value.first { it.id == a }.tmuxControlMode != true }
            withContext(main) {
                val hostA = model.servers.value.first { it.id == a }
                val hostB = model.servers.value.first { it.id == b }
                assertEquals("choosing it on A leaves B alone", true to false, model.tmuxControlModeFor(hostA) to model.tmuxControlModeFor(hostB))
                model.saveTmuxControlMode(true)
            }
            repo.updateTmuxControlMode(a, false)
            waitWhileOnMain(main, 10_000) { model.servers.value.first { it.id == a }.tmuxControlMode != false || !model.tmuxControlMode }
            withContext(main) {
                val hostA = model.servers.value.first { it.id == a }
                val hostB = model.servers.value.first { it.id == b }
                assertEquals("B follows the new default; A keeps its own", false to true, model.tmuxControlModeFor(hostA) to model.tmuxControlModeFor(hostB))
            }
            assertEquals("B was never chosen for", null, repo.getServerById(b)?.tmuxControlMode)

            // OmniTerm restarted: A's choice is still A's.
            val again = withContext(main) { AppViewModel(application, QuietHosts()) }
            store.put("again", again)
            waitWhileOnMain(main, 10_000) { again.servers.value.size < 2 || !again.tmuxControlMode }
            withContext(main) {
                val hostA = again.servers.value.first { it.id == a }
                val hostB = again.servers.value.first { it.id == b }
                assertEquals(false to true, again.tmuxControlModeFor(hostA) to again.tmuxControlModeFor(hostB))
            }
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

    private fun host(name: String) =
        ServerEntity(name = name, host = "${name.lowercase().replace(' ', '-')}.invalid", username = "fixture", persistentSession = true)
}
