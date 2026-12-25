package com.jetsetslow.omniterm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * UI-17: the scroll-indicator labels were re-measured on every recomposition of every scroller,
 * and the quick-script lists were filtered, sorted and grouped on every Monitor recomposition
 * (metrics tick constantly), because none of that work sat in a `remember`. A layout cannot
 * report how often it recomputed, so this guards the source shape: each listed piece of
 * expensive derived work must sit inside a `remember` block.
 */
class RememberedDerivedWorkGuardTest {

    private val root: File = generateSequence(File("").absoluteFile) { it.parentFile }
        .map { File(it, "app/src/main/java/com/jetsetslow/omniterm") }
        .firstOrNull { it.isDirectory }
        ?: error("the app's sources were not found")

    /** For each file, the composition-time work that must be remembered. */
    private val guarded = mapOf(
        "ui/ScrollOverflowIndicators.kt" to listOf("measurer.measure"),
        "ui/MonitorScreen.kt" to listOf("quickScriptMatchesHost(it, filterMetrics)", ".groupBy { it.category.ifBlank"),
        "ui/ToolsScreen.kt" to listOf("it.availableForQuick", "it.availableForFleet", ".groupBy { it.category.ifBlank"),
    )

    @Test
    fun expensiveDerivedWorkIsRemembered() {
        val found = guarded.flatMap { (file, markers) ->
            val text = stripComments(File(root, file).readText())
            violations(text, markers).map { "$file: $it" }
        }
        assertTrue(
            "${found.size} unremembered pieces of derived work; wrap each in remember(...):\n" + found.joinToString("\n"),
            found.isEmpty(),
        )
    }

    /** The guard itself: a bare filter or measure is caught, the same work under remember is not. */
    @Test
    fun theGuardCatchesUnrememberedDerivedWork() {
        val source = """
            val visible = scripts.filter { matches(it) }
            val measured = measurer.measure(label, style)
            val grouped = remember(scripts) { scripts.groupBy { it.category } }
            val above = remember(measurer, label, style) { measurer.measure(label, style) }
        """.trimIndent()
        assertEquals(
            listOf("1: matches(it)", "2: measurer.measure"),
            violations(source, listOf("matches(it)", "measurer.measure", "it.category")),
        )
    }

    /** Each marker occurrence that is not inside a `remember(...) { … }` block, as `line: marker`. */
    internal fun violations(source: String, markers: List<String>): List<String> {
        val remembered = rememberRanges(source)
        return markers.flatMap { marker ->
            Regex(Regex.escape(marker)).findAll(source).mapNotNull { match ->
                if (remembered.any { match.range.first in it }) null
                else "${source.substring(0, match.range.first).count { it == '\n' } + 1}: $marker"
            }
        }
    }

    /** The character ranges of every `remember(...)`, through its trailing lambda when it has one. */
    private fun rememberRanges(source: String): List<IntRange> =
        Regex("""\bremember\s*\(""").findAll(source).mapNotNull { match ->
            val open = source.indexOf('(', match.range.first)
            val close = matching(source, open, '(', ')') ?: return@mapNotNull null
            var end = close
            var i = close + 1
            while (i < source.length && source[i].isWhitespace()) i++
            if (i < source.length && source[i] == '{') {
                end = matching(source, i, '{', '}') ?: return@mapNotNull null
            }
            match.range.first..end
        }.toList()

    private fun matching(source: String, open: Int, opener: Char, closer: Char): Int? {
        var depth = 0
        for (i in open until source.length) {
            when (source[i]) {
                opener -> depth++
                closer -> {
                    depth--
                    if (depth == 0) return i
                }
            }
        }
        return null
    }

    private fun stripComments(text: String): String =
        text.replace(Regex("/\\*.*?\\*/", RegexOption.DOT_MATCHES_ALL)) { "\n".repeat(it.value.count { c -> c == '\n' }) }
            .replace(Regex("//[^\n]*"), "")
}
