package com.jetsetslow.omniterm

import androidx.compose.ui.text.input.TextFieldValue
import com.jetsetslow.omniterm.ui.CodeLanguage
import com.jetsetslow.omniterm.ui.CodeHighlightTransformation
import com.jetsetslow.omniterm.ui.HIGHLIGHT_MAX_CHARS_CAP
import com.jetsetslow.omniterm.ui.HiKind
import com.jetsetslow.omniterm.ui.HighlightPalette
import com.jetsetslow.omniterm.ui.clampHighlightLimit
import com.jetsetslow.omniterm.ui.CodeFindKey
import com.jetsetslow.omniterm.ui.CodeFindResult
import com.jetsetslow.omniterm.ui.acceptCodeFindResult
import com.jetsetslow.omniterm.ui.codeFindPublication
import com.jetsetslow.omniterm.ui.computeCodeFindMatches
import com.jetsetslow.omniterm.ui.computeCodeReplaceAll
import com.jetsetslow.omniterm.ui.findMatches
import com.jetsetslow.omniterm.ui.goToLine
import com.jetsetslow.omniterm.ui.highlightAll
import com.jetsetslow.omniterm.ui.highlightLine
import com.jetsetslow.omniterm.ui.languageForFileName
import com.jetsetslow.omniterm.ui.largeEditorWindowEnd
import com.jetsetslow.omniterm.ui.spliceCodeReplacement
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure-logic tests for the shared CodeEditor's find and go-to-line helpers. */
class CodeEditorTest {

    @Test
    fun findMatchesPlainCaseInsensitive() {
        val m = findMatches("Foo foo FOO", "foo", caseSensitive = false, useRegex = false)
        assertEquals(listOf(0 to 3, 4 to 7, 8 to 11), m)
    }

    @Test
    fun findMatchesPlainCaseSensitive() {
        val m = findMatches("Foo foo FOO", "foo", caseSensitive = true, useRegex = false)
        assertEquals(listOf(4 to 7), m)
    }

    @Test
    fun findMatchesEmptyQueryReturnsNothing() {
        assertEquals(emptyList<Pair<Int, Int>>(), findMatches("abc", "", false, false))
    }

    @Test
    fun findMatchesRegex() {
        val m = findMatches("a1 b22 c333", "\\d+", caseSensitive = true, useRegex = true)
        assertEquals(listOf(1 to 2, 4 to 6, 8 to 11), m)
    }

    @Test
    fun goToLineMovesCursorToLineStart() {
        val text = "line1\nline2\nline3"
        val r = goToLine(TextFieldValue(text), text, 3)
        assertEquals(12, r.selection.start) // start of "line3"
    }

    @Test
    fun goToLineClampsBeyondEnd() {
        val text = "a\nb"
        val r = goToLine(TextFieldValue(text), text, 99)
        assertEquals(2, r.selection.start) // start of last line "b"
    }

    @Test
    fun goToLineClampsBelowOne() {
        val text = "a\nb"
        val r = goToLine(TextFieldValue(text), text, 0)
        assertEquals(0, r.selection.start)
    }

    @Test
    fun languageByExtension() {
        assertEquals(CodeLanguage.YAML, languageForFileName("docker-compose.yml"))
        assertEquals(CodeLanguage.YAML, languageForFileName("/etc/app/config.yaml"))
        assertEquals(CodeLanguage.SHELL, languageForFileName("deploy.sh"))
        assertEquals(CodeLanguage.SHELL, languageForFileName("Dockerfile"))
        assertEquals(CodeLanguage.NONE, languageForFileName("notes.txt"))
    }

    @Test
    fun yamlHighlightColoursKeyAndComment() {
        // "image: nginx  # web" → a key token (image) and a comment token (# web) exist.
        val tokens = highlightAll("image: nginx  # web", CodeLanguage.YAML)
        assertTrue("expected a key token starting at 0", tokens.any { it.start == 0 && it.end == 5 })
        assertTrue("expected a comment token", tokens.any { it.start == 14 })
    }

    @Test
    fun noneLanguageProducesNoTokens() {
        assertEquals(emptyList<Any>(), highlightAll("image: nginx", CodeLanguage.NONE))
    }

    @Test
    fun yamlHighlightHandlesCommentsQuotesUrlsAnchorsUnicodeAndMalformedLines() {
        val text = """
            # leading comment
            services:
              web:
                image: "registry.example/a:b#fragment" # real comment
                environment: { FLAG: true, COUNT: 12.5 }
                command: 'unterminated café-東京-🙂
                labels:
                  - "url=https://example.test/a#fragment"
                <<: *defaults
        """.trimIndent()
        val tokens = highlightAll(text, CodeLanguage.YAML)

        assertTrue(tokens.all { it.start >= 0 && it.end in (it.start + 1)..text.length })
        assertTrue(tokens.any { it.kind == HiKind.COMMENT && text.substring(it.start, it.end) == "# leading comment" })
        assertTrue(tokens.any { it.kind == HiKind.COMMENT && text.substring(it.start, it.end) == "# real comment" })
        assertTrue(tokens.any { it.kind == HiKind.STRING && text.substring(it.start, it.end).contains("a:b#fragment") })
        assertTrue(tokens.any { it.kind == HiKind.KEYWORD && text.substring(it.start, it.end) == "true" })
        assertTrue(tokens.any { it.kind == HiKind.NUMBER && text.substring(it.start, it.end) == "12.5" })
    }

    @Test
    fun shellHighlightHandlesEscapesFragmentsUnicodeAndUnterminatedQuotes() {
        val line = "if [ \"\$URL\" ]; then echo \"a\\\"#b\" foo#bar # comment Δ; fi; echo 'unterminated 🙂"
        val tokens = highlightLine(line, 17, CodeLanguage.SHELL)
        assertTrue(tokens.all { it.start >= 17 && it.end <= line.length + 17 })
        assertTrue(tokens.any { it.kind == HiKind.KEYWORD && line.substring(it.start - 17, it.end - 17) == "if" })
        assertTrue(tokens.any { it.kind == HiKind.KEYWORD && line.substring(it.start - 17, it.end - 17) == "then" })
        assertTrue(tokens.any { it.kind == HiKind.COMMENT && line.substring(it.start - 17, it.end - 17).startsWith("# comment") })
        assertTrue(tokens.none { it.kind == HiKind.COMMENT && line.substring(it.start - 17, it.end - 17).startsWith("#bar") })
    }

    @Test
    fun largeHighlightAndSafetyCutoffRespectExactBoundaries() {
        val line = "  service-0001: { image: 'nginx:latest', replicas: 12 } # comment\n"
        val large = buildString {
            while (length + line.length <= HIGHLIGHT_MAX_CHARS_CAP) append(line)
            append("x".repeat(HIGHLIGHT_MAX_CHARS_CAP - length))
        }
        assertEquals(HIGHLIGHT_MAX_CHARS_CAP, large.length)
        val tokens = highlightAll(large, CodeLanguage.YAML)
        assertTrue(tokens.isNotEmpty())
        assertTrue(tokens.all { it.end <= large.length })

        val palette = HighlightPalette(Color.Gray, Color.Green, Color.Yellow, Color.Cyan, Color.Magenta)
        val transformation = CodeHighlightTransformation(CodeLanguage.YAML, palette, HIGHLIGHT_MAX_CHARS_CAP)
        val atLimit = transformation.filter(AnnotatedString(large)).text
        val overLimit = transformation.filter(AnnotatedString(large + "x")).text
        assertTrue(atLimit.spanStyles.isNotEmpty())
        assertTrue(overLimit.spanStyles.isEmpty())
        assertEquals(large + "x", overLimit.text)
    }

    @Test
    fun highlightLimitClampsEveryExtreme() {
        assertEquals(0, clampHighlightLimit(Int.MIN_VALUE))
        assertEquals(0, clampHighlightLimit(-1))
        assertEquals(0, clampHighlightLimit(0))
        assertEquals(42, clampHighlightLimit(42))
        assertEquals(HIGHLIGHT_MAX_CHARS_CAP, clampHighlightLimit(Int.MAX_VALUE))
    }

    // The async find behind the editor's find bar: bounded, generation-tagged, off Main.
    // runBlocking with real time on purpose — runTest's virtual clock must not wrap the real
    // Dispatchers.Default work (see AGENTS.md, "Keep tests platform-safe").

    @Test
    fun computeFindMatchesReturnsMatchesForItsGeneration() = runBlocking {
        val result = computeCodeFindMatches(
            generation = 3,
            text = "Foo foo FOO",
            query = "foo",
            caseSensitive = false,
            useRegex = false,
        )
        assertEquals(CodeFindResult(3, listOf(0 to 3, 4 to 7, 8 to 11), invalid = false), result)
        assertTrue(acceptCodeFindResult(latestGeneration = 3, result))
    }

    @Test
    fun computeFindMatchesReportsAnInvalidPatternInsteadOfThrowing() = runBlocking {
        val result = computeCodeFindMatches(
            generation = 1,
            text = "abc",
            query = "[",
            caseSensitive = true,
            useRegex = true,
        )
        assertEquals(CodeFindResult(1, emptyList(), invalid = true), result)
    }

    @Test
    fun computeFindMatchesEmptyQueryIsEmptyNotTimeout() = runBlocking {
        val result = computeCodeFindMatches(
            generation = 2,
            text = "abc",
            query = "",
            caseSensitive = false,
            useRegex = true,
        )
        assertEquals(CodeFindResult(2, emptyList(), invalid = false), result)
    }

    @Test
    fun staleGenerationResultsAreDiscarded() {
        val stale = CodeFindResult(generation = 1, matches = listOf(0 to 1), invalid = false)
        assertTrue(!acceptCodeFindResult(latestGeneration = 2, stale))
        assertTrue(acceptCodeFindResult(latestGeneration = 1, stale))
        assertTrue(!acceptCodeFindResult(latestGeneration = 1, result = null))
    }

    @Test
    fun catastrophicPatternIsBoundedByTimeoutAndDiscarded() = runBlocking {
        // A nested-quantifier pattern against a long run of a's ending in b backtracks
        // exponentially. The compute must come back (null: discarded) inside a generous
        // real-time bound, not run to completion — and its late answer must not be publishable
        // for a newer generation. Triple-nested here because the desktop JVM optimises plain
        // (a+)+$ away (measured: instant at any length); Android's ICU regex does not, which
        // is the device risk this bound exists for. ~7s of work on this host at n=26 against
        // a 250ms bound, so the timeout discard is what returns, on any realistic machine.
        val started = System.nanoTime()
        val result = computeCodeFindMatches(
            generation = 1,
            text = "a".repeat(26) + "b",
            query = "((a+)+)+$",
            caseSensitive = true,
            useRegex = true,
            timeoutMs = 250,
        )
        val elapsedMs = (System.nanoTime() - started) / 1_000_000
        assertNull("catastrophic pattern must time out, not complete", result)
        assertTrue("bounded by the timeout, took ${elapsedMs}ms", elapsedMs < 10_000)
        assertTrue(!acceptCodeFindResult(latestGeneration = 2, result))
    }

    // Stale-replace: matches computed from older text must never splice into new text.
    @Test
    fun replaceAfterEditInsideDebounceWindowDoesNotSpliceStaleSpan() {
        val oldText = "foo bar foo"
        val matches = findMatches(oldText, "foo", caseSensitive = false, useRegex = false)
        val computedKey = CodeFindKey(oldText, "foo", caseSensitive = false, useRegex = false)
        // The user edits (or retypes the query) while the recompute is debounced: the key
        // no longer matches, so the splice is refused instead of landing at stale offsets.
        val editedText = "xfoo bar foo"
        assertNull(
            spliceCodeReplacement(
                editedText, computedKey,
                CodeFindKey(editedText, "foo", caseSensitive = false, useRegex = false),
                matches, index = 0, replacement = "baz",
            ),
        )
        assertNull(
            spliceCodeReplacement(
                oldText, computedKey,
                CodeFindKey(oldText, "bar", caseSensitive = false, useRegex = false),
                matches, index = 0, replacement = "baz",
            ),
        )
        // Unchanged text+query: the splice lands exactly on the match.
        assertEquals(
            "baz bar foo",
            spliceCodeReplacement(
                oldText, computedKey,
                CodeFindKey(oldText, "foo", caseSensitive = false, useRegex = false),
                matches, index = 0, replacement = "baz",
            ),
        )
        assertNull(
            spliceCodeReplacement(
                oldText, computedKey,
                CodeFindKey(oldText, "foo", caseSensitive = false, useRegex = false),
                matches, index = 9, replacement = "baz",
            ),
        )
    }

    @Test
    fun timedOutFindClearsMatchesInsteadOfKeepingThePreviousQuerys() {
        val key = CodeFindKey("abc abc", "abc", caseSensitive = true, useRegex = false)
        val publication = codeFindPublication(
            generation = 2, latestGeneration = 2, result = null, key = key,
        )
        assertEquals(emptyList<Pair<Int, Int>>(), publication?.matches)
        assertEquals(key, publication?.key)
        assertEquals(true, publication?.timedOut)
        // A superseded generation publishes nothing at all.
        assertNull(codeFindPublication(generation = 1, latestGeneration = 2, result = null, key = key))
        assertNull(
            codeFindPublication(
                generation = 1, latestGeneration = 2,
                result = CodeFindResult(1, listOf(0 to 3), invalid = false), key = key,
            ),
        )
    }

    // The dedicated-worker bound: repeated catastrophic patterns return promptly (the
    // expendable worker thread is abandoned/gated, the shared Default pool is not), and
    // a normal find still completes once the stuck computation ends.
    @Test
    fun repeatedCatastrophicFindsLeaveTheSharedPoolUsable() = runBlocking {
        val text = "a".repeat(24) + "b"
        val started = System.nanoTime()
        val results = (1..6).map { generation ->
            async {
                computeCodeFindMatches(
                    generation = generation, text = text, query = "((a+)+)+$",
                    caseSensitive = true, useRegex = true, timeoutMs = 120,
                )
            }
        }.awaitAll()
        val elapsedMs = (System.nanoTime() - started) / 1_000_000
        assertTrue("six catastrophic finds bounded, took ${elapsedMs}ms", elapsedMs < 15_000)
        assertTrue("every catastrophic attempt is null (timeout/skip): $results", results.all { it == null })
        // The shared pool PIN verify and friends rely on still answers at once.
        val poolAnswer = withTimeout(5_000) {
            kotlinx.coroutines.withContext(Dispatchers.Default) { 42 }
        }
        assertEquals(42, poolAnswer)
    }

    @Test
    fun normalFindCompletesAfterACatastrophicAttempt() = runBlocking {
        val text = "a".repeat(24) + "b"
        computeCodeFindMatches(
            generation = 1, text = text, query = "((a+)+)+$",
            caseSensitive = true, useRegex = true, timeoutMs = 120,
        )
        // Poll: while the abandoned computation still holds the worker, normal finds are
        // skipped (null); once it ends, the next normal find completes with its matches.
        val deadline = System.nanoTime() + 30_000L * 1_000_000
        var result: CodeFindResult? = null
        while (System.nanoTime() < deadline && result == null) {
            result = computeCodeFindMatches(
                generation = 2, text = "Foo foo FOO", query = "foo",
                caseSensitive = false, useRegex = false, timeoutMs = 2_000,
            )
        }
        assertEquals(
            CodeFindResult(2, listOf(0 to 3, 4 to 7, 8 to 11), invalid = false),
            result,
        )
    }

    @Test
    fun replaceAllCatastrophicPatternTimesOutWithoutHanging() = runBlocking {
        val started = System.nanoTime()
        val replaced = computeCodeReplaceAll(
            text = "a".repeat(24) + "b", query = "((a+)+)+$", replacement = "x",
            caseSensitive = true, useRegex = true, timeoutMs = 200,
        )
        val elapsedMs = (System.nanoTime() - started) / 1_000_000
        assertNull("a timed-out replace-all splices nothing", replaced)
        assertTrue("bounded by the timeout, took ${elapsedMs}ms", elapsedMs < 10_000)
    }

    @Test
    fun replaceAllNormalPatternsReplace() = runBlocking {
        assertEquals(
            "baz bar baz",
            computeCodeReplaceAll("foo bar foo", "foo", "baz", caseSensitive = false, useRegex = false),
        )
        assertEquals(
            "a# b# c#",
            computeCodeReplaceAll("a1 b22 c333", "\\d+", "#", caseSensitive = true, useRegex = true),
        )
    }

    @Test
    fun largeEditorWindowsAreBoundedAndCoverTailWithoutTruncation() {
        val text = "x".repeat(100_000)
        assertEquals(4_096, largeEditorWindowEnd(text, 0))
        assertEquals(36_096, largeEditorWindowEnd(text, 32_000))
        assertEquals(100_000, largeEditorWindowEnd(text, 96_000))
        assertEquals(100_000, largeEditorWindowEnd(text, Int.MAX_VALUE))
        assertEquals(4_096, largeEditorWindowEnd(text, Int.MIN_VALUE))
    }
}
