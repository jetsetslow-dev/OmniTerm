package com.jetsetslow.omniterm

import androidx.compose.ui.text.input.TextFieldValue
import com.jetsetslow.omniterm.ui.CodeLanguage
import com.jetsetslow.omniterm.ui.CodeHighlightTransformation
import com.jetsetslow.omniterm.ui.HIGHLIGHT_MAX_CHARS_CAP
import com.jetsetslow.omniterm.ui.HiKind
import com.jetsetslow.omniterm.ui.HighlightPalette
import com.jetsetslow.omniterm.ui.clampHighlightLimit
import com.jetsetslow.omniterm.ui.CodeFindKey
import com.jetsetslow.omniterm.ui.CodeFindWorker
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
import com.jetsetslow.omniterm.ui.largeEditorWindowStartForSelection
import com.jetsetslow.omniterm.ui.spliceCodeReplacement
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.After
import org.junit.Test
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** Pure-logic tests for the shared CodeEditor's find and go-to-line helpers. */
class CodeEditorTest {
    /**
     * A timed-out catastrophic regex keeps running on its written-off thread after its test
     * returns. Wait for it here so it neither spends a later test's processor time nor holds a
     * lane's replacement budget; one that never ends fails the test that left it.
     */
    @After
    fun noWrittenOffThreadOutlivesItsTest() = runBlocking { awaitCodeLanesIdle() }

    /** Waits until neither lane has a computation still running, written off or not. */
    private suspend fun awaitCodeLanesIdle() {
        val lanes = listOf(CodeFindWorker.find, CodeFindWorker.replace)
        val deadline = System.nanoTime() + 60_000L * 1_000_000
        while (lanes.any { it.abandonedCount() != 0 || it.gate.availablePermits() != 1 } && System.nanoTime() < deadline) {
            delay(10)
        }
        lanes.forEach {
            assertEquals("written-off threads still running", 0, it.abandonedCount())
            assertEquals("lane still busy", 1, it.gate.availablePermits())
        }
    }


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
    fun highlightTransformationCachesItsLastResultByTextAndPalette() {
        val palette = HighlightPalette(Color.Gray, Color.Green, Color.Yellow, Color.Cyan, Color.Magenta)
        val otherPalette = HighlightPalette(Color.Red, Color.Green, Color.Yellow, Color.Cyan, Color.Magenta)
        val transformation = CodeHighlightTransformation(CodeLanguage.YAML, palette, 100_000)
        val input = AnnotatedString("key: value # comment\n")

        val first = transformation.filter(input)
        // Unchanged input returns the identical object: no SpanStyle ranges are rebuilt.
        // (The allocation saving itself wants a device profile; same-instance is the JVM proof.)
        assertSame(first, transformation.filter(AnnotatedString("key: value # comment\n")))
        assertSame(first, transformation.filter(input))

        val changed = transformation.filter(AnnotatedString("key: other\n"))
        assertNotSame(first, changed)
        assertSame(changed, transformation.filter(AnnotatedString("key: other\n")))

        // A different palette is a different transformation (the editor remembers it that way)
        // and colours the same text differently rather than serving the cached spans.
        val recoloured = CodeHighlightTransformation(CodeLanguage.YAML, otherPalette, 100_000)
            .filter(AnnotatedString("key: value # comment\n"))
        assertNotSame(first, recoloured)
        assertTrue(recoloured.text.spanStyles != first.text.spanStyles)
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
        // The bound is the timeout, not the regex: the call came back while its written-off
        // thread still ran. (A wait the timeout could not interrupt came back only when the
        // regex ended, which on a loaded processor passed the bound above.)
        awaitCodeLanesIdle()
        val regexEndedMs = (System.nanoTime() - started) / 1_000_000
        assertTrue(
            "returned at its timeout while the regex still ran: returned at ${elapsedMs}ms, regex ended at ${regexEndedMs}ms",
            regexEndedMs > elapsedMs + 500,
        )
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

    // The gate leak: a find cancelled while still queued behind a running task never runs
    // its callable, so the permit must come back from FutureTask.done() — exactly once —
    // or no find ever runs again. Replace-all runs on its own lane meanwhile: while the
    // queued find holds the find gate, replace-all still completes on the replace lane.
    @Test
    fun cancelledQueuedFindReleasesItsLaneGateAndReplaceAllRunsOnItsOwnLane() = runBlocking {
        // Start from a free worker/gate even if a catastrophic test ran just before.
        val idleDeadline = System.nanoTime() + 30_000L * 1_000_000
        var idle: CodeFindResult? = null
        while (System.nanoTime() < idleDeadline && idle == null) {
            idle = computeCodeFindMatches(
                generation = 99, text = "Foo foo", query = "foo",
                caseSensitive = false, useRegex = false, timeoutMs = 2_000,
            )
        }
        assertEquals(CodeFindResult(99, listOf(0 to 3, 4 to 7), invalid = false), idle)

        val occupied = CountDownLatch(1)
        val releaseLatch = CountDownLatch(1)
        CodeFindWorker.find.executor.execute {
            occupied.countDown()
            releaseLatch.await(15, TimeUnit.SECONDS)
        }
        try {
            assertTrue("latch task reached the worker", occupied.await(5, TimeUnit.SECONDS))
            val queued = async {
                computeCodeFindMatches(
                    generation = 1, text = "Foo foo", query = "foo",
                    caseSensitive = false, useRegex = false, timeoutMs = 10_000,
                )
            }
            val gateDeadline = System.nanoTime() + 5_000L * 1_000_000
            while (CodeFindWorker.find.gate.availablePermits() != 0 && System.nanoTime() < gateDeadline) {
                delay(10)
            }
            assertEquals("queued find holds the gate", 0, CodeFindWorker.find.gate.availablePermits())

            val replaceStarted = System.nanoTime()
            val replacedWhileBusy = computeCodeReplaceAll(
                "foo bar foo", "foo", "baz",
                caseSensitive = false, useRegex = false, timeoutMs = 10_000,
            )
            val replaceElapsedMs = (System.nanoTime() - replaceStarted) / 1_000_000
            assertEquals(
                "replace-all runs on its own lane while the find lane is occupied",
                "baz bar baz", replacedWhileBusy,
            )
            assertTrue("completed at once, took ${replaceElapsedMs}ms", replaceElapsedMs < 5_000)

            val cancelled = System.nanoTime()
            queued.cancel()
            try {
                queued.await()
                fail("a cancelled find must not deliver a result")
            } catch (expected: CancellationException) {
                // expected
            }
            // Cancelling ends the wait itself; it used to last until the latch task gave up.
            val cancelElapsedMs = (System.nanoTime() - cancelled) / 1_000_000
            assertTrue("a cancelled find stops waiting at once, took ${cancelElapsedMs}ms", cancelElapsedMs < 5_000)
            // Await the permit itself, not a fixed instant: on a loaded 1-CPU runner the
            // cancelling thread can be starved past the awaited child's completion, with
            // done()'s release landing just after (PR #205 repeat job: expected:<1> but
            // was:<0> at this assert). The contract is that the permit comes back.
            val permitDeadline = System.nanoTime() + 5_000L * 1_000_000
            while (CodeFindWorker.find.gate.availablePermits() != 1 && System.nanoTime() < permitDeadline) {
                delay(10)
            }
            assertEquals(
                "done() hands the permit back for a task that never ran",
                1, CodeFindWorker.find.gate.availablePermits(),
            )
        } finally {
            releaseLatch.countDown()
        }
        // The latch is gone and the gate is free: a later find completes normally.
        val result = computeCodeFindMatches(
            generation = 2, text = "Foo foo", query = "foo",
            caseSensitive = false, useRegex = false, timeoutMs = 5_000,
        )
        assertEquals(CodeFindResult(2, listOf(0 to 3, 4 to 7), invalid = false), result)
        assertEquals(1, CodeFindWorker.find.gate.availablePermits())
        assertEquals(1, CodeFindWorker.replace.gate.availablePermits())
    }

    // Regression for the PR #205 repeat-job failure (expected:<baz bar baz> but was:<null>):
    // a catastrophic replace-all abandons its lane thread, and the next normal replace-all
    // must not be refused by that abandonment. The lane replaces the written-off thread
    // (budget permitting), so the corrected replace runs at once; the poll only absorbs
    // the case where earlier tests already spent the lane's abandonment budget, in which
    // case it waits for a stuck thread to exit and free the lane — the same recovery the
    // find lane's poll above awaits, not a fixed compute deadline.
    @Test
    fun normalReplaceAllCompletesAfterACatastrophicReplaceAll() = runBlocking {
        val abandoned = computeCodeReplaceAll(
            text = "a".repeat(24) + "b", query = "((a+)+)+$", replacement = "x",
            caseSensitive = true, useRegex = true, timeoutMs = 200,
        )
        assertNull("the catastrophic replace-all is refused", abandoned)
        val deadline = System.nanoTime() + 30_000L * 1_000_000
        var result: String? = null
        while (System.nanoTime() < deadline && result == null) {
            result = computeCodeReplaceAll("foo bar foo", "foo", "baz", caseSensitive = false, useRegex = false)
        }
        assertEquals("baz bar baz", result)
    }

    // A submit racing an abandonment's executor swap+shutdown must never throw: the retry
    // on the fresh executor is the fix, and a second rejection is busy-null (the caller's
    // timeout result), with the permit handed back exactly once.
    @Test
    fun submitGatedOnAShutdownExecutorReturnsBusyNullAndReleasesThePermit() {
        val lane = CodeFindWorker.GatedWorker("omniterm-code-find-test-shutdown")
        lane.executor.shutdownNow()
        val task = lane.submitGated(Callable { "never" })
        assertNull("a second rejection is busy-null, never a throw", task)
        assertEquals(1, lane.gate.availablePermits())
        assertEquals(0, lane.abandonedCount())
    }

    // Pin the intentionally-changed lane semantics on a fresh lane (budget untouched by
    // earlier tests): abandoning a still-spinning task retires its thread and the next
    // task completes at once on the replacement thread, before the stuck task ends.
    @Test
    fun abandonedLaneRunsNextTaskOnTheReplacementThread() {
        val lane = CodeFindWorker.GatedWorker("omniterm-code-find-test-replacement")
        val release = CountDownLatch(1)
        val started = CountDownLatch(1)
        val occupier = lane.submitGated(Callable {
            started.countDown()
            while (release.count > 0) {
                try {
                    release.await()
                } catch (e: InterruptedException) {
                    // An abandonment interrupt does not end a catastrophic computation.
                }
            }
            "stuck"
        })
        assertNotNull(occupier)
        assertTrue("occupier reached the worker", started.await(5, TimeUnit.SECONDS))
        lane.abandon(occupier!!)
        val next = lane.submitGated(Callable { "replacement" })
        assertNotNull("the replacement lane admits work at once", next)
        assertEquals("replacement", next!!.get(5, TimeUnit.SECONDS))
        assertTrue(
            "the spinning occupier holds one abandonment slot",
            lane.abandonedCount() >= 1,
        )
        release.countDown()
        val deadline = System.nanoTime() + 10_000L * 1_000_000
        while (lane.abandonedCount() != 0 && System.nanoTime() < deadline) {
            Thread.sleep(5)
        }
        assertEquals("the slot is freed when the occupier exits", 0, lane.abandonedCount())
        assertEquals(1, lane.gate.availablePermits())
    }

    // Torture: a latch-occupied lane hammered by concurrent abandon/submit pairs. Latches
    // (not sleeps) choreograph the start and the occupier's release; the loop only awaits
    // the conserved end state. Nothing may throw (a RejectedExecutionException escaping
    // submitGated used to kill the find effect via CrashGuard), permits are conserved and
    // the abandonment counter never drifts negative.
    @Test
    fun concurrentAbandonAndSubmitNeverThrowAndConservePermits() {
        val lane = CodeFindWorker.GatedWorker("omniterm-code-find-test-torture")
        val release = CountDownLatch(1)
        val occupierStarted = CountDownLatch(1)
        val occupier = lane.submitGated(Callable {
            occupierStarted.countDown()
            while (release.count > 0) {
                try {
                    release.await()
                } catch (e: InterruptedException) {
                    // Still occupying the lane until released (see above).
                }
            }
            "occupier"
        })
        assertNotNull(occupier)
        assertTrue("occupier reached the worker", occupierStarted.await(5, TimeUnit.SECONDS))
        val start = CountDownLatch(1)
        val failures = ConcurrentLinkedQueue<Throwable>()
        val workers = (1..4).map { worker ->
            thread(name = "code-find-torture-$worker") {
                try {
                    start.await()
                    repeat(50) { i ->
                        val task = lane.submitGated(Callable { "w$worker-$i" })
                        lane.abandon(occupier!!)
                        if (task != null) lane.abandon(task)
                    }
                } catch (t: Throwable) {
                    failures.add(t)
                }
            }
        }
        start.countDown()
        workers.forEach { it.join(30_000) }
        assertTrue("workers finished", workers.none { it.isAlive })
        assertTrue("no submit/abandon threw: $failures", failures.isEmpty())
        release.countDown()
        val deadline = System.nanoTime() + 10_000L * 1_000_000
        while (
            (lane.gate.availablePermits() != 1 || lane.abandonedCount() != 0) &&
            System.nanoTime() < deadline
        ) {
            Thread.sleep(5)
        }
        assertTrue("no submit/abandon threw: $failures", failures.isEmpty())
        assertEquals(1, lane.gate.availablePermits())
        assertTrue("abandonment counter never drifted negative", lane.abandonedCount() >= 0)
        assertEquals(0, lane.abandonedCount())
        val done = lane.submitGated(Callable { "done" })
        assertNotNull("the lane still admits work after the torture", done)
        assertEquals("done", done!!.get(5, TimeUnit.SECONDS))
        // get() can return before the worker's run-finally releases the permit (the
        // same boundary the queued-find test polls through): await the permit itself.
        val permitDeadline = System.nanoTime() + 10_000L * 1_000_000
        while (lane.gate.availablePermits() != 1 && System.nanoTime() < permitDeadline) {
            Thread.sleep(5)
        }
        assertEquals(1, lane.gate.availablePermits())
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

    @Test
    fun largeEditorWindowFollowsASelectionOutsideTheRequestedPage() {
        // Find/go-to-line far ahead: the window moves so the selection sits mid-page.
        val ahead = largeEditorWindowStartForSelection(300_000, requestedStart = 0, selectionStart = 150_000)
        assertEquals(150_000 - 2_048, ahead)
        assertTrue(150_000 in ahead until ahead + 4_096)
        // A selection just past this page's end (typing at the end of a page) is inside the
        // moved window too — one char past 4,096.
        val typedPastEnd = largeEditorWindowStartForSelection(210_001, requestedStart = 0, selectionStart = 4_097)
        assertTrue(4_097 in typedPastEnd until typedPastEnd + 4_096)
        // Behind the requested page: mid-page again, never the clamped request.
        val behind = largeEditorWindowStartForSelection(300_000, requestedStart = 100_000, selectionStart = 99_999)
        assertTrue(99_999 in behind until behind + 4_096)
    }

    @Test
    fun largeEditorWindowKeepsTheRequestedPageWhileTheSelectionIsInsideIt() {
        assertEquals(100_000, largeEditorWindowStartForSelection(300_000, requestedStart = 100_000, selectionStart = 100_500))
        // The end of the text is visible in the last page: no move for a cursor there.
        assertEquals(5_904, largeEditorWindowStartForSelection(10_000, requestedStart = 5_904, selectionStart = 10_000))
        // Out-of-range requests and selections clamp to the text.
        assertEquals(0, largeEditorWindowStartForSelection(300_000, requestedStart = Int.MIN_VALUE, selectionStart = 0))
        assertEquals(
            300_000 - 4_096,
            largeEditorWindowStartForSelection(300_000, requestedStart = 0, selectionStart = Int.MAX_VALUE),
        )
    }
}
