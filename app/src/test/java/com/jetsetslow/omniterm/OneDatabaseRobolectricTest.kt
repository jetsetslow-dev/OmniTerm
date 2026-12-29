package com.jetsetslow.omniterm

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.OpenDatabase
import java.util.concurrent.Callable
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The app, a widget and an automation job can all ask for the database first, on their own threads.
 * Each must get the same one: a list that watches one database never hears of a write through another.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class OneDatabaseRobolectricTest {
    @Test
    fun everyFirstCallerGetsTheSameDatabase() {
        val application = ApplicationProvider.getApplicationContext<Application>()
        val field = OpenDatabase::class.java.getDeclaredField("instance").apply { isAccessible = true }
        val shared = field.get(AppDatabase)
        val callers = 8
        val pool = Executors.newFixedThreadPool(callers)
        try {
            repeat(20) {
                field.set(AppDatabase, null)
                val together = CyclicBarrier(callers)
                val databases = pool.invokeAll(
                    List(callers) {
                        Callable {
                            together.await()
                            AppDatabase.getDatabase(application)
                        }
                    },
                ).map { it.get() }
                assertEquals("databases built for one app", 1, databases.distinctBy(System::identityHashCode).size)
            }
        } finally {
            field.set(AppDatabase, shared)
            pool.shutdownNow()
        }
    }
}
