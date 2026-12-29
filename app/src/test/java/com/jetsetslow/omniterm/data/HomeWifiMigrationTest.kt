package com.jetsetslow.omniterm.data

import android.app.Application
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.sqlite.driver.SupportSQLiteConnection
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.data.tunnel.TunnelNetworks
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Version 40 makes one home Wi-Fi list of the lists each tunnel had, and loses no name. The whole
 * migration runs against the exported schema in `AppDatabaseMigrationTest` (device).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class HomeWifiMigrationTest {
    @Test
    fun everyTunnelsNamesGoIntoTheOneListOnceInTheOrderTheyWereAdded() = migrated("Home\nOffice", "", "Office\nCafé, upstairs", " Guest ") { list, left ->
        assertEquals(listOf("Home", "Office", "Café, upstairs", " Guest "), list?.let(TunnelNetworks::names))
        assertEquals("the tunnels keep no list of their own", listOf("", "", "", ""), left)
    }

    @Test
    fun noNameIsLostToALimitHoweverManyTunnelsHadTheirOwn() {
        val names = (1..12).map { tunnel -> (1..10).map { "net $tunnel-$it" } }
        migrated(*names.map { it.joinToString("\n") }.toTypedArray()) { list, _ ->
            assertEquals(names.flatten(), list?.let(TunnelNetworks::names))
        }
    }

    @Test
    fun withNoNamesNothingIsSaved() = migrated("", "") { list, _ -> assertEquals(null, list) }

    /** Runs the migration with one tunnel per entry of [wifi]; [check] gets the saved list and each tunnel's own. */
    private fun migrated(vararg wifi: String, check: (list: String?, left: List<String>) -> Unit) {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val memory = SupportSQLiteOpenHelper.Configuration.builder(context).name(null).callback(object : SupportSQLiteOpenHelper.Callback(39) {
            override fun onCreate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE tunnels (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, directWifi TEXT NOT NULL DEFAULT '')")
                db.execSQL("CREATE TABLE app_settings (`key` TEXT NOT NULL, value TEXT NOT NULL, PRIMARY KEY(`key`))")
                db.execSQL("CREATE TABLE credential_profiles (id INTEGER PRIMARY KEY)")
                db.execSQL("CREATE TABLE network_shares (id INTEGER PRIMARY KEY)")
            }

            override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
        }).build()
        FrameworkSQLiteOpenHelperFactory().create(memory).use { helper ->
            val db = helper.writableDatabase
            wifi.forEach { db.execSQL("INSERT INTO tunnels (directWifi) VALUES (?)", arrayOf<Any>(it)) }
            AppDatabase.ALL_MIGRATIONS.single { it.startVersion == 39 }.migrate(SupportSQLiteConnection(db))
            fun texts(sql: String) = db.query(sql).use { rows -> buildList { while (rows.moveToNext()) add(rows.getString(0)) } }
            check(
                texts("SELECT value FROM app_settings WHERE `key` = '${TunnelNetworks.HOME_WIFI_SETTING}'").singleOrNull(),
                texts("SELECT directWifi FROM tunnels ORDER BY id"),
            )
        }
    }
}
