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
    private val toggleCall = Regex("""\b(RadioButton|Checkbox|Switch)\s*\(""")
    private val containerCall = Regex("""\b(Row|Column|Box)\s*\(""")
    private val clickableModifier = Regex("""\.(clickable|selectable|toggleable|combinedClickable)\s*\(""")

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
     * A clickable/selectable/toggleable row must not host a *live* inner toggle either: the row
     * and its RadioButton/Checkbox/Switch would be two stops that both flip the same state (the
     * live form the round-1 scan missed because it only looked at decorative `= null` inners).
     * Heuristic source scan: a Row/Column/Box whose call text carries a clickable-family
     * modifier may contain a toggle only when that toggle is decorative (`onClick`/
     * `onCheckedChange = null`) and cleared of semantics. A toggle in a plain row (the switch
     * is the only control, carrying its own label) is not this pattern and is not flagged.
     */
    @Test
    fun clickableRowsDoNotHostLiveInnerToggles() {
        val sources = mainSources()
        val offenders = mutableListOf<String>()
        sources.walkTopDown().filter { it.extension == "kt" }.forEach { file ->
            val source = file.readText()
            val relative = file.relativeTo(sources).path
            containerCall.findAll(source).forEach { container ->
                val call = callText(source, container.range.last) ?: return@forEach
                if (!clickableModifier.containsMatchIn(call)) return@forEach
                toggleCall.findAll(call).forEach { inner ->
                    val innerCall = callText(call, inner.range.last) ?: return@forEach
                    val handlerNull = if (inner.value.startsWith("RadioButton")) {
                        "onClick = null" in innerCall
                    } else {
                        "onCheckedChange = null" in innerCall
                    }
                    val cleared = "clearAndSetSemantics" in innerCall
                    if (!handlerNull || !cleared) {
                        val line = source.substring(0, container.range.first + inner.range.first).count { it == '\n' } + 1
                        offenders += "$relative:$line: ${inner.value.trim()} handlerNull=$handlerNull cleared=$cleared"
                    }
                }
            }
        }

        assertWithMessage(
            "Clickable rows hosting a live (or uncleared decorative) inner toggle — make the row " +
                "selectable/toggleable with its role and state, and the inner toggle decorative:\n  " +
                offenders.distinct().joinToString("\n  "),
        ).that(offenders.distinct()).isEmpty()
    }

    /**
     * Fleet's plain clickable Text actions (History, Retry failed, Share, Clear outputs, the
     * saved-targets link and the picker's All/Clear) are buttons to a screen reader, not
     * stray tappable text: each carries the Button role and its own label as the click
     * action. Scoped to FleetScreen's Text actions (other clickable rows/cards are not
     * this pattern); the defect is the missing role at the call site.
     */
    @Test
    fun fleetTextActionsCarryButtonRoleAndLabel() {
        val fleet = File(mainSources(), "com/jetsetslow/omniterm/ui/FleetScreen.kt").readText()
        val offenders = Regex("""\bText\s*\(""").findAll(fleet).mapNotNull { match ->
            val call = callText(fleet, match.range.last) ?: return@mapNotNull null
            if (".clickable" !in call) {
                null
            } else if ("Role.Button" in call && "onClickLabel" in call) {
                null
            } else {
                val line = fleet.substring(0, match.range.first).count { it == '\n' } + 1
                "ui/FleetScreen.kt:$line"
            }
        }.toList()

        assertWithMessage(
            "Fleet clickable Text actions without role = Role.Button and an onClickLabel:\n  " +
                offenders.joinToString("\n  "),
        ).that(offenders).isEmpty()
    }

    /**
     * QuickConnect's controls carry their 48dp floors explicitly (round-3 N13 residual):
     * every Button/TextButton/FilterChip in the sheet and the jump-host picker rows, not
     * just the text buttons a first pass remembered.
     */
    @Test
    fun quickConnectControlsCarry48dpFloors() {
        val shell = File(mainSources(), "com/jetsetslow/omniterm/ui/ShellScreen.kt").readText()
        val start = shell.indexOf("private fun QuickConnectSheet")
        val end = shell.indexOf("private fun ConnectingView", start)
        assertWithMessage("QuickConnectSheet region not found in ShellScreen.kt")
            .that(start >= 0 && end > start).isTrue()
        val picker = File(mainSources(), "com/jetsetslow/omniterm/ui/JumpHostPicker.kt").readText()
        val offenders = controlsWithoutFloor("ui/ShellScreen.kt", shell, start, end) +
            controlsWithoutFloor("ui/JumpHostPicker.kt", picker, 0, picker.length)
        assertWithMessage(
            "QuickConnect controls without a 48dp floor:\n  " + offenders.joinToString("\n  "),
        ).that(offenders).isEmpty()
        val components = File(mainSources(), "com/jetsetslow/omniterm/ui/OmniComponents.kt").readText()
        val pickerRow = components.substringAfter("private fun HostPickerRow(").substringBefore("HostStatusMark(")
        assertWithMessage("the jump-host picker rows carry a 48dp floor")
            .that(pickerRow).contains(".heightIn(min = 48.dp)")
    }

    /** The buttons and chips of [source] from [start] to [end] whose call names no 48dp floor. */
    private fun controlsWithoutFloor(name: String, source: String, start: Int, end: Int): List<String> {
        val region = source.substring(start, end)
        return Regex("""\b(Button|TextButton|FilterChip)\s*\(""").findAll(region).mapNotNull { match ->
            val call = callText(region, match.range.last) ?: return@mapNotNull null
            if ("minHeight = 48.dp" in call) {
                null
            } else {
                val line = source.substring(0, start + match.range.first).count { it == '\n' } + 1
                "$name:$line: ${match.value.trim()}"
            }
        }.toList()
    }

    /**
     * The sensitive-action dialogs cap and scroll their question text (font scale 2 must not
     * push the PIN field or buttons off a small screen). Device proof belongs to the device
     * leg; this pins the source pattern so it is not quietly dropped.
     */
    @Test
    fun sensitiveActionDialogQuestionsAreCappedAndScrollable() {
        val appUi = File(mainSources(), "com/jetsetslow/omniterm/ui/AppUi.kt").readText()
        val appLockScreen = File(mainSources(), "com/jetsetslow/omniterm/ui/AppLockScreen.kt").readText()
        val capped = "heightIn(max = 360.dp).verticalScrollWithIndicators(rememberScrollState())"
        fun region(source: String, from: String, until: String): String {
            val start = source.indexOf(from)
            val end = source.indexOf(until, start)
            assertWithMessage("region $from..$until not found").that(start >= 0 && end > start).isTrue()
            return source.substring(start, end)
        }

        val appLock = region(appLockScreen, "fun AppLockAuthDialog", "fun PinLockGateway")
        val sensitive = region(appUi, "internal fun SensitiveActionDialog", "fun MainAppScreen")
        assertWithMessage("AppLockAuthDialog's question column must be capped and scrollable")
            .that(appLock.contains(capped)).isTrue()
        assertWithMessage("SensitiveActionDialog's question column must be capped and scrollable")
            .that(sensitive.contains(capped)).isTrue()
        // Both branches (device credential and no-screen-lock) cap the question; the
        // no-screen-lock branch used to put it uncapped in the dialog title.
        assertWithMessage("SensitiveActionDialog must cap its question in both branches")
            .that(sensitive.split(capped).size - 1).isAtLeast(2)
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
