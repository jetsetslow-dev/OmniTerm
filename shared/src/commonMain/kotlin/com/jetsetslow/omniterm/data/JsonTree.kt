package com.jetsetslow.omniterm.data

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

// Reading a JSON answer already parsed into plain maps, lists, strings and numbers (as Moshi's
// `Any` adapter gives it), shared by the Kubernetes and Proxmox clients. Plain Kotlin, so a client
// whose HTTP library is swapped keeps reading its answers the same way.

/** The value at [path], one object key per step; null where a step is missing. */
fun Any?.at(vararg path: String): Any? = path.fold(this) { node, key -> (node as? Map<*, *>)?.get(key) }

/** The value at [path] as kubectl's jsonpath prints it: whole numbers without ".0", missing as "". */
fun Any?.text(vararg path: String): String = when (val value = at(*path)) {
    null -> ""
    is Double -> if (value % 1.0 == 0.0) value.toLong().toString() else value.toString()
    else -> value.toString()
}

/** The list at [path], or an empty one. */
fun Any?.list(vararg path: String): List<Any?> = at(*path) as? List<*> ?: emptyList()

/** Reads [text] as the same tree Moshi's `Any` adapter gives: objects as maps in file order,
 * arrays as lists, every number as Double, and String, Boolean, null. */
fun readJsonTree(text: String, lenient: Boolean = false): Any? {
    checkJsonNesting(text)
    checkDuplicateKeys(text)
    val json = if (lenient) LENIENT_JSON else STRICT_JSON
    val source = if (lenient) normalizeLenientJson(text) else text
    val element = try {
        json.parseToJsonElement(source)
    } catch (e: Exception) {
        if (!lenient) throw e
        json.parseToJsonElement(normalizeLenientJson(firstJsonValue(text)))
    }
    return element.toPlainValue(strict = !lenient)
}

/** Throws [IllegalArgumentException] when [text]'s JSON objects/arrays nest past [maxNesting] (strings aside). */
fun checkJsonNesting(text: String, maxNesting: Int = MAX_JSON_NESTING) {
    var depth = 0
    var inString = false
    var escaped = false
    for (c in text) {
        if (inString) {
            when {
                escaped -> escaped = false
                c == '\\' -> escaped = true
                c == '"' -> inString = false
            }
        } else when (c) {
            '"' -> inString = true
            '{', '[' -> if (++depth > maxNesting) throw IllegalArgumentException("This JSON is nested too deeply.")
            '}', ']' -> depth--
        }
    }
}

private fun checkDuplicateKeys(text: String) {
    val stack = ArrayDeque<MutableSet<String>?>()
    var i = 0
    var expectKey = false
    fun skipWs() { while (i < text.length && text[i].isWhitespace()) i++ }
    fun readString(): String {
        val out = StringBuilder()
        i++ // opening quote
        while (i < text.length) {
            val c = text[i++]
            if (c == '"') return out.toString()
            if (c == '\\' && i < text.length) {
                val e = text[i++]
                if (e == 'u' && i + 4 <= text.length) {
                    out.append(text.substring(i - 2, i + 4))
                    i += 4
                } else {
                    out.append('\\')
                    out.append(e)
                }
            } else {
                out.append(c)
            }
        }
        return out.toString()
    }
    while (i < text.length) {
        val c = text[i]
        when {
            c.isWhitespace() -> i++
            c == '"' -> {
                val s = readString()
                if (expectKey) {
                    val keys = stack.lastOrNull()
                    if (keys != null && !keys.add(s)) throw IllegalArgumentException("Duplicate key: $s")
                    skipWs()
                    if (i < text.length && text[i] == ':') i++
                    expectKey = false
                }
            }
            c == '{' -> { stack.addLast(mutableSetOf()); expectKey = true; i++ }
            c == '[' -> { stack.addLast(null); i++ }
            c == '}' || c == ']' -> { if (stack.isNotEmpty()) stack.removeLast(); expectKey = false; i++ }
            c == ',' -> {
                i++
                expectKey = stack.lastOrNull() != null
            }
            else -> i++
        }
    }
}

private fun firstJsonValue(text: String): String {
    var i = 0
    while (i < text.length && text[i].isWhitespace()) i++
    val start = i
    if (i >= text.length) return text
    fun skipString() {
        val q = text[i++]
        var escaped = false
        while (i < text.length) {
            val c = text[i++]
            if (escaped) { escaped = false; continue }
            if (c == '\\') { escaped = true; continue }
            if (c == q) return
        }
    }
    when (text[i]) {
        '{', '[' -> {
            val stack = ArrayDeque<Char>()
            var inString = false
            var quote = '"'
            var escaped = false
            while (i < text.length) {
                val c = text[i++]
                if (inString) {
                    if (escaped) { escaped = false; continue }
                    if (c == '\\') { escaped = true; continue }
                    if (c == quote) inString = false
                    continue
                }
                when (c) {
                    '"', '\'' -> { inString = true; quote = c }
                    '{', '[' -> stack.addLast(c)
                    '}' -> { if (stack.isNotEmpty()) stack.removeLast(); if (stack.isEmpty()) return text.substring(start, i) }
                    ']' -> { if (stack.isNotEmpty()) stack.removeLast(); if (stack.isEmpty()) return text.substring(start, i) }
                }
            }
            return text.substring(start, i)
        }
        '"', '\'' -> {
            skipString()
            return text.substring(start, i)
        }
        else -> {
            while (i < text.length && !text[i].isWhitespace() && text[i] != ',' && text[i] != '}' && text[i] != ']') i++
            return text.substring(start, i)
        }
    }
}

private fun normalizeLenientJson(text: String): String {
    val out = StringBuilder(text.length)
    var i = 0
    var inString = false
    var quote = '"'
    var escaped = false
    while (i < text.length) {
        val c = text[i]
        if (inString) {
            if (escaped) {
                out.append(c)
                escaped = false
                i++
            } else if (c == '\\') {
                out.append(c)
                escaped = true
                i++
            } else if (c == quote) {
                out.append('"')
                inString = false
                i++
            } else if (quote == '\'' && c == '"') {
                out.append("\\\"")
                i++
            } else {
                out.append(c)
                i++
            }
        } else {
            if (c == '"') {
                inString = true
                quote = '"'
                out.append(c)
                i++
            } else if (c == '\'') {
                inString = true
                quote = '\''
                out.append('"')
                i++
            } else if (c == '/' && i + 1 < text.length && text[i + 1] == '/') {
                i += 2
                while (i < text.length && text[i] != '\n' && text[i] != '\r') i++
            } else if (c == '/' && i + 1 < text.length && text[i + 1] == '*') {
                i += 2
                while (i + 1 < text.length && !(text[i] == '*' && text[i + 1] == '/')) i++
                if (i + 1 < text.length) i += 2
            } else {
                out.append(c)
                i++
            }
        }
    }
    return out.toString()
}

private fun JsonElement.toPlainValue(strict: Boolean): Any? = when (this) {
    is JsonNull -> null
    is JsonObject -> LinkedHashMap<String, Any?>(size).also { map ->
        for ((key, value) in this) map[key] = value.toPlainValue(strict)
    }
    is JsonArray -> map { it.toPlainValue(strict) }
    is JsonPrimitive -> when {
        isString -> content
        this is JsonNull -> null
        booleanOrNull != null -> booleanOrNull
        content == "null" -> null
        else -> {
            val number = content.toDoubleOrNull()
            when {
                number != null -> {
                    if (!number.isFinite()) {
                        if (strict) throw IllegalArgumentException("Non-finite number: $content")
                        content
                    } else {
                        number
                    }
                }
                strict -> throw IllegalArgumentException("Not a number: $content")
                else -> content
            }
        }
    }
}

fun encodeJsonString(value: String): String = buildString {
    append('"')
    for (c in value) {
        when (c) {
            '"' -> append("\\\"")
            '\\' -> append("\\\\")
            '/' -> append("\\/")
            '\b' -> append("\\b")
            '\u000C' -> append("\\f")
            '\n' -> append("\\n")
            '\r' -> append("\\r")
            '\t' -> append("\\t")
            else -> if (c < ' ') append(hex4(c.code)) else append(c)
        }
    }
    append('"')
}

private fun hex4(code: Int): String {
    val h = "0123456789abcdef"
    return "\\u${h[(code shr 12) and 0xF]}${h[(code shr 8) and 0xF]}${h[(code shr 4) and 0xF]}${h[code and 0xF]}"
}

private const val MAX_JSON_NESTING = 64

private val STRICT_JSON = Json

private val LENIENT_JSON = Json {
    isLenient = true
    allowSpecialFloatingPointValues = true
}
