package com.jetsetslow.omniterm.data

/**
 * Reads [text] into the tree that Moshi's `Any` adapter gives (its rules, also for what [lenient]
 * allows; JsonTreeReaderTest compares the two): objects as maps in file order, arrays as lists,
 * every number as Double, and String, Boolean or null. Throws [IllegalArgumentException] for text
 * it refuses, also when that nests past [MAX_JSON_NESTING]: iOS cannot catch a stack overflow.
 *
 * [lenient] also takes comments, single quotes, names and texts without quotes, `;` for `,`, `=`
 * or `=>` for `:`, a missing array element as null, and leaves what follows the value unread. A
 * backslash before a letter past ASCII keeps the letter, which Moshi garbles.
 */
fun readJsonTree(text: String, lenient: Boolean = false): Any? = JsonTreeReader(text, lenient).read()

/** Moshi's own limit. */
const val MAX_JSON_NESTING = 255

private class JsonTreeReader(private val text: String, private val lenient: Boolean) {
    private var at = 0
    private var depth = 0

    fun read(): Any? {
        val value = value(inArray = false)
        if (!lenient && next() != null) refuse("text after the value")
        return value
    }

    private fun value(inArray: Boolean): Any? = when (next()) {
        null -> refuse("it ends early")
        '{' -> nested(::members)
        '[' -> nested(::elements)
        '"' -> quoted('"')
        '\'' -> { onlyLenient(); quoted('\'') }
        ',', ';', ']' -> { if (!inArray) refuse("a value is missing"); onlyLenient(); null }
        else -> plain()
    }

    private fun nested(read: () -> Any): Any {
        if (++depth > MAX_JSON_NESTING) refuse("it is nested too deeply")
        at++
        return read().also { depth-- }
    }

    private fun elements(): List<Any?> {
        val list = mutableListOf<Any?>()
        if (next() == ']') { at++; return list }
        do list += value(inArray = true) while (more(']'))
        return list
    }

    private fun members(): Map<String, Any?> {
        val map = linkedMapOf<String, Any?>()
        if (next() == '}') { at++; return map }
        do {
            val name = name()
            separator()
            val value = value(inArray = false)
            if (map.put(name, value) != null) refuse("a name is there twice")
        } while (more('}'))
        return map
    }

    /** Whether another element follows; [end] closes the list or object. */
    private fun more(end: Char): Boolean {
        val c = next()
        if (c == ';') onlyLenient() else if (c != ',' && c != end) refuse("a list or object is not closed")
        at++
        return c != end
    }

    private fun name(): String = when (next()) {
        '"' -> quoted('"')
        '\'' -> { onlyLenient(); quoted('\'') }
        else -> { onlyLenient(); word() }
    }

    private fun separator() {
        when (next()) {
            ':' -> at++
            '=' -> { onlyLenient(); at++; if (text.getOrNull(at) == '>') at++ }
            else -> refuse("a name has no value")
        }
    }

    /** true, false, null, a number, or a [lenient] text without quotes. */
    private fun plain(): Any? {
        val word = word()
        when (word.lowercase()) {
            "true" -> return true
            "false" -> return false
            "null" -> return null
        }
        if (NUMBER.matches(word)) {
            val number = word.toDouble()
            if (!lenient && number.isInfinite()) refuse("a number is too large")
            return number
        }
        onlyLenient()
        return word
    }

    private fun word(): String {
        val start = at
        while (at < text.length && text[at] !in WORD_ENDS) at++
        if (at == start) refuse("a value or name is missing")
        return text.substring(start, at)
    }

    private fun quoted(quote: Char): String = buildString {
        at++
        while (true) {
            when (val c = take()) {
                quote -> return@buildString
                '\\' -> append(escaped())
                else -> append(c)
            }
        }
    }

    private fun escaped(): Char = when (val c = take()) {
        'u' -> {
            var code = 0
            repeat(4) {
                val digit = HEX.indexOf(take().lowercaseChar())
                if (digit < 0) refuse("an escape is not valid")
                code = code * 16 + digit
            }
            code.toChar()
        }
        't' -> '\t'
        'b' -> '\b'
        'n' -> '\n'
        'r' -> '\r'
        'f' -> '\u000C'
        '\n', '\'', '"', '\\', '/' -> c
        else -> { onlyLenient(); c }
    }

    private fun take(): Char = if (at < text.length) text[at++] else refuse("a text is not closed")

    /** The next character past spaces and [lenient] comments, not yet taken; null at the end. */
    private fun next(): Char? {
        while (at < text.length) {
            val c = text[at]
            val comment = c == '#' || (c == '/' && text.getOrNull(at + 1).let { it == '/' || it == '*' })
            when {
                c == ' ' || c == '\n' || c == '\r' || c == '\t' -> at++
                !comment -> return c
                else -> { onlyLenient(); skipComment() }
            }
        }
        return null
    }

    private fun skipComment() {
        if (text.startsWith("/*", at)) {
            val end = text.indexOf("*/", at + 2)
            if (end < 0) refuse("a comment is not closed")
            at = end + 2
        } else {
            while (at < text.length && text[at] != '\n' && text[at] != '\r') at++
        }
    }

    private fun onlyLenient() { if (!lenient) refuse("character ${at + 1} is not expected") }

    /** Never names the text itself: it can hold a secret. */
    private fun refuse(why: String): Nothing = throw IllegalArgumentException("Not valid JSON: $why.")

    private companion object {
        const val WORD_ENDS = "{}[]:, \n\t\r\u000C/\\;#="
        const val HEX = "0123456789abcdef"
        val NUMBER = Regex("-?(0|[1-9][0-9]*)(\\.[0-9]+)?([eE][+-]?[0-9]+)?")
    }
}
