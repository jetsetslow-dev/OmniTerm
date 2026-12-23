package com.jetsetslow.omniterm

import android.app.Application
import android.os.Looper
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.ui.AppViewModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File

/**
 * Built here as MainActivity builds it: on the main thread, with the real Main dispatcher, where a
 * launch from the constructor runs inline (viewModelScope is Main.immediate). The work the
 * ViewModel runs off the main thread must still wait until construction is over, or it reaches
 * properties not yet initialised (the forwarding resume's delivery lock, the poll loop's check
 * rounds). A test that swaps Main for a plain executor cannot see this: there every launch queues.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AppViewModelStartupOrderRobolectricTest {
    @Test
    fun theBackgroundWorkStartsOnlyOnceConstructionIsOver() {
        val store = ViewModelStore()
        try {
            val model = AppViewModel(ApplicationProvider.getApplicationContext<Application>())
            store.put("startup", model)
            assertFalse("started while the constructor was still running", model.backgroundWorkStarted)
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(model.backgroundWorkStarted)
        } finally {
            store.clear()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    /**
     * A launch in the constructor runs inline on Main.immediate, so it can reach a property
     * declared further down before that property is initialised (selectedServerId's setter
     * writes logsAnsweredView through clearMonitorHostData). The host list arrives through
     * flowOn(Dispatchers.Default), so a test cannot make it arrive before the constructor's
     * launch deterministically; the source is checked instead.
     */
    @Test
    fun noConstructorLaunchBindsTheSelectedHostWithoutQueueing() {
        val root = generateSequence(File("").absoluteFile) { it.parentFile }
            .map { File(it, "app/src/main/java/com/jetsetslow/omniterm") }
            .first { it.isDirectory }
        val lines = File(root, "ui/AppViewModel.kt").readLines()
        val old = listOf(
            "    init {",
            "        safeScope.launch {",
            "            selectedServerId = 1",
            "        }",
            "    }",
        )
        val queued = old.map { if (it.contains("safeScope.launch")) "        safeScope.launch(Dispatchers.Main) {" else it }
        assertEquals("the check must catch the old form", 1, bindingLaunches(old).size)
        assertEquals("and accept the queued form", 0, bindingLaunches(queued).size)
        val offenders = bindingLaunches(lines)
        assertTrue(
            "A launch in the constructor assigns selectedServerId without Dispatchers.Main; viewModelScope is " +
                "Main.immediate, so it runs inline and can reach a property declared later:\n" +
                offenders.joinToString("\n"),
            offenders.isEmpty(),
        )
    }

    /** Each launch in an init block that assigns selectedServerId without naming Dispatchers.Main. */
    private fun bindingLaunches(lines: List<String>): List<String> =
        initBlocks(lines).flatMap { launchesWithoutMain(lines, it) }
            .filter { (_, body) -> Regex("""\bselectedServerId\s*=(?!=)""").containsMatchIn(body) }
            .map { (line, _) -> "AppViewModel.kt:${line + 1}: ${lines[line].trim()}" }

    /** The line ranges of the class's own `init { }` blocks (four-space indent, not a nested class's). */
    private fun initBlocks(lines: List<String>): List<IntRange> {
        val blocks = mutableListOf<IntRange>()
        lines.forEachIndexed { start, line ->
            if (line != "    init {") return@forEachIndexed
            var depth = 0
            var end = start
            do {
                depth += lines[end].count { it == '{' } - lines[end].count { it == '}' }
                end++
            } while (end < lines.size && depth > 0)
            blocks += start until end
        }
        return blocks
    }

    /** Each `safeScope.launch` in [range] that does not name Dispatchers.Main: its line and whole body. */
    private fun launchesWithoutMain(lines: List<String>, range: IntRange): List<Pair<Int, String>> {
        val found = mutableListOf<Pair<Int, String>>()
        var i = range.first
        while (i <= range.last) {
            val line = lines[i]
            if (!line.contains("safeScope.launch") || line.contains("Dispatchers.Main")) {
                i++
                continue
            }
            var depth = 0
            var end = i
            do {
                depth += lines[end].count { it == '{' } - lines[end].count { it == '}' }
                end++
            } while (end <= range.last && depth > 0)
            found += i to lines.subList(i, end).joinToString("\n")
            i = end
        }
        return found
    }
}
