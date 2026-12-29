package com.jetsetslow.omniterm.data

import com.squareup.moshi.Moshi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class JsonTreeReaderTest {
    private val moshiStrict = Moshi.Builder().build().adapter(Any::class.java)
    private val moshiLenient = Moshi.Builder().build().adapter(Any::class.java).lenient()

    private fun moshi(text: String, lenient: Boolean): Pair<Any?, String?> = runCatching {
        if (lenient) moshiLenient.fromJson(text) else moshiStrict.fromJson(text)
    }.fold({ it to null }, { null to (it::class.simpleName ?: "error") })

    private fun reader(text: String, lenient: Boolean): Pair<Any?, String?> = runCatching {
        readJsonTree(text, lenient)
    }.fold({ it to null }, { null to (it::class.simpleName ?: "error") })

    private fun assertSame(input: String, lenient: Boolean) {
        val m = moshi(input, lenient)
        val r = reader(input, lenient)
        val label = "lenient=$lenient input=${input.take(80)}"
        if (m.second != null) {
            assertTrue("$label moshi refused but reader returned ${r.first}", r.second != null)
        } else {
            assertTrue("$label moshi returned ${m.first} but reader refused ${r.second}", r.second == null)
            assertEquals("$label", m.first, r.first)
        }
    }

    @Test
    fun `matches moshi on listed cases`() {
        val inputs = listOf(
            "",
            "   ",
            " \n\t ",
            "1 2",
            "{\"a\":1} trailing",
            "{\"a\":1,\"a\":2}",
            "{a:1}",
            "{\"a\":hello}",
            "'hello'",
            "{\"a\":'hello'}",
            "// comment\n1",
            "/* comment */ 1",
            "{\"a\":1 /* x */}",
            "NaN",
            "Infinity",
            "-Infinity",
            "999999999999999999999999999999999999",
            "-42",
            "1e3",
            "1E3",
            "-0.5e+2",
            "\"line\\n\\t\\r\\\\\\\"quote\"",
            "\"\\u0041\"",
            "\"\\uD83D\\uDE00\"",
            "\"\\uD83D\"",
            "null",
            "true",
            "false",
            "0",
            "-0",
            "3.14",
            "{\"b\":2,\"a\":1,\"c\":[1,\"two\",false,null]}",
            "[1,2,3]",
            "{\"nested\":{\"x\":[{\"y\":1}]}}",
        )
        for (lenient in listOf(false, true)) {
            for (input in inputs) {
                assertSame(input, lenient)
            }
        }
    }

    @Test
    fun `deep nesting is refused before recursion`() {
        val deep = "[".repeat(5000) + "1" + "]".repeat(5000)
        for (lenient in listOf(false, true)) {
            runCatching { readJsonTree(deep, lenient) }.fold(
                { fail("lenient=$lenient should have refused deep nesting") },
                { e -> assertTrue("lenient=$lenient ${e::class}", e is IllegalArgumentException) },
            )
        }
    }
}
