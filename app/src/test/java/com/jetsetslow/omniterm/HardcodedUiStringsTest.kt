package com.jetsetslow.omniterm

import com.google.common.truth.Truth.assertWithMessage
import java.io.File
import org.junit.Test

/**
 * The literals still in ToolsScreen.kt are localised (U5-8): the named sites read
 * strings.xml, not hardcoded English. A source scan, because the defect is the literal.
 */
class HardcodedUiStringsTest {

    private val root: File = generateSequence(File("").absoluteFile) { it.parentFile }
        .map { File(it, "app/src/main/java/com/jetsetslow/omniterm") }
        .firstOrNull { it.isDirectory }
        ?: error("the app's sources were not found")

    private fun code(path: String): String =
        File(root, path).readText()
            .replace(Regex("/\\*.*?\\*/", RegexOption.DOT_MATCHES_ALL)) { "\n".repeat(it.value.count { c -> c == '\n' }) }
            .replace(Regex("//[^\n]*"), "")

    @Test
    fun toolsScreenCarriesNoHardcodedEnglishAtTheNamedSites() {
        val tools = code("ui/ToolsScreen.kt")
        for (literal in listOf(
            "Couldn't open share sheet.",
            "Report copied to clipboard.",
            "Crash history cleared.",
            "OmniBadge(\"Quick\"",
            "OmniBadge(\"Fleet\"",
            "\"Actions for this host\"",
        )) {
            assertWithMessage("ToolsScreen literal $literal").that(tools.contains(literal)).isFalse()
        }
        val xml = generateSequence(File("").absoluteFile) { it.parentFile }
            .map { File(it, "app/src/main/res/values/strings.xml") }
            .firstOrNull { it.isFile }
            ?.readText()
            ?: error("strings.xml was not found")
        for (name in listOf(
            "crash_share_failed", "crash_report_copied", "crash_history_cleared",
            "badge_quick", "badge_fleet", "actions_for_this_host",
        )) {
            assertWithMessage("strings.xml has $name").that(xml.contains("name=\"$name\"")).isTrue()
        }
    }
}
