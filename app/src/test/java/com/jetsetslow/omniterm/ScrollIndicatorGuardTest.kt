package com.jetsetslow.omniterm

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Every list and every popup that scrolls shows that more lies above or below
 * (`verticalScrollWithIndicators`, `OverflowLazyColumn`, `OverflowLazyVerticalGrid`,
 * `OverflowDropdownMenu`), and every sideways scroller shows that more lies left or right
 * (`horizontalScrollWithIndicators`, `OverflowLazyRow`, `OverflowLazyHorizontalGrid`). The
 * helpers existed, but 17 places, most of them popups (Install key, Attach tmux, the SNMP and
 * Proxmox forms, Fleet's schedule and push dialogs), scrolled without them, so a long form or
 * list looked complete when it was cut off.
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
        Regex("""\.horizontalScroll\("""),
        Regex("""(?<![A-Za-z])LazyColumn\s*[({]"""),
        Regex("""(?<![A-Za-z])LazyRow\s*[({]"""),
        Regex("""(?<![A-Za-z])LazyVerticalGrid\s*[({]"""),
        Regex("""(?<![A-Za-z])LazyHorizontalGrid\s*[({]"""),
        Regex("""(?<![A-Za-z])DropdownMenu\s*[({]"""),
        Regex("""(?<![A-Za-z])ExposedDropdownMenu\s*[({]"""),
    )

    /** `path:line: text` for each plain scroller in [sources]: each Kotlin file's text, comments removed. */
    internal fun plainScrollers(sources: Map<String, String>): List<String> = sources.flatMap { (file, text) ->
        plain.flatMap { pattern ->
            pattern.findAll(text).mapNotNull { match ->
                // An ExposedDropdownMenu carrying scrollOverflowIndicators on its own call is
                // the one justified plain-menu spelling (the exposed-menu API has no Overflow
                // twin); a bare DropdownMenu/ExposedDropdownMenu without it is flagged.
                val call = callText(text, match.range.last)
                if (call != null && "scrollOverflowIndicators" in call) {
                    null
                } else {
                    "$file:${text.substring(0, match.range.first).count { it == '\n' } + 1}: ${text.lines()[text.substring(0, match.range.first).count { it == '\n' }].trim()}"
                }
            }.toList()
        }
    }

    /** The call text from the `(` at [openParen] to its matching `)`, or null if unbalanced. */
    private fun callText(source: String, openParen: Int): String? {
        var depth = 0
        for (i in openParen until source.length) {
            when (source[i]) {
                '(' -> depth++
                ')' -> {
                    depth--
                    if (depth == 0) return source.substring(openParen, i + 1)
                }
            }
        }
        return null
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
            "${found.size} scrollers without indicators; use verticalScrollWithIndicators, horizontalScrollWithIndicators, OverflowLazyColumn, OverflowLazyRow, OverflowLazyVerticalGrid or OverflowLazyHorizontalGrid:\n" + found.joinToString("\n"),
            found.isEmpty(),
        )
    }

    /** The guard itself: a plain scroller of either kind, lazy lists and grids included, is caught, and the helpers are not. */
    @Test
    fun theGuardCatchesBothKinds() {
        val planted = mapOf(
            "ui/Planted.kt" to "Column(Modifier.verticalScroll(rememberScrollState())) {}\nLazyColumn { items(x) {} }\nLazyColumn(Modifier) {}\nRow(Modifier.horizontalScroll(rememberScrollState())) {}\nLazyRow { items(x) {} }\nLazyVerticalGrid(GridCells.Fixed(2)) {}\nLazyHorizontalGrid(GridCells.Fixed(2)) {}\nDropdownMenu(expanded = e, onDismissRequest = {}) {}\nExposedDropdownMenu(expanded = e, onDismissRequest = {}) {}",
            "ui/Fine.kt" to "Column(Modifier.verticalScrollWithIndicators(s)) {}\nOverflowLazyColumn(Modifier) {}\nRow(Modifier.horizontalScrollWithIndicators(s)) {}\nOverflowLazyRow(Modifier) {}\nOverflowLazyVerticalGrid(GridCells.Fixed(2)) {}\nOverflowLazyHorizontalGrid(GridCells.Fixed(2)) {}\nOverflowDropdownMenu(expanded = e, onDismissRequest = {}) {}\nExposedDropdownMenu(expanded = e, onDismissRequest = {}, modifier = Modifier.scrollOverflowIndicators({ a }, { b })) {}",
        )
        assertTrue(plainScrollers(planted).joinToString(), plainScrollers(planted).size == 9 && plainScrollers(planted).all { it.startsWith("ui/Planted.kt") })
    }
}
