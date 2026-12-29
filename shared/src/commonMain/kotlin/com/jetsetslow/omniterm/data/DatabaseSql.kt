package com.jetsetslow.omniterm.data

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteStatement

/** Runs [sql] with [args] (text, whole numbers, decimals or null) in place of its question marks. */
internal fun SQLiteConnection.execSQL(sql: String, args: List<Any?>) {
    prepare(sql).use { statement ->
        args.forEachIndexed { i, value ->
            when (value) {
                null -> statement.bindNull(i + 1)
                is String -> statement.bindText(i + 1, value)
                is Int -> statement.bindLong(i + 1, value.toLong())
                is Long -> statement.bindLong(i + 1, value)
                is Float -> statement.bindDouble(i + 1, value.toDouble())
                is Double -> statement.bindDouble(i + 1, value)
                else -> error("Cannot bind $value")
            }
        }
        statement.step()
    }
}

/** [read] for each row [sql] finds. */
internal fun <T> SQLiteConnection.rows(sql: String, read: SQLiteStatement.() -> T): List<T> =
    prepare(sql).use { statement -> buildList { while (statement.step()) add(statement.read()) } }

internal fun SQLiteStatement.textOrNull(column: Int): String? = if (isNull(column)) null else getText(column)

internal fun SQLiteStatement.text(column: Int): String = textOrNull(column).orEmpty()

internal fun SQLiteStatement.int(column: Int): Int = intOrNull(column) ?: 0

internal fun SQLiteStatement.intOrNull(column: Int): Int? = if (isNull(column)) null else getLong(column).toInt()
