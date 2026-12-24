package com.jetsetslow.omniterm.data

import androidx.sqlite.db.SupportSQLiteDatabase
import com.google.common.truth.Truth.assertThat
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Test
import java.io.File
import java.lang.reflect.Proxy

/**
 * Version 39 gives saved Kubernetes clusters and Telnet hosts a tunnel (OB-1). Every row saved
 * before keeps going direct, as it did: the new column is nullable with no default, so it reads
 * NULL. The migration itself runs against a real database in `AppDatabaseMigrationTest` (device).
 */
class KubeTelnetTunnelMigrationTest {
    private val schemas = listOf(File("."), File("app")).map { File(it, "schemas/com.jetsetslow.omniterm.data.AppDatabase") }.first { it.isDirectory }

    /** [table]'s columns in exported schema [version], each with whether it is NOT NULL and its affinity. */
    private fun columns(version: Int, table: String): Map<String, Pair<Boolean, String>> {
        val database = Json.parseToJsonElement(File(schemas, "$version.json").readText()).jsonObject.getValue("database").jsonObject
        val entity = database.getValue("entities").jsonArray.map { it.jsonObject }.single { it.text("tableName") == table }
        return entity.getValue("fields").jsonArray.associate { f ->
            val field = f.jsonObject
            field.text("columnName") to ((field["notNull"]?.jsonPrimitive?.boolean ?: false) to field.text("affinity"))
        }
    }

    private fun JsonObject.text(key: String) = getValue(key).jsonPrimitive.content

    @Test
    fun clustersAndTelnetHostsGainANullableTunnelColumn() {
        for (table in listOf("kube_clusters", "telnet_hosts")) {
            assertThat(columns(38, table)).doesNotContainKey("tunnelId")
            val now = columns(39, table)
            assertThat(now["tunnelId"]).isEqualTo(false to "INTEGER")
            assertThat(now - "tunnelId").isEqualTo(columns(38, table))
        }
    }

    @Test
    fun theMigrationAddsOnlyThoseColumnsWithNoDefault() {
        val run = mutableListOf<String>()
        val db = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(SupportSQLiteDatabase::class.java)) { _, method, args ->
            check(method.name == "execSQL") { "the migration only alters tables, it called ${method.name}" }
            run += args!![0] as String
            null
        } as SupportSQLiteDatabase

        AppDatabase.MIGRATION_38_39.migrate(db)

        assertThat(run).containsExactly(
            "ALTER TABLE `kube_clusters` ADD COLUMN `tunnelId` INTEGER",
            "ALTER TABLE `telnet_hosts` ADD COLUMN `tunnelId` INTEGER",
        )
        assertThat(AppDatabase.ALL_MIGRATIONS.last()).isSameInstanceAs(AppDatabase.MIGRATION_38_39)
    }
}
