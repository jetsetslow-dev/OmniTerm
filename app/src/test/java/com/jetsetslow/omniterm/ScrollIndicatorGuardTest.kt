package com.jetsetslow.omniterm

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Every list and every popup that scrolls shows that more lies above or below
 * (`verticalScrollWithIndicators`, `OverflowLazyColumn`, `OverflowDropdownMenu`). The helpers
 * existed, but 17 places, most of them popups (Install key, Attach tmux, the SNMP and Proxmox
 * forms, Fleet's schedule and push dialogs), scrolled without them, so a long form or list looked
 * complete when it was cut off.
 */
class ScrollIndicatorGuardTest {

    private val root: File = generateSequence(File("").absoluteFile) { it.parentFile }
        .map { File(it, "app/src/main/java/com/jetsetslow/omniterm") }
        .firstOrNull { it.isDirectory }
        ?: error("the app's sources were not found")

    /** The helpers' own file is where the plain scrollers belong. */
    private val helpers = "ui/ScrollOverflowIndicators.kt"

    private val plain = listOf(
        Regex("""\.verticalScroll\("""),
        Regex("""(?<![A-Za-z])LazyColumn\s*[({]"""),
    )

    /** `path:line: text` for each plain scroller in [sources]: each Kotlin file's text, comments removed. */
    internal fun plainScrollers(sources: Map<String, String>): List<String> = sources.flatMap { (file, text) ->
        plain.flatMap { pattern ->
            pattern.findAll(text).map { match ->
                "$file:${text.substring(0, match.range.first).count { it == '\n' } + 1}: ${text.lines()[text.substring(0, match.range.first).count { it == '\n' }].trim()}"
            }.toList()
        }
    }

    private fun stripComments(text: String): String =
        text.replace(Regex("/\\*.*?\\*/", RegexOption.DOT_MATCHES_ALL)) { "\n".repeat(it.value.count { c -> c == '\n' }) }
            .replace(Regex("//[^\n]*"), "")

    @Test
    fun everyScrollerShowsWhatLiesBeyondIt() {
        val sources = root.walkTopDown()
            .filter { it.isFile && it.extension == "kt" && it.relativeTo(root).path != helpers }
            .associate { it.relativeTo(root).path to stripComments(it.readText()).replace(Regex("^import .*$", RegexOption.MULTILINE), "") }
        val found = plainScrollers(sources)
        assertTrue(
            "${found.size} scrollers without indicators; use verticalScrollWithIndicators or OverflowLazyColumn:\n" + found.joinToString("\n"),
            found.isEmpty(),
        )
    }

    /** The guard itself: a plain scroller of either kind is caught, and the helpers are not. */
    @Test
    fun theGuardCatchesBothKinds() {
        val planted = mapOf(
            "ui/Planted.kt" to "Column(Modifier.verticalScroll(rememberScrollState())) {}\nLazyColumn { items(x) {} }\nLazyColumn(Modifier) {}",
            "ui/Fine.kt" to "Column(Modifier.verticalScrollWithIndicators(s)) {}\nOverflowLazyColumn(Modifier) {}",
        )
        assertTrue(plainScrollers(planted).joinToString(), plainScrollers(planted).size == 3 && plainScrollers(planted).all { it.startsWith("ui/Planted.kt") })
    }
}
