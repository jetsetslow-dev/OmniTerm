package com.jetsetslow.omniterm.data

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** The reader on every platform; the app's JsonTreeReaderTest compares it with Moshi. */
class JsonTreeReaderCommonTest {
    @Test
    fun readsATree() = assertEquals(
        mapOf("a" to listOf(1.0, -2.5, null, true), "b" to mapOf("c" to "é\n/")),
        readJsonTree("{\"a\":[1,-2.5,null,true],\"b\":{\"c\":\"\\u00e9\\n\\/\"}}"),
    )

    @Test
    fun lenientTakesWhatStrictRefuses() {
        for (text in listOf("{a:'b'}", "{\"a\":\"b\"} rest", "{\"a\"=b}", "{\"a\":/* x */\"b\"}")) {
            assertEquals(mapOf("a" to "b"), readJsonTree(text, lenient = true))
            assertFailsWith<IllegalArgumentException> { readJsonTree(text) }
        }
    }

    @Test
    fun deepNestingIsRefusedNotOverflowed() {
        for (first in listOf("", "'\"',", "/*\"*/")) {
            assertFailsWith<IllegalArgumentException> { readJsonTree("[$first" + "[".repeat(100_000), lenient = true) }
        }
    }

    @Test
    fun aRefusalNeverNamesTheText() {
        for (text in listOf("{\"token\":\"hidden-value\"", "{\"token\":hidden-value}", "{\"hidden-value\":1,\"hidden-value\":2}")) {
            val problem = assertFailsWith<IllegalArgumentException> { readJsonTree(text) }
            assertEquals(false, "hidden-value" in problem.message.orEmpty())
        }
    }

    @Test
    fun writesTextsAsOrgJsonDoes() {
        val written = orgJsonText("url" to "https://a/\"\\\n\u0001\u2028", "names" to listOf("a", "b"))
        assertEquals("{\"url\":\"https:\\/\\/a\\/\\\"\\\\\\n\\u0001\u2028\",\"names\":[\"a\",\"b\"]}", written)
        assertEquals("https://a/\"\\\n\u0001\u2028", (readJsonTree(written) as Map<*, *>).orgJsonString("url"))
    }
}
