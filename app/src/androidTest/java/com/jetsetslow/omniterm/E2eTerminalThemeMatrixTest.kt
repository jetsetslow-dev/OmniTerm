package com.jetsetslow.omniterm

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Paint
import android.graphics.Typeface
import android.view.inputmethod.InputMethodManager
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onRoot
import androidx.lifecycle.ViewModelProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.jetsetslow.omniterm.data.term.TerminalEmulator
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.Screen
import com.jetsetslow.omniterm.ui.ShellSession
import com.jetsetslow.omniterm.ui.TerminalSessionManager
import com.jetsetslow.omniterm.ui.theme.OmniThemeKind
import com.jetsetslow.omniterm.ui.theme.TERMINAL_SCHEMES
import com.jetsetslow.omniterm.ui.theme.omniColorScheme
import com.jetsetslow.omniterm.ui.theme.terminalPalette
import java.io.File
import java.io.FileOutputStream
import kotlin.math.abs
import kotlin.math.roundToInt
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

/**
 * On-device pixel check of all 25 app-theme x terminal-scheme combinations: the colours the
 * terminal actually draws, not just the palette table the JVM tests audit. For each combination
 * a plain-shell session is left on the four deterministic strips (bright-black background,
 * black background, inverse default, 256-colour 8 background) plus an untouched cleared cell,
 * the root is captured, and the centre pixel of each strip is compared (within 2 per channel)
 * with the effective palette for that combination: `terminalPalette(key, kind, scheme)`, with
 * the background override falling back to raw xterm where a palette carries none.
 *
 * The regression this exists for: on a light-background palette the bright-black strip must be
 * that palette's overridden colour, never raw xterm `0xFF4D4D4D`, and explicit black must not
 * collapse into the default background. Failures are collected across all 25 combinations and
 * reported together as combo, cell, expected and actual ARGB.
 *
 * Run it with `./scripts/device-sweep.sh --suite terminal-theme-matrix` (lab host provisioned
 * by the sweep). One PNG per combination lands in the app's external files dir under
 * `theme-matrix/<app-theme>-<terminal-scheme>.png` for `adb pull`.
 */
class E2eTerminalThemeMatrixTest {
    @get:Rule val composeRule = createAndroidComposeRule<MainActivity>()

    private data class Sample(val argb: Int, val x: Int, val y: Int, val geomX: Int, val geomY: Int)

    @Test
    fun everyAppThemeAndTerminalSchemeDrawsItsPalette() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("omniterm_e2e_terminal_theme_matrix") == "yes")
        val vm = ViewModelProvider(composeRule.activity)[AppViewModel::class.java]
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val outDir = File(context.getExternalFilesDir(null), "theme-matrix").apply { mkdirs() }

        val origDark = composeRule.runOnIdle { vm.isDarkModeEnabled }
        val origAmoled = composeRule.runOnIdle { vm.isAmoledEnabled }
        val origContrast = composeRule.runOnIdle { vm.isAccessibilityEnabled }
        val origTerminalTheme = composeRule.runOnIdle { vm.terminalTheme }
        val origScreen = composeRule.runOnIdle { vm.currentScreen }
        val origSelected = composeRule.runOnIdle { vm.selectedServerId }
        val blocked = composeRule.allowE2eScreenshots(vm)
        val failures = mutableListOf<String>()
        try {
            composeRule.runOnUiThread { vm.isAppLocked = false }
            composeRule.waitUntil(15_000) { vm.servers.value.any { it.name == HOST } }
            val host = vm.servers.value.first { it.name == HOST }

            TerminalSessionManager.clearAll()
            composeRule.runOnUiThread {
                vm.selectedServerId = host.id
                vm.navigateTo(Screen.Shell)
                vm.connectTerminal()
            }
            composeRule.waitUntil(40_000) {
                composeRule.runOnIdle {
                    if (vm.pendingHostKeyApproval != null) vm.approveHostKey(true)
                    if (vm.offlineConnectPromptServer != null) vm.connectTerminalConfirmedOffline()
                }
                val session = vm.currentSession
                session != null && session.isConnected && !vm.isTerminalConnecting &&
                    vm.focusedTerminalSession == session
            }
            val session = requireNotNull(vm.currentSession)
            assertTrue("expected a plain shell session, got a persistent (tmux) one", !session.persistent)
            composeRule.waitUntil(15_000) { vm.terminalBufferTextFor(session, full = true).isNotBlank() }
            hideIme()

            var combo = 0
            for (kind in OmniThemeKind.entries) {
                setAppTheme(vm, kind)
                for (scheme in TERMINAL_SCHEMES) {
                    combo += 1
                    setTerminalTheme(vm, scheme.key)
                    failures += checkCombination(vm, session, kind, scheme.key, combo, outDir)
                }
            }
        } finally {
            runCatching {
                composeRule.runOnUiThread {
                    vm.saveDarkModeToggle(origDark)
                    vm.saveAmoledToggle(origAmoled)
                    vm.saveAccessibilityToggle(origContrast)
                    vm.saveTerminalTheme(origTerminalTheme)
                }
            }
            runCatching { vm.activeSessions.toList().forEach { vm.disconnectSession(it.id) } }
            TerminalSessionManager.clearAll()
            runCatching {
                composeRule.runOnUiThread {
                    vm.selectedServerId = origSelected
                    vm.navigateTo(origScreen)
                }
                composeRule.waitUntil(5_000) { vm.currentScreen == origScreen }
            }
            runCatching { composeRule.blockE2eScreenshots(vm, blocked) }
        }
        assertTrue(
            "terminal theme matrix pixel failures (${failures.size}):\n" + failures.joinToString("\n"),
            failures.isEmpty(),
        )
    }

    private fun setAppTheme(vm: AppViewModel, kind: OmniThemeKind) {
        val contrast = kind == OmniThemeKind.HighContrastLight || kind == OmniThemeKind.HighContrastDark
        composeRule.runOnUiThread {
            vm.saveDarkModeToggle(kind.isDark)
            vm.saveAmoledToggle(kind == OmniThemeKind.Amoled)
            vm.saveAccessibilityToggle(contrast)
        }
        composeRule.waitUntil(5_000) {
            vm.isDarkModeEnabled == kind.isDark &&
                vm.isAmoledEnabled == (kind == OmniThemeKind.Amoled) &&
                vm.isAccessibilityEnabled == contrast
        }
        composeRule.waitForIdle()
    }

    private fun setTerminalTheme(vm: AppViewModel, key: String) {
        composeRule.runOnUiThread { vm.saveTerminalTheme(key) }
        composeRule.waitUntil(5_000) { vm.terminalTheme == key }
        composeRule.waitForIdle()
    }

    private fun hideIme() {
        runCatching {
            composeRule.runOnUiThread {
                val imm = composeRule.activity.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
                imm.hideSoftInputFromWindow(composeRule.activity.window.decorView.windowToken, 0)
            }
        }
        Thread.sleep(400)
        composeRule.waitForIdle()
    }

    private fun checkCombination(
        vm: AppViewModel,
        session: ShellSession,
        kind: OmniThemeKind,
        schemeKey: String,
        combo: Int,
        outDir: File,
    ): List<String> {
        val label = "${kind.name.lowercase()}-$schemeKey"
        printStrips(vm, session, combo)
        composeRule.waitForIdle()
        Thread.sleep(350)
        composeRule.waitForIdle()

        val bitmap = composeRule.onRoot().captureToImage().asAndroidBitmap()
        val png = File(outDir, "$label.png")
        FileOutputStream(png).use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        assertTrue("saved PNG is empty: ${png.absolutePath}", png.length() > 0)

        val palette = terminalPalette(schemeKey, kind, omniColorScheme(kind))
        val effectiveBg = palette.ansiBgOverride ?: TerminalEmulator.PALETTE_256
        val pane = terminalPaneBounds()
        val (cellW, cellH) = cellMetricsPx(vm)
        val snapshot = session.terminalScreen
        fun rowText(index: Int): String = snapshot.rows[index].spans.joinToString("") { it.text }
        fun labelledRow(tag: String): Int {
            val index = snapshot.rows.indices.firstOrNull { tag in rowText(it) }
            assertTrue(
                "$label: strip label $tag not in the visible snapshot rows:\n" +
                    snapshot.rows.indices.joinToString("\n") { rowText(it) },
                index != null,
            )
            return index!!
        }

        val rowBrightBlack = labelledRow("R1B8Q")
        val rowBlack = labelledRow("R2B0Q")
        val rowInverse = labelledRow("R3INVQ")
        val row256 = labelledRow("R4C8Q")
        val defaultRow = (row256 + 2 until snapshot.rows.size)
            .firstOrNull { it != snapshot.cursorRow && rowText(it).isBlank() } ?: rowBrightBlack
        val defaultCol = minOf(20, snapshot.cols - 5).coerceAtLeast(17)

        fun centreX(col: Float) = pane.left + (col + 0.5f) * cellW
        fun centreY(row: Int) = pane.top + (row + 0.5f) * cellH

        val checks = listOf(
            Triple("default-bg", palette.background.toArgb(),
                sampleAt(bitmap, centreX(defaultCol.toFloat()), centreY(defaultRow), palette.background.toArgb(), cellH)),
            Triple("bright-black-bg100", effectiveBg[8],
                sampleAt(bitmap, centreX(4f), centreY(rowBrightBlack), effectiveBg[8], cellH)),
            Triple("black-bg40", effectiveBg[0],
                sampleAt(bitmap, centreX(4f), centreY(rowBlack), effectiveBg[0], cellH)),
            Triple("inverse-default-bg", palette.foreground.toArgb(),
                sampleAt(bitmap, centreX(4f), centreY(rowInverse), palette.foreground.toArgb(), cellH)),
            Triple("colour256-8-bg", effectiveBg[8],
                sampleAt(bitmap, centreX(4f), centreY(row256), effectiveBg[8], cellH)),
        )

        val failures = mutableListOf<String>()
        for ((cell, expected, sample) in checks) {
            if (!nearArgb(sample.argb, expected)) {
                failures += "$label $cell expected=#${"%08X".format(expected)} " +
                    "actual=#${"%08X".format(sample.argb)} at=(${sample.x},${sample.y}) " +
                    "geom=(${sample.geomX},${sample.geomY})"
            }
        }
        if (palette.background.luminance() > 0.5f) {
            val brightBlack = checks[1].third.argb
            if (nearArgb(brightBlack, RAW_XTERM_BRIGHT_BLACK)) {
                failures += "$label bright-black-bg100 is raw xterm 0xFF4D4D4D on a light palette " +
                    "(expected #${"%08X".format(effectiveBg[8])})"
            }
            val black = checks[2].third.argb
            if (nearArgb(black, palette.background.toArgb())) {
                failures += "$label black-bg40 collides with the default background " +
                    "#${"%08X".format(palette.background.toArgb())} on a light palette"
            }
        }
        println("terminal-theme-matrix $label failures=${failures.size} png=${png.absolutePath}")
        return failures
    }

    private fun printStrips(vm: AppViewModel, session: ShellSession, combo: Int) {
        val marker = "TMX" + combo.toString().padStart(2, '0') + "DONE"
        val command = stripCommand(marker)
        var lastFailure: Throwable? = null
        for (attempt in 1..3) {
            composeRule.runOnUiThread { vm.pasteText(command) }
            vm.pendingTerminalPaste?.let { pending ->
                composeRule.runOnUiThread {
                    vm.pendingTerminalPaste = null
                    vm.pasteText(pending.text, pending.target, confirmed = true)
                }
            }
            try {
                composeRule.waitUntil(10_000) { marker in snapshotText(session) }
                return
            } catch (failure: Throwable) {
                lastFailure = failure
            }
            check(attempt < 3) {
                "strip marker $marker never appeared after ${attempt} paste(s); last failure: $lastFailure; " +
                    "buffer tail:\n${vm.terminalBufferTextFor(session, full = true).takeLast(800)}"
            }
        }
    }

    private fun stripCommand(marker: String): String {
        val esc = "\\033"
        val block = " ".repeat(10)
        return "clear; printf '$esc[H$esc[100m$block$esc[0mR1B8Q\\n" +
            "$esc[40m$block$esc[0mR2B0Q\\n" +
            "$esc[7m$block$esc[0mR3INVQ\\n" +
            "$esc[48;5;8m$block$esc[0mR4C8Q\\n" +
            "$esc[0m$marker\\n'\n"
    }

    private fun snapshotText(session: ShellSession): String =
        session.terminalScreen.rows.joinToString("\n") { row -> row.spans.joinToString("") { it.text } }

    private fun terminalPaneBounds(): Rect {
        val nodes = composeRule
            .onAllNodesWithContentDescription("Terminal output:", substring = true, useUnmergedTree = true)
            .fetchSemanticsNodes()
        assertTrue("no 'Terminal output:' semantics node for the terminal canvas", nodes.isNotEmpty())
        return nodes.maxByOrNull { it.boundsInRoot.width * it.boundsInRoot.height }!!.boundsInRoot
    }

    /** The same cell metrics `PaneTerminalContent` derives, so centres land mid-cell. */
    private fun cellMetricsPx(vm: AppViewModel): Pair<Float, Float> {
        val metrics = composeRule.activity.resources.displayMetrics
        val appScale = when (vm.textScale) {
            "small" -> 0.8f
            "large" -> 1.1f
            else -> 0.92f
        }
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.MONOSPACE
            textSize = vm.terminalFontSize * metrics.scaledDensity * appScale
        }
        val fm = paint.fontMetrics
        return paint.measureText("M") to (fm.descent - fm.ascent)
    }

    /**
     * The pixel at the geometric centre, refined only within one cell vertically: if the centre
     * misses [expected] but a solid run of it sits within a cell above or below, that run's middle
     * is the block (geometry drift, not a colour defect). When nothing nearby matches, the
     * geometric pixel stands, so a real defect is reported with its true colour.
     */
    private fun sampleAt(bitmap: Bitmap, x: Float, y: Float, expected: Int, cellHeightPx: Float): Sample {
        val gx = x.roundToInt().coerceIn(0, bitmap.width - 1)
        val gy = y.roundToInt().coerceIn(0, bitmap.height - 1)
        val direct = bitmap.getPixel(gx, gy)
        if (nearArgb(direct, expected)) return Sample(direct, gx, gy, gx, gy)
        val reach = cellHeightPx.roundToInt().coerceAtLeast(1)
        var bestY = -1
        var bestDistance = Int.MAX_VALUE
        var runStart = -1
        fun closeRun(endExclusive: Int) {
            if (runStart >= 0 && endExclusive - runStart >= 3) {
                val mid = (runStart + endExclusive - 1) / 2
                val distance = abs(mid - gy)
                if (distance < bestDistance) {
                    bestDistance = distance
                    bestY = mid
                }
            }
            runStart = -1
        }
        for (yy in gy - reach..gy + reach) {
            val inside = yy in 0 until bitmap.height && nearArgb(bitmap.getPixel(gx, yy), expected)
            if (inside && runStart < 0) runStart = yy
            if (!inside) closeRun(yy)
        }
        closeRun(gy + reach + 1)
        return if (bestY >= 0) Sample(bitmap.getPixel(gx, bestY), gx, bestY, gx, gy)
        else Sample(direct, gx, gy, gx, gy)
    }

    private fun nearArgb(actual: Int, expected: Int): Boolean =
        abs(channel(actual, 16) - channel(expected, 16)) <= 2 &&
            abs(channel(actual, 8) - channel(expected, 8)) <= 2 &&
            abs(channel(actual, 0) - channel(expected, 0)) <= 2

    private fun channel(argb: Int, shift: Int): Int = (argb shr shift) and 0xFF

    private companion object {
        const val HOST = "E2E Foreground Demo"
        val RAW_XTERM_BRIGHT_BLACK: Int = 0xFF4D4D4D.toInt()
    }
}
