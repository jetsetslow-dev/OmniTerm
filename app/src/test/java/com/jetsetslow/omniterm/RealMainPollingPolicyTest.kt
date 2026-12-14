package com.jetsetslow.omniterm

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Tests read ViewModel state on the main dispatcher, through [waitWhileOnMain].
 *
 * A loop that polls it from the test's own thread can land between two writes the ViewModel makes
 * together. Such a test passes almost every time and fails now and then: one failed in a release
 * build after passing on its pull request. Chance cannot be relied on to catch that, so this
 * catches the pattern instead.
 */
class RealMainPollingPolicyTest {
    @Test
    fun viewModelStateIsNotPolledFromTheTestThread() {
        val root = listOf(File("src/test"), File("app/src/test")).first { it.isDirectory }
        val offenders = root.walkTopDown().filter { it.extension == "kt" }.flatMap { file ->
            file.readLines().withIndex()
                .filter { (_, line) -> VIEW_MODEL_POLL.containsMatchIn(line) }
                .map { (index, line) -> "${file.relativeTo(root)}:${index + 1}: ${line.trim()}" }
        }.toList()
        assertTrue(
            "Wait on ViewModel state with waitWhileOnMain, not a loop on the test thread:\n" +
                offenders.joinToString("\n"),
            offenders.isEmpty(),
        )
    }

    /**
     * A test that installs its own Main clears its ViewModels through
     * [clearViewModelsAndAwaitTerminalJobs]. Clearing the store directly cancels their work without
     * waiting for it, so `resetMain()` right after races the last dispatch back to Main: four tests
     * did that and one failed a full local run while passing every run on its own.
     */
    @Test
    fun aTestThatSetsMainWaitsForItsViewModelsBeforeResettingIt() {
        val root = listOf(File("src/test"), File("app/src/test")).first { it.isDirectory }
        val offenders = root.walkTopDown()
            .filter { it.extension == "kt" && it.name !in SHARED_TEARDOWN_AND_ITS_TEST }
            .filter { file -> file.readText().contains("Dispatchers.setMain(") }
            .flatMap { file ->
                file.readLines().withIndex()
                    .filter { (_, line) -> STORE_CLEAR.containsMatchIn(line) }
                    .map { (index, line) -> "${file.relativeTo(root)}:${index + 1}: ${line.trim()}" }
            }.toList()
        assertTrue(
            "Clear ViewModels with clearViewModelsAndAwaitTerminalJobs before resetMain:\n" +
                offenders.joinToString("\n"),
            offenders.isEmpty(),
        )
    }

    /**
     * Every unit test shares one process and one database. A ViewModel a test never clears keeps
     * probing the hosts the later tests add and writes over them: two left by a cold-start test
     * wrote unknown health over another test's host (PR #205). [failOnViewModelsLeftByEarlierTests]
     * catches a leftover at run time; this catches the two ways tests made them.
     */
    @Test
    fun everyViewModelAndMainActivityATestMakesIsCleared() {
        val root = listOf(File("src/test"), File("app/src/test")).first { it.isDirectory }
        val sources = root.walkTopDown().filter { it.extension == "kt" && it.name != "RealMainPollingPolicyTest.kt" }.toList()
        val activities = sources.filter { it.name !in MAIN_ACTIVITY_OWNERS && it.readText().contains(BUILD_MAIN_ACTIVITY) }
        assertTrue(
            "Start MainActivity through MainActivityRule, which destroys it:\n" + activities.joinToString("\n") { it.relativeTo(root).path },
            activities.isEmpty(),
        )
        val uncleared = sources.filter { file ->
            val text = file.readText()
            CONSTRUCTS_VIEW_MODEL.containsMatchIn(text) && CLEARS_VIEW_MODELS.none { text.contains(it) }
        }
        assertTrue(
            "Clear every AppViewModel a test makes (clearViewModelsAndAwaitTerminalJobs, or a store it clears):\n" +
                uncleared.joinToString("\n") { it.relativeTo(root).path },
            uncleared.isEmpty(),
        )
    }

    private companion object {
        val BUILD_MAIN_ACTIVITY = "buildActivity(MainActivity"

        val CONSTRUCTS_VIEW_MODEL = Regex("""\bAppViewModel\(""")

        /** The shared teardown, or a ViewModelStore the test clears (`store`/`Store` + this). */
        val CLEARS_VIEW_MODELS = listOf("clearViewModelsAndAwaitTerminalJobs(", "tore.clear()")

        /** The two that start MainActivity and destroy it again (the harness closes its scenario). */
        val MAIN_ACTIVITY_OWNERS = setOf("MainActivityRule.kt", "MainActivityHarness.kt")

        /** A loop whose condition reads a ViewModel: `model`, `viewModel`, `vm` and the like. */
        val VIEW_MODEL_POLL = Regex("""\bwhile\s*\(.*\b(\w*[mM]odel|vm)\.""")

        val STORE_CLEAR = Regex("""\b\w*[sS]tore\.clear\(\)""")

        /** The teardown itself, and the test that proves it waits (its fallback clears directly). */
        val SHARED_TEARDOWN_AND_ITS_TEST = setOf("RealMainViewModelCleanup.kt", "TerminalLeavePersistenceRobolectricTest.kt")
    }
}
