package com.jetsetslow.omniterm.data

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.NativeSQLiteDriver
import androidx.sqlite.execSQL
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import platform.Foundation.NSFileManager
import platform.Foundation.NSProcessInfo
import platform.Foundation.NSString
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSUTF8StringEncoding
import platform.Foundation.NSUUID
import platform.Foundation.stringWithContentsOfFile
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalForeignApi::class)
class AppDatabaseIosTest {
    private val file = "${NSTemporaryDirectory()}/${NSUUID().UUIDString}.db"

    @AfterTest
    fun deleteTheFile() = listOf("", "-wal", "-shm").forEach { NSFileManager.defaultManager.removeItemAtPath(file + it, null) }

    private fun <T> opened(check: suspend (AppDatabase) -> T): T {
        val db = openDatabase(file)
        return try {
            runBlocking { check(db) }
        } finally {
            db.close()
        }
    }

    @Test
    fun aSavedHostIsThereAfterTheDatabaseIsClosedAndOpenedAgain() {
        opened { it.serverDao().insertServer(ServerEntity(name = "Büro", host = "10.0.0.5", port = 2222, username = "ops")) }

        val saved = opened { it.serverDao().getAllServersFlow().first() }.single()

        assertEquals(listOf("Büro", "10.0.0.5", 2222, "ops"), listOf(saved.name, saved.host, saved.port, saved.username))
    }

    /** Room compares every table with the newest schema after the last migration, and refuses to open on a difference. */
    @Test
    fun theOldestDatabaseWithASchemaIsUpgradedThroughEveryVersion() {
        val connection = NativeSQLiteDriver().open(file)
        try {
            connection.createVersion(8)
        } finally {
            connection.close()
        }

        assertEquals(emptyList(), opened { it.serverDao().getAllServers() })
    }

    private fun SQLiteConnection.createVersion(version: Int) {
        val folder = checkNotNull(NSProcessInfo.processInfo.environment["OMNITERM_SCHEMAS"]) { "The build passes the schemas' folder" }
        val text = checkNotNull(NSString.stringWithContentsOfFile("$folder/$version.json", NSUTF8StringEncoding, null))
        val database = Json.parseToJsonElement(text).jsonObject.getValue("database").jsonObject
        for (table in database.getValue("entities").jsonArray.map { it.jsonObject }) {
            val name = table.text("tableName")
            val indices = table["indices"]?.jsonArray.orEmpty().map { it.jsonObject }
            (listOf(table) + indices).forEach { execSQL(it.text("createSql").replace("\${TABLE_NAME}", name)) }
        }
        database.getValue("setupQueries").jsonArray.forEach { execSQL(it.jsonPrimitive.content) }
        execSQL("PRAGMA user_version = $version")
    }

    private fun JsonObject.text(key: String) = getValue(key).jsonPrimitive.content
}
