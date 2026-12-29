package com.jetsetslow.omniterm.data

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteStatement
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.lang.reflect.Proxy

private val schemas = listOf(File("."), File("app")).map { File(it, "schemas/com.jetsetslow.omniterm.data.AppDatabase") }.first { it.isDirectory }

/** [table]'s columns in exported schema [version], each with whether it is NOT NULL and its affinity. */
internal fun columns(version: Int, table: String): Map<String, Pair<Boolean, String>> {
    val database = Json.parseToJsonElement(File(schemas, "$version.json").readText()).jsonObject.getValue("database").jsonObject
    val entity = database.getValue("entities").jsonArray.map { it.jsonObject }.single { it.text("tableName") == table }
    return entity.getValue("fields").jsonArray.associate { f ->
        val field = f.jsonObject
        field.text("columnName") to ((field["notNull"]?.jsonPrimitive?.boolean ?: false) to field.text("affinity"))
    }
}

private fun JsonObject.text(key: String) = getValue(key).jsonPrimitive.content

/** What the migration from version [from], which only alters tables, runs. */
internal fun statementsOf(from: Int): List<String> {
    val run = mutableListOf<String>()
    val connection = object : SQLiteConnection {
        override fun prepare(sql: String): SQLiteStatement {
            check(sql.startsWith("ALTER TABLE")) { "the migration only alters tables, it ran $sql" }
            run += sql
            return Proxy.newProxyInstance(javaClass.classLoader, arrayOf(SQLiteStatement::class.java)) { _, method, _ ->
                if (method.name == "step") false else null
            } as SQLiteStatement
        }

        override fun close() = Unit
    }
    AppDatabase.ALL_MIGRATIONS.single { it.startVersion == from }.migrate(connection)
    return run
}
