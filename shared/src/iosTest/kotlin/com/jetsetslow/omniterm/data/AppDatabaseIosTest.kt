package com.jetsetslow.omniterm.data

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import platform.Foundation.NSData
import platform.Foundation.NSFileManager
import platform.Foundation.NSProcessInfo
import platform.Foundation.NSString
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSUTF8StringEncoding
import platform.Foundation.NSUUID
import platform.Foundation.dataWithContentsOfFile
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

    @Test
    fun aTransactionThatFailsSavesNothing() = opened { db ->
        val failed = runCatching {
            db.transaction {
                db.save("outer")
                db.transaction { db.save("inner") }
                assertEquals(2, db.serverDao().getAllServers().size, "its own writes are visible inside")
                error("stop")
            }
        }

        assertEquals("stop", failed.exceptionOrNull()?.message)
        assertEquals(emptyList(), db.serverDao().getAllServers())
    }

    @Test
    fun aTransactionInsideAnotherIsSavedWithIt() {
        val given = opened { db ->
            db.transaction {
                db.save("outer")
                db.transaction { db.save("inner") }
                "done"
            }
        }

        assertEquals("done", given)
        assertEquals(listOf("inner", "outer"), opened { db -> db.serverDao().getAllServers().map { it.name }.sorted() })
    }

    @Test
    fun anAddressSavedAsPlainTextIsReplacedInTheFileItself() = opened { db ->
        db.appSettingDao().insertSetting(AppSettingEntity(AlertForwarding.SETTING_URL, "https://alerts.example/plain"))
        val repository = AppRepository(db, SecretText(Reversing))

        repository.encryptSavedAlertAddress()

        assertEquals("https://alerts.example/plain", repository.getSetting(AlertForwarding.SETTING_URL))
        assertEquals(true, db.appSettingDao().getSetting(AlertForwarding.SETTING_URL)?.value?.startsWith("enc:v1:"))
        assertEquals(0uL, NSData.dataWithContentsOfFile("$file-wal")?.length ?: 0uL, "SQLite's log still holds the old text")
    }

    @Test
    fun aHostSignsInWithItsSavedPasswordThroughItsJumpHost() = opened { db ->
        val repository = AppRepository(db, SecretText(Reversing))
        val jump = repository.insertServer(ServerEntity(name = "Gate", host = "10.0.0.1", port = 2201, username = "hop", authPassword = "gate-pass"))
        val id = repository.insertServer(
            ServerEntity(
                name = "Inner", host = "10.0.0.9", username = "ops", authPassword = "inner-pass",
                proxyType = "ssh", jumpHostId = jump.toInt(), tunnelId = 7, tunnelHost = "inner.tail",
            ),
        )
        val inner = checkNotNull(repository.getServerById(id.toInt()))

        val through = HostCredentials.build(repository, inner, posixShell = true) { it }
        val direct = HostCredentials.build(repository, inner, posixShell = true) { null }

        assertEquals(listOf("ops", "inner-pass", "10.0.0.1", 2201, "hop", "gate-pass"), with(through) { listOf(username, password, proxyHost, proxyPort, proxyUser, proxyPassword) })
        assertEquals(listOf(7, "inner.tail"), listOf(through.tunnelId, through.tunnelHost))
        assertEquals(listOf(null, ""), listOf(direct.tunnelId, direct.tunnelHost))
    }

    private suspend fun AppDatabase.save(name: String) =
        serverDao().insertServer(ServerEntity(name = name, host = "10.0.0.5", port = 22, username = "ops"))

    /** Stands in for the phone's key. */
    private object Reversing : SecretCipher {
        override fun seal(plain: ByteArray) = plain.reversedArray()
        override fun unseal(sealed: ByteArray) = sealed.reversedArray()
    }

    /** Room compares every table with the newest schema after the last migration, and refuses to open on a difference. */
    @Test
    fun theOldestDatabaseWithASchemaIsUpgradedThroughEveryVersion() {
        val connection = BundledSQLiteDriver().open(file)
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
