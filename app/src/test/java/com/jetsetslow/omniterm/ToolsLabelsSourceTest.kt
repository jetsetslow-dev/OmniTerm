package com.jetsetslow.omniterm

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Every header the Tools screens show is a string resource, not hard-coded English
 * (button audit BT-35). A source scan, like [DraftSaveableSourceTest], because the defect
 * is the literal at each call site; the screens themselves are covered by the Robolectric
 * tests that open them.
 */
class ToolsLabelsSourceTest {

    private val main: File = generateSequence(File("").absoluteFile) { it.parentFile }
        .map { File(it, "app/src/main") }
        .firstOrNull { it.isDirectory }
        ?: error("the app's sources were not found")

    private fun source(path: String) = File(main, "java/com/jetsetslow/omniterm/$path").readText()

    private val strings: String = File(main, "res/values/strings.xml").readText()

    @Test
    fun toolsHeadersComeFromStringResources() {
        for (path in listOf("ui/ToolsScreen.kt", "ui/AlertsScreen.kt")) {
            val tools = source(path)
            assertFalse(
                "a SectionHeader title is hard-coded English",
                Regex("""SectionHeader\(\s*"""").containsMatchIn(tools),
            )
            assertFalse(
                "a SettingsCardHeader title is hard-coded English",
                Regex("""SettingsCardHeader\(\s*"""").containsMatchIn(tools),
            )
        }
    }

    /** No count shown to the user is spelled with "(s)": each is a plurals resource with a quantity. */
    @Test
    fun noCountIsSpelledWithAnSInBrackets() {
        val values = Regex("""<(?:string|item)[^>]*>([^<]*)</(?:string|item)>""").findAll(strings)
            .map { it.groupValues[1] }.toList()
        assertTrue("no string or plural values were found", values.isNotEmpty())
        val bad = values.filter { "(s)" in it }
        assertTrue("a count is spelled with (s): $bad", bad.isEmpty())
    }

    /** The same rule in the ViewModel and SFTP literals, which no string resource stood behind. */
    @Test
    fun noCountInTheViewModelOrSftpLiteralsIsSpelledWithAnSInBrackets() {
        val literal = Regex(""""([^"\\\n]|\\.)*"""")
        val bad = mutableListOf<String>()
        for (path in listOf("ui/AppViewModel.kt", "ui/SftpScreen.kt")) {
            for (line in source(path).lineSequence()) {
                for (match in literal.findAll(line)) {
                    if (Regex("""[A-Za-z]\(s\)""").containsMatchIn(match.value)) bad += match.value
                }
            }
        }
        assertTrue("a count is spelled with (s) in a literal: $bad", bad.isEmpty())
    }

    @Test
    fun theToolsHeaderStringsExist() {
        for (name in listOf(
            "tools_utilities",
            "trusted_host_keys",
            "display_behavior",
            "display_behavior_summary",
            "metrics_data_pruning",
            "metrics_data_pruning_summary",
            "terminal_settings",
            "terminal_settings_summary",
            "alert_history",
            "alert_history_summary",
            "sftp_transfer_warnings",
            "sftp_transfer_warnings_summary",
            "crash_history",
        )) {
            assertTrue("missing string $name", strings.contains("""<string name="$name">"""))
        }
    }
}
