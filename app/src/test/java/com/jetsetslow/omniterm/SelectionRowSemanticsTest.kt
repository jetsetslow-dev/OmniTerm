package com.jetsetslow.omniterm

import com.google.common.truth.Truth.assertWithMessage
import java.io.File
import org.junit.Test

/**
 * A selection row must be one control, not two.
 *
 * The row carries `selectable`/`toggleable` and its state; the inner checkbox or radio button
 * is decorative (`onCheckedChange`/`onClick = null`) and must be cleared of semantics
 * (`clearAndSetSemantics {}`), or a screen reader stops on it as a second, dead or
 * double-toggling control. [CheckboxRow], the key-install, stream-connect and MCP rows
 * shipped that way; the correct pattern already existed in `HostPickerRow`.
 *
 * A source scan, like [IconButtonLabelsTest]: the defect is a pattern, and a per-screen
 * semantics test only covers the screens someone remembered to write.
 */
class SelectionRowSemanticsTest {
    private val toggleCall = Regex("""\b(RadioButton|Checkbox)\s*\(""")

    @Test
    fun decorativeInnerTogglesAreClearedOfSemantics() {
        val sources = mainSources()
        val offenders = sources.walkTopDown().filter { it.extension == "kt" }.flatMap { file ->
            val source = file.readText()
            toggleCall.findAll(source).mapNotNull { match ->
                val call = callText(source, match.range.last) ?: return@mapNotNull null
                val decorative = "onClick = null" in call || "onCheckedChange = null" in call
                if (!decorative || "clearAndSetSemantics" in call) {
                    null
                } else {
                    val line = source.substring(0, match.range.first).count { it == '\n' } + 1
                    "${file.relativeTo(sources)}:$line"
                }
            }.toList()
        }.toList()

        assertWithMessage(
            "These decorative inner toggles still announce their own stop. Clear them with " +
                "Modifier.clearAndSetSemantics {} and let the row carry selectable/toggleable:\n  " +
                offenders.joinToString("\n  "),
        ).that(offenders).isEmpty()
    }

    /**
     * The sensitive-action dialogs cap and scroll their question text (font scale 2 must not
     * push the PIN field or buttons off a small screen). Device proof belongs to the device
     * leg; this pins the source pattern so it is not quietly dropped.
     */
    @Test
    fun sensitiveActionDialogQuestionsAreCappedAndScrollable() {
        val appUi = File(mainSources(), "com/jetsetslow/omniterm/ui/AppUi.kt").readText()
        val capped = "heightIn(max = 360.dp).verticalScrollWithIndicators(rememberScrollState())"
        fun region(from: String, until: String): String {
            val start = appUi.indexOf(from)
            val end = appUi.indexOf(until, start)
            assertWithMessage("region $from..$until not found in AppUi.kt").that(start >= 0 && end > start).isTrue()
            return appUi.substring(start, end)
        }

        val appLock = region("fun AppLockAuthDialog", "fun SensitiveActionDialog")
        val sensitive = region("internal fun SensitiveActionDialog", "fun MainAppScreen")
        assertWithMessage("AppLockAuthDialog's question column must be capped and scrollable")
            .that(appLock.contains(capped)).isTrue()
        assertWithMessage("SensitiveActionDialog's question column must be capped and scrollable")
            .that(sensitive.contains(capped)).isTrue()
    }

    private fun mainSources(): File = generateSequence(File("").absoluteFile) { it.parentFile }
        .map { File(it, "app/src/main/java").takeIf(File::isDirectory) ?: File(it, "src/main/java") }
        .first { it.isDirectory }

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
}
