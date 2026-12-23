package com.jetsetslow.omniterm

import android.app.Application
import androidx.room.Room
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.tunnel.TunnelManager
import java.util.concurrent.Executors

/**
 * An empty in-memory database in place of the shared one until [close], which answers a read on the
 * calling thread: a coroutine that reads it goes on without a pause, as it does on a phone whose
 * database thread answers before the caller has stopped to wait.
 */
internal class InstantDatabase(application: Application) : AutoCloseable {
    private val shared = AppDatabase.getDatabase(application)
    private val writes = Executors.newSingleThreadExecutor()
    private val instant = Room.inMemoryDatabaseBuilder(application, AppDatabase::class.java)
        .setQueryExecutor { it.run() }
        .setTransactionExecutor(writes)
        .allowMainThreadQueries()
        .build()
        .also(AppDatabase::replaceForTests)

    override fun close() {
        AppDatabase.replaceForTests(shared)
        // Each ViewModel points the tunnel lookup at its own repository.
        TunnelManager.attach(AppRepository(shared))
        instant.close()
        writes.shutdown()
    }
}
