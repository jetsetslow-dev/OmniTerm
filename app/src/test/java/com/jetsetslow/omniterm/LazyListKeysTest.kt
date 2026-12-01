package com.jetsetslow.omniterm

import com.jetsetslow.omniterm.ui.LazyKeys
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Containers → Images crashed with "Key "docker:20efdcdbcc28" was already used": one image ID listed
 * under two tags, and the list keyed rows by ID. Every keyed lazy list now goes through
 * `uniqueItems` / `uniqueItemsIndexed` ([LazyKeys]), and this guard keeps it that way.
 */
class LazyListKeysTest {
    private val root = listOf(File("src/main/java"), File("app/src/main/java")).first { it.isDirectory }

    @Test
    fun repeatsGetTheirOwnKeyAndFirstOccurrencesKeepTheirs() {
        val keys = LazyKeys.uniqueKeys(listOf("docker:20efdcdbcc28", "docker:20efdcdbcc28", "podman:20efdcdbcc28", "docker:20efdcdbcc28", 7, 7))

        assertEquals("docker:20efdcdbcc28", keys[0])
        assertEquals("podman:20efdcdbcc28", keys[2])
        assertEquals(7, keys[4])
        assertEquals(keys.size, keys.toSet().size)
        // Keys Android can keep in a Bundle: the originals, and Strings for the repeats.
        assertTrue(keys.all { it is String || it is Int })
    }

    @Test
    fun aRepeatNeverTakesAKeyAnotherItemAlreadyHas() {
        val second = "a\u00002"
        val keys = LazyKeys.uniqueKeys(listOf("a", second, "a", "a"))

        assertEquals(listOf("a", second), keys.take(2))
        assertEquals(4, keys.toSet().size)
    }

    @Test
    fun noListPassesKeysToLazyItemsDirectly() {
        val call = Regex("""(?<![A-Za-z0-9_.])(items|itemsIndexed)\s*\(""")
        val offenders = root.walkTopDown()
            .filter { it.extension == "kt" && it.name != "UniqueLazyItems.kt" }
            .flatMap { file ->
                val text = file.readText()
                call.findAll(text).mapNotNull { match ->
                    val args = arguments(text, match.range.last)
                    if (Regex("""\bkey\s*=""").containsMatchIn(args)) {
                        "${file.name}:${text.substring(0, match.range.first).count { it == '\n' } + 1}"
                    } else {
                        null
                    }
                }
            }
            .toList()

        assertTrue(
            "Keyed lazy lists must use uniqueItems / uniqueItemsIndexed (ui/UniqueLazyItems.kt), " +
                "or a repeated key crashes the screen: $offenders",
            offenders.isEmpty(),
        )
    }

    @Test
    fun theGuardSeesAKeyedCallSpreadOverLines() {
        val text = "items(\n    images,\n    key = { it.id },\n) { img -> }"
        assertTrue(Regex("""\bkey\s*=""").containsMatchIn(arguments(text, text.indexOf('('))))
    }

    /** The text between the parenthesis at [open] and the one that closes it. */
    private fun arguments(text: String, open: Int): String {
        var depth = 0
        for (i in open until text.length) {
            when (text[i]) {
                '(' -> depth++
                ')' -> if (--depth == 0) return text.substring(open + 1, i)
            }
        }
        return text.substring(open + 1)
    }
}
