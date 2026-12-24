package com.jetsetslow.omniterm

import android.app.Application
import android.appwidget.AppWidgetManager
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.ui.widget.OmniTermWidgetService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The home-screen widget is for a quick look at any host: leaving a host out of Fleet does not take it off the widget. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class WidgetAllHostsRobolectricTest {

    @Test
    fun theWidgetAlsoListsAHostLeftOutOfFleet() = runBlocking {
        val application = ApplicationProvider.getApplicationContext<Application>()
        val db = AppDatabase.getDatabase(application)
        withContext(Dispatchers.IO) { db.clearAllTables() }
        try {
            val repository = AppRepository(db)
            val inFleet = repository.insertServer(
                ServerEntity(name = "in fleet", host = "fleet.invalid", username = "fixture"),
            ).toInt()
            val leftOut = repository.insertServer(
                ServerEntity(name = "left out", host = "out.invalid", username = "fixture", inFleet = false),
            ).toInt()
            val service = Robolectric.buildService(OmniTermWidgetService::class.java).create().get()
            val factory = service.onGetViewFactory(
                Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, 1),
            )
            try {
                withContext(Dispatchers.IO) { factory.onDataSetChanged() }
                val shown = (0 until factory.count).map { factory.getItemId(it) }.toSet()
                assertEquals(setOf(inFleet.toLong(), leftOut.toLong()), shown)
            } finally {
                factory.onDestroy()
            }
        } finally {
            withContext(Dispatchers.IO) { db.clearAllTables() }
        }
    }
}
