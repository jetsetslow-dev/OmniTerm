package com.jetsetslow.omniterm.data

/**
 * [fields] as the text Android's `org.json.JSONObject` writes, byte for byte (`/` as `\/`, no
 * spaces): settings saved with it are compared with those in older backups. A value is a text or
 * a list of texts.
 */
fun orgJsonText(vararg fields: Pair<String, Any>): String = fields.joinToString(",", "{", "}") { (name, value) ->
    val text = if (value is List<*>) orgJsonText(value) else orgJsonQuoted(value.toString())
    orgJsonQuoted(name) + ":" + text
}

/** [texts] as the text Android's `org.json.JSONArray` writes. */
fun orgJsonText(texts: List<*>): String = texts.joinToString(",", "[", "]") { orgJsonQuoted(it.toString()) }

/** The field [name] of a tree from [readJsonTree] as `JSONObject.getString` gives it: a number as its text, null as "null". Null when it is missing. */
fun Map<*, *>.orgJsonString(name: String): String? = if (this[name] != null) text(name) else "null".takeIf { containsKey(name) }

private fun orgJsonQuoted(text: String): String = buildString {
    append('"')
    for (c in text) when (c) {
        '"', '\\', '/' -> append('\\').append(c)
        '\t' -> append("\\t")
        '\b' -> append("\\b")
        '\n' -> append("\\n")
        '\r' -> append("\\r")
        '\u000C' -> append("\\f")
        else -> if (c < ' ') append("\\u").append(c.code.toString(16).padStart(4, '0')) else append(c)
    }
    append('"')
}
