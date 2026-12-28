package com.jetsetslow.omniterm.data

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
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

/** What [migration], which only alters tables, runs. */
internal fun statementsOf(migration: Migration): List<String> {
    val run = mutableListOf<String>()
    val db = Proxy.newProxyInstance(Migration::class.java.classLoader, arrayOf(SupportSQLiteDatabase::class.java)) { _, method, args ->
        check(method.name == "execSQL") { "the migration only alters tables, it called ${method.name}" }
        run += args!![0] as String
        null
    } as SupportSQLiteDatabase
    migration.migrate(db)
    return run
}
