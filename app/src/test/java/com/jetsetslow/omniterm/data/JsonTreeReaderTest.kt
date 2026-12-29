package com.jetsetslow.omniterm.data

import com.squareup.moshi.Moshi
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** [readJsonTree] against Moshi itself, whose tree it replaces: the same value, or refused by both. */
class JsonTreeReaderTest {
    private val strict = Moshi.Builder().build().adapter(Any::class.java)
    private val lenient = strict.lenient()

    private fun outcome(read: () -> Any?): Any? = runCatching(read).getOrElse { REFUSED }

    /** Moshi's outcome for [text], after checking that the reader's is the same. */
    private fun check(text: String, isLenient: Boolean): Any? {
        val expected = outcome { (if (isLenient) lenient else strict).fromJson(text) }
        assertEquals("lenient=$isLenient: ${text.take(200)}", expected, outcome { readJsonTree(text, isLenient) })
        return expected
    }

    @Test
    fun theSameAsMoshiOnListedTexts() {
        val texts = listOf(
            "", "   ", " \n\t ", "1 2", "{\"a\":1} trailing", "{\"a\":1} // end", "[1]]", "null", "true", "TRUE", "True", "nullx", "false1",
            // Numbers
            "0", "-0", "-42", "3.14", "1e3", "1E3", "-0.5e+2", "999999999999999999999999999999999999", "9223372036854775808",
            "01", "-01", "1.", ".5", "-", "+1", "1e", "1e+", "1d", "1f", "0x10", "0x1p3", "1e999", "-1e999", "NaN", "Infinity", "-Infinity",
            // Names that are there twice, also written in two ways
            "{\"a\":1,\"a\":2}", "{\"a\":1,\"\\u0061\":2}", "{a:1,'a':2}", "{\"a\":null,\"a\":2}", "{\"a\":{\"a\":1},\"b\":{\"a\":1}}",
            // Without quotes, single quotes, other separators
            "{a:1}", "{\"a\":hello}", "[a b]", "[a-b.c]", "'hello'", "'it\"s'", "\"it's\"", "{'a':'b'}", "{a=1;b=>2}", "{a= >1}", "{a:1,}",
            "[1,]", "[,]", "[,1]", "[1,,2]", "[;]", "[1;2]", "{,}", "{\"a\"}", "{\"a\":}", "{\"a\":,\"b\":1}", "{:1}",
            // Comments
            "// comment\n1", "// comment\r1", "/* comment */ 1", "{\"a\":1 /* } \" */}", "# x\n1", "/* open", "/", "/x", "// \"\n[1]", "1/2", "1#2",
            // Texts
            "\"line\\n\\t\\r\\b\\f\\\\\\\"\\/\\'\"", "\"\\u0041\"", "\"\\u00e9\\u00E9\"", "\"\\uD83D\\uDE00\"", "\"\\uD83D\"", "\"\\u12\"",
            "\"\\u12G4\"", "\"\\x\"", "\"\\", "\"open", "'open\"", "\"a\nb\"", "\"\\\n\"", "\"\u0001\u2028é😀\"", "\"\"", "''",
            // Not closed, closed wrongly
            "{", "[", "{\"a\":1", "[1", "[1}", "{\"a\":1]", "]", "}", ",", ":", "\u000C1", "\u00A01", "\uFEFF1",
        )
        for (isLenient in listOf(false, true)) for (text in texts) check(text, isLenient)
    }

    @Test
    fun theSameAsMoshiOnRandomTexts() {
        val random = Random(20261229)
        var read = 0
        fun check(text: String, isLenient: Boolean): Any? =
            if ("\\é" in text) REFUSED else this.check(text, isLenient) // aBackslashBeforeALetterPastAsciiKeepsIt
        repeat(60_000) {
            val text = buildString { repeat(random.nextInt(1, 14)) { append(PIECES[random.nextInt(PIECES.size)]) } }
            if (check(text, isLenient = it % 2 == 0) != REFUSED) read++
        }
        // Damaged trees: one piece put into, or cut out of, a valid text.
        repeat(20_000) {
            val valid = tree(random, 4)
            val at = random.nextInt(valid.length + 1)
            if (check(valid, isLenient = it % 2 == 0) != REFUSED) read++
            check(valid.take(at) + PIECES[random.nextInt(PIECES.size)] + valid.drop(at), isLenient = it % 2 == 0)
            check(valid.take(at) + valid.drop(at + 1), isLenient = it % 2 == 0)
        }
        assertTrue("only $read texts were read", read > 20_000)
    }

    private fun tree(random: Random, depth: Int): String = when (random.nextInt(if (depth == 0) 4 else 8)) {
        0 -> random.nextInt(-999, 999).toString()
        1 -> "\"a${random.nextInt(99)}\\n\""
        2 -> listOf("true", "false", "null")[random.nextInt(3)]
        3 -> "${random.nextInt(99)}.5e${random.nextInt(-9, 9)}"
        4, 5 -> List(random.nextInt(4)) { tree(random, depth - 1) }.joinToString(", ", "[", "]")
        else -> List(random.nextInt(4)) { "\"k$it\": " + tree(random, depth - 1) }.joinToString(",", "{", "}")
    }

    /** The one known difference: Moshi takes only the first byte of such a letter and garbles the text. */
    @Test
    fun aBackslashBeforeALetterPastAsciiKeepsIt() {
        val text = "\"a\\én\""
        assertEquals("aén", readJsonTree(text, lenient = true))
        assertTrue("Moshi reads it right now: compare it again", lenient.fromJson(text) != "aén")
        assertEquals(REFUSED, check(text, isLenient = false))
    }

    @Test
    fun theSameDepthAsMoshiWhateverComesFirst() {
        // A quote inside single quotes or a comment must not hide the depth from the limit.
        for (first in listOf("", "'\"',", "/* \" */", "// \"\n")) for (levels in listOf(100, 253, 254, 255, 256, 20_000)) {
            check("[" + first + "[".repeat(levels - 1) + "]".repeat(levels), isLenient = true)
        }
        for (levels in listOf(255, 256, 20_000)) check("[".repeat(levels) + "]".repeat(levels), isLenient = false)
        assertEquals(REFUSED, check("[".repeat(256) + "]".repeat(256), isLenient = true))
        assertTrue(check("[".repeat(255) + "]".repeat(255), isLenient = true) is List<*>)
    }

    private companion object {
        const val REFUSED = "refused"
        val PIECES = listOf(
            "{", "}", "[", "]", ":", ",", ";", "=", "=>", "\"", "'", "\\", "/", "//", "/*", "*/", "#", " ", "\n", "\r", "\t", "\u000C",
            "a", "\"a\"", "'b'", "\"b\":", "a:", "{\"a\":", "[1,", "1", "0", "-", ".", "e", "+", "1.5", "true", "null", "NaN", "\\u0061", "\\n", "é",
        )
    }
}
