package com.jetsetslow.omniterm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Every coroutine scope in the app carries [CrashGuard]'s safety net. An exception escaping a
 * `viewModelScope.launch` used to end the whole process, and AppViewModel alone had 286 of them:
 * one unexpected reply from a host took every open SSH session, tunnel and transfer with it.
 *
 * So: the view model launches only on its guarded `safeScope`, a long-lived scope comes only from
 * `CrashGuard.scope`, an activity's `lifecycleScope.launch` names a `CrashGuard.handler`, a screen
 * uses `rememberSafeCoroutineScope` and `SafeLaunchedEffect` (ui/SafeEffects.kt) instead of
 * `rememberCoroutineScope()` and `LaunchedEffect`, and `GlobalScope` / `MainScope()` are not used.
 */
class CrashGuardSourceTest {

    private val root: File = generateSequence(File("").absoluteFile) { it.parentFile }
        .map { File(it, "app/src/main/java/com/jetsetslow/omniterm") }
        .firstOrNull { it.isDirectory }
        ?: error("the app's sources were not found")

    @Test
    fun everyCoroutineScopeCarriesTheSafetyNet() {
        val found = unguarded(sourcesUnder(root))
        assertTrue("Coroutines without CrashGuard's safety net:\n" + found.joinToString("\n"), found.isEmpty())
    }

    @Test
    fun theViewModelScopeIsTheGuardedOne() {
        val viewModel = stripComments(File(root, "ui/AppViewModel.kt").readText())
        assertTrue(
            "AppViewModel's safeScope must add CrashGuard.handler to viewModelScope",
            Regex("""val safeScope = viewModelScope \+ CrashGuard\.handler\(""").containsMatchIn(viewModel),
        )
    }

    /** The check itself, on planted sources: each way back to an unguarded coroutine is caught. */
    @Test
    fun theCheckCatchesEachUnguardedForm() {
        val planted = mapOf(
            "ui/AppViewModel.kt" to "fun a() { viewModelScope.launch { work() } }",
            "ui/Other.kt" to "val s = CoroutineScope(SupervisorJob() + Dispatchers.IO)",
            "ui/Act.kt" to "fun b() { lifecycleScope.launch { work() } }",
            "ui/Global.kt" to "fun c() { GlobalScope.launch { } ; val m = MainScope() }",
            "ui/Screen.kt" to "val scope = rememberCoroutineScope()\nLaunchedEffect(key) { load() }",
        )
        assertEquals(6, unguarded(planted).size)
        val fine = mapOf(
            "ui/AppViewModel.kt" to "private val safeScope = viewModelScope + CrashGuard.handler(\"x\")\nfun a() { safeScope.launch { } }",
            "ui/Act.kt" to "fun b() { lifecycleScope.launch(CrashGuard.handler(\"Setup\", tellUser = true)) { } }",
            "ui/Ping.kt" to "class PingRun(private val scope: CoroutineScope)\n// viewModelScope.launch in a comment is fine",
            "ui/Screen.kt" to "val scope = rememberSafeCoroutineScope(\"Screen\")\nSafeLaunchedEffect(key) { load() }\nreturn@SafeLaunchedEffect",
        ).mapValues { stripComments(it.value) }
        assertEquals(emptyList<String>(), unguarded(fine))
        // A MIME type that looks like a comment's start does not hide the lines after it.
        val hidden = mapOf("ui/Pick.kt" to "picker.launch(arrayOf(\"*/*\"))\nGlobalScope.launch { }\n/* a */ val x = \"a//b\"")
            .mapValues { stripComments(it.value) }
        assertEquals(listOf("ui/Pick.kt:2: GlobalScope.launch { }"), unguarded(hidden))
    }

    private fun sourcesUnder(dir: File): Map<String, String> = dir.walkTopDown()
        .filter { it.isFile && it.extension == "kt" && it.name != "CrashGuard.kt" && it.name != "SafeEffects.kt" }
        .associate { it.relativeTo(dir).path to stripComments(it.readText()) }

    private fun unguarded(sources: Map<String, String>): List<String> = sources.flatMap { (path, text) ->
        text.lines().mapIndexedNotNull { index, line ->
            val where = "$path:${index + 1}: ${line.trim()}"
            when {
                // The single place the view model's own scope is used: wrapped by the handler.
                Regex("""\bviewModelScope\b""").containsMatchIn(line) &&
                    !line.contains("viewModelScope + CrashGuard.handler(") &&
                    !line.trimStart().startsWith("import ") -> where
                Regex("""\bCoroutineScope\(""").containsMatchIn(line) -> where
                Regex("""\blifecycleScope\.(launch|async)\b""").containsMatchIn(line) &&
                    !line.contains("CrashGuard.handler(") -> where
                Regex("""\bGlobalScope\b""").containsMatchIn(line) && !line.trimStart().startsWith("import ") -> where
                Regex("""\bMainScope\(""").containsMatchIn(line) -> where
                Regex("""\brememberCoroutineScope\(""").containsMatchIn(line) -> where
                Regex("""(?<![A-Za-z_])LaunchedEffect\(""").containsMatchIn(line) -> where
                else -> null
            }
        }
    }

    /**
     * Comments go, their line breaks stay, so a hit's line number is the file's. Strings are kept and
     * skipped over, so a wildcard MIME type in quotes or a URL's `//` is not read as a comment.
     */
    private fun stripComments(text: String): String {
        val out = StringBuilder(text.length)
        var i = 0
        fun copyQuoted(quote: Char) { // a "string" or 'c'har on one line, with its escapes
            var j = i + 1
            while (j < text.length && text[j] != quote && text[j] != '\n') j += if (text[j] == '\\') 2 else 1
            j = minOf(j + 1, text.length)
            out.append(text, i, j)
            i = j
        }
        while (i < text.length) {
            when {
                text.startsWith("\"\"\"", i) -> {
                    val end = text.indexOf("\"\"\"", i + 3).let { if (it < 0) text.length else it + 3 }
                    out.append(text, i, end)
                    i = end
                }
                text[i] == '"' || text[i] == '\'' -> copyQuoted(text[i])
                text.startsWith("//", i) -> i = text.indexOf('\n', i).let { if (it < 0) text.length else it }
                text.startsWith("/*", i) -> {
                    val end = text.indexOf("*/", i + 2).let { if (it < 0) text.length else it + 2 }
                    repeat(text.substring(i, end).count { it == '\n' }) { out.append('\n') }
                    i = end
                }
                else -> out.append(text[i++])
            }
        }
        return out.toString()
    }
}
