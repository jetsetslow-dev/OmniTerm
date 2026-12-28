package com.jetsetslow.omniterm

import android.app.Application
import android.view.View
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.HOST_BAR_NAME_TAG
import com.jetsetslow.omniterm.ui.ShellScreen
import com.jetsetslow.omniterm.ui.StickyModifierState
import com.jetsetslow.omniterm.ui.TERMINAL_SYMBOL_KEYS
import com.jetsetslow.omniterm.ui.TerminalKeyBar
import com.jetsetslow.omniterm.ui.TerminalSessionManager
import com.jetsetslow.omniterm.ui.theme.MyApplicationTheme
import com.jetsetslow.omniterm.ui.theme.OmniSpace
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.concurrent.Executors

/**
 * Every extra-key cap label shows in full, at 10 sp or more, at 360 and 320 dp across the app Text-size and system
 * font-scale combinations the owner can pick (2026-12-15: after the compact caps of #215
 * the labels truncated; the owner asked whether they should be "reserved" from the scale).
 * The quick-shortcut icons stay at their drawn size at the largest scale too.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h800dp")
@OptIn(ExperimentalCoroutinesApi::class)
class ShellKeysFitRobolectricTest {

    @get:Rule val compose = createComposeRule()

    /** The terminal's header actions, Disconnect and the ⋮ among them. */
    private val quickAction = SemanticsMatcher("a quick action") {
        val tag = it.config.getOrNull(SemanticsProperties.TestTag).orEmpty()
        tag == "term.disconnect.quick" || (tag.startsWith("term.quick.") && tag != "term.quick.divider")
    }

    @Before
    fun skipOnAarch64() {
        assumeFalse(
            "Robolectric native runtime is not available on Linux aarch64 hosts.",
            System.getProperty("os.name").equals("Linux", ignoreCase = true) &&
                System.getProperty("os.arch").equals("aarch64", ignoreCase = true),
        )
    }

    @Test
    fun everyKeyLabelFitsAtEveryScaleCombination() = runBlocking {
        val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        Dispatchers.setMain(main)
        val store = ViewModelStore()
        val transport = RecordingShellTransport()
        val application = ApplicationProvider.getApplicationContext<Application>()
        val db = AppDatabase.getDatabase(application)
        try {
            TerminalSessionManager.clearAll()
            withContext(Dispatchers.IO) { db.clearAllTables() }
            val id = AppRepository(db).insertServer(
                ServerEntity(name = "keys-fit", host = "keys.invalid", username = "fixture"),
            ).toInt()
            val model = withContext(main) { AppViewModel(application, transport) }
            store.put("keys", model)
            waitWhileOnMain(main, 10_000) { model.servers.value.none { it.id == id && it.status == "online" } }
            withContext(main) {
                model.selectedServerId = id
                model.connectTerminal()
            }
            withTimeout(10_000) { transport.shells.receive() }
            waitWhileOnMain(main, 10_000) { model.currentSession?.isConnected != true }

            val appScale = mutableFloatStateOf(1f)
            val systemScale = mutableFloatStateOf(1f)
            val barWidth = mutableStateOf(360.dp)
            compose.setContent {
                val density = LocalDensity.current
                CompositionLocalProvider(
                    LocalLifecycleOwner provides AnyThreadLifecycle,
                    LocalDensity provides Density(density.density, fontScale = systemScale.floatValue),
                ) {
                    MyApplicationTheme(fontScale = appScale.floatValue) {
                        Box(Modifier.width(barWidth.value).height(720.dp)) {
                            ShellScreen(model)
                        }
                    }
                }
            }
            compose.waitUntil(10_000) {
                compose.onAllNodesWithText("HOME", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
            }
            compose.waitForIdle()

            val failures = StringBuilder()
            fun checkLabels(labels: List<String>, where: String) {
                for (label in labels) {
                    val layout = labelLayout(label)
                    if (layout == null || layout.layoutInput.text.text != label) {
                        failures.append("$where $label: no layout for the label node\n")
                    } else if (
                        layout.lineCount != 1 || layout.isLineEllipsized(0) ||
                        layout.getLineRight(0) > layout.size.width ||
                        layout.layoutInput.style.fontSize.value < 10f
                    ) {
                        failures.append(
                            "$where $label: ellipsized=${layout.lineCount == 1 && layout.isLineEllipsized(0)} " +
                                "visualOverflow=${layout.hasVisualOverflow} lineRight=${layout.getLineRight(0)} " +
                                "width=${layout.size.width} height=${layout.size.height} " +
                                "lineBottom=${layout.getLineBottom(0)} lineTop=${layout.getLineTop(0)} " +
                                "fontSize=${layout.layoutInput.style.fontSize} lines=${layout.lineCount}\n",
                        )
                    }
                }
            }

            // 320 dp: a small phone, or a larger Display size (owner, 2026-12-24: "CT…", "SH…").
            for (width in listOf(360.dp, 320.dp)) {
                for (app in listOf(1f, 1.3f, 2f)) {
                    for (system in listOf(1f, 1.3f, 2f)) {
                        compose.runOnIdle {
                            barWidth.value = width
                            appScale.floatValue = app
                            systemScale.floatValue = system
                        }
                        compose.waitForIdle()
                        checkLabels(DEFAULT_LABELS, "width=$width app=$app system=$system")
                        // Owner, 2026-12-24: nothing may cover the red Disconnect button.
                        val quick = compose.onAllNodes(quickAction, useUnmergedTree = true).fetchSemanticsNodes()
                            .map { it.config[SemanticsProperties.TestTag] to it.boundsInRoot }.sortedBy { it.second.left }
                        val where = "width=$width app=$app system=$system"
                        if (quick.none { it.first == "term.disconnect.quick" }) failures.append("$where: no Disconnect\n")
                        quick.zipWithNext { a, b -> if (b.second.left < a.second.right) failures.append("$where: $b lies on $a\n") }
                        val right = with(compose.density) { width.toPx() }
                        if (quick.last().second.right > right) failures.append("$where: ${quick.last()} is cut at $right\n")
                    }
                }
            }

            // The FN layer (F-keys) at the largest combination.
            compose.runOnIdle {
                appScale.floatValue = 2f
                systemScale.floatValue = 2f
            }
            compose.waitForIdle()
            compose.onNodeWithText("FN", useUnmergedTree = true).performClick()
            compose.waitForIdle()
            checkLabels(listOf("F1", "F10", "F12", "NAV", "HOME", "PGUP", "PGDN"), "width=320.dp app=2.0 system=2.0 FN layer")

            val quick = compose.onNodeWithTag("term.disconnect.quick", useUnmergedTree = true)
                .getUnclippedBoundsInRoot()
            assertEquals(
                "a quick-shortcut icon keeps its drawn height at app=2.0 system=2.0",
                OmniSpace.compactControl.value,
                (quick.bottom - quick.top).value,
                0.5f,
            )
            assertTrue("cut key labels or covered buttons:\n$failures", failures.isEmpty())
        } finally {
            try {
                clearViewModelsAndAwaitTerminalJobs(store, main)
                withContext(Dispatchers.IO) { db.clearAllTables() }
            } finally {
                Dispatchers.resetMain()
                main.close()
            }
        }
    }

    /**
     * BT-11: the compact bar's SYM layer carries the same 20 symbols as the full bar, and its FN
     * layer repeats no key the base layer already has. No key becomes unreachable: the union of
     * the compact layers still covers every key the old layers offered.
     */
    @Test
    @Config(qualifiers = "w800dp-h360dp")
    fun theCompactLayersKeepEveryKeyReachable() {
        val model = keyModel()
        compose.setContent {
            MyApplicationTheme {
                Column {
                    Box(Modifier.testTag("fullBar")) { TerminalKeyBar(model) }
                    Box(Modifier.testTag("compactBar")) { TerminalKeyBar(model, compact = true) }
                }
            }
        }

        fun labels(tag: String): List<String> = compose.onAllNodes(
            SemanticsMatcher.keyIsDefined(SemanticsProperties.Text) and hasAnyAncestor(hasTestTag(tag)),
            useUnmergedTree = true,
        ).fetchSemanticsNodes().flatMap { node -> node.config[SemanticsProperties.Text].map { it.text } }

        fun click(tag: String, label: String) {
            compose.onNode(hasText(label) and hasAnyAncestor(hasTestTag(tag))).performClick()
            compose.waitForIdle()
        }

        val compactBase = labels("compactBar")
        click("fullBar", "SYM")
        val fullSymbols = labels("fullBar") - setOf("SYM", "FN")
        click("fullBar", "SYM")
        click("compactBar", "SYM")
        val compactSymbols = labels("compactBar") - setOf("SYM", "FN")
        click("compactBar", "FN")
        val compactFunction = labels("compactBar") - setOf("SYM", "NAV")

        assertEquals("the compact SYM layer must carry the full bar's symbols", fullSymbols.toSet(), compactSymbols.toSet())
        assertTrue(
            "the FN layer repeats base-layer keys: ${compactFunction.intersect(compactBase.toSet())}",
            compactFunction.intersect(compactBase.toSet()).isEmpty(),
        )
        val reachable = compactBase.toSet() + compactSymbols + compactFunction
        val before = compactBase.toSet() + OLD_COMPACT_SYMBOLS + OLD_COMPACT_FN
        assertTrue("keys no longer reachable: ${before - reachable}", reachable.containsAll(before))
    }

    @Test
    fun bothKeyBarsShareOneSymbolList() {
        assertEquals(20, TERMINAL_SYMBOL_KEYS.size)
        assertEquals(
            listOf("~", "_", ".", ":", ";", "'", "\"", "`", "|", "\\", "\$", "&", "*", "(", ")", "[", "]", "{", "}", "!"),
            TERMINAL_SYMBOL_KEYS,
        )
    }

    private fun labelLayout(label: String): TextLayoutResult? {
        val layouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText(label, useUnmergedTree = true)
            .fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult]
            .action?.invoke(layouts)
        return layouts.singleOrNull()
    }

    /** A model that only keeps which layer shows, all the key bar reads. */
    private fun keyModel(): AppViewModel {
        val functionVisible = mutableStateOf(false)
        return mockk(relaxed = true) {
            every { keyModifierState(any()) } returns StickyModifierState.OFF
            every { isFunctionSetVisible } answers { functionVisible.value }
            every { isFunctionSetVisible = any() } answers { functionVisible.value = firstArg() }
        }
    }

    /**
     * SYM and FN stay under the finger: the same place and width in every layer of the one-row
     * bar, at the narrowest width that uses it and at a phone's. Every cap there is at least
     * 24 dp wide to the touch. A narrower window (split screen, pop-up) gets the two-row bar.
     */
    @Test
    @Config(qualifiers = "w800dp-h360dp")
    fun symAndFnKeepTheirPlaceInEveryLayerOfTheOneRowBar() {
        val width = mutableStateOf(600.dp)
        val model = keyModel()
        compose.setContent {
            MyApplicationTheme { Box(Modifier.width(width.value).testTag("bar")) { TerminalKeyBar(model, compact = true) } }
        }
        fun caps() = compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.OnClick)).fetchSemanticsNodes()
            .associate { node -> node.config[SemanticsProperties.Text].single().text to node.boundsInRoot }
        fun tap(label: String) {
            compose.onNodeWithText(label).performClick()
            compose.waitForIdle()
        }
        fun assertWhole(labels: Set<String>, where: String) = labels.forEach { label ->
            assertEquals("$label is cut off $where", false, labelLayout(label)?.isLineEllipsized(0))
        }
        // SYM and FN, whichever label FN has: the last two caps, left to right.
        fun ends(caps: Map<String, Rect>) = caps.values.sortedBy { it.left }.takeLast(2)

        for (wide in listOf(600.dp, 640.dp, 780.dp)) {
            width.value = wide
            compose.waitForIdle()
            val base = caps()
            assertWhole(base.keys, "at $wide")
            tap("SYM")
            val symbols = caps()
            assertWhole(symbols.keys, "in the SYM layer at $wide")
            tap("FN")
            val functions = caps()
            assertWhole(functions.keys, "in the FN layer at $wide")
            tap("NAV")
            assertEquals("back on the first layer", base, caps())
            assertEquals("$wide", listOf(20, 22, 14), listOf(base.size, symbols.size, functions.size))
            assertEquals("one row at $wide", 1, base.values.map { it.top }.distinct().size)
            assertEquals("SYM and FN in the SYM layer at $wide", ends(base), ends(symbols))
            assertEquals("SYM and NAV in the FN layer at $wide", ends(base), ends(functions))
            assertEquals(ends(base), listOf(base.getValue("SYM"), base.getValue("FN")))
            assertEquals(ends(functions), listOf(functions.getValue("SYM"), functions.getValue("NAV")))
            val least = with(compose.density) { (24 - KEY_GAP_DP).dp.toPx() }
            for ((label, bounds) in symbols + base + functions) {
                assertTrue("$label is ${bounds.width} px wide at $wide", bounds.width >= least)
            }
        }

        width.value = 590.dp
        compose.waitForIdle()
        assertEquals("two rows in a narrow window", 2, caps().values.map { it.top }.distinct().size)
    }

    /**
     * A 320 dp phone at text 2.0 with the keyboard open leaves the terminal no room for a line:
     * the host bar steps aside as it already does in landscape while typing, so two lines stay.
     */
    @Test
    @Config(qualifiers = "w320dp-h480dp")
    fun aTerminalWithTheKeyboardOpenKeepsTwoOutputLinesAtLargeText() = runBlocking {
        val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        Dispatchers.setMain(main)
        val store = ViewModelStore()
        val transport = RecordingShellTransport()
        val application = ApplicationProvider.getApplicationContext<Application>()
        val db = AppDatabase.getDatabase(application)
        try {
            TerminalSessionManager.clearAll()
            withContext(Dispatchers.IO) { db.clearAllTables() }
            val id = AppRepository(db).insertServer(
                ServerEntity(name = "low-terminal", host = "low.invalid", username = "fixture"),
            ).toInt()
            val model = withContext(main) { AppViewModel(application, transport) }
            store.put("low-terminal", model)
            waitWhileOnMain(main, 10_000) { model.servers.value.none { it.id == id && it.status == "online" } }
            withContext(main) {
                model.selectedServerId = id
                model.connectTerminal()
            }
            withTimeout(10_000) { transport.shells.receive() }
            waitWhileOnMain(main, 10_000) { model.currentSession?.isConnected != true }
            val sessionId = checkNotNull(model.currentSession).id

            var view: View? = null
            compose.setContent {
                CompositionLocalProvider(LocalLifecycleOwner provides AnyThreadLifecycle) {
                    MyApplicationTheme(fontScale = 2f) {
                        view = LocalView.current
                        Box(Modifier.fillMaxSize()) { ShellScreen(model) }
                    }
                }
            }
            compose.waitUntil(10_000) {
                runCatching { compose.onNodeWithTag("terminal.canvas.$sessionId").fetchSemanticsNode() }.isSuccess
            }
            compose.waitForIdle()

            fun lineHeightPx(): Float {
                val density = compose.density
                val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                    typeface = android.graphics.Typeface.MONOSPACE
                    textSize = with(density) { model.terminalFontSize.sp.toPx() }
                }
                return paint.fontMetrics.let { it.descent - it.ascent }
            }
            fun outputLines(): Float =
                compose.onNodeWithTag("terminal.canvas.$sessionId").fetchSemanticsNode().boundsInRoot.height / lineHeightPx()

            val before = outputLines()
            // The keyboard as the window gets it on a small phone: 300 dp at the bottom.
            compose.runOnUiThread {
                val insets = WindowInsetsCompat.Builder()
                    .setInsets(
                        WindowInsetsCompat.Type.ime(),
                        androidx.core.graphics.Insets.of(0, 0, 0, with(compose.density) { 300.dp.roundToPx() }),
                    )
                    .setVisible(WindowInsetsCompat.Type.ime(), true)
                    .build()
                ViewCompat.dispatchApplyWindowInsets(checkNotNull(view), insets)
            }
            compose.waitForIdle()

            val lines = outputLines()
            assertTrue("only $lines output lines with the keyboard open at text 2.0 (without it $before)", lines >= 2f)
            compose.onNodeWithTag(HOST_BAR_NAME_TAG, useUnmergedTree = true).assertDoesNotExist()
            compose.waitForIdle()
        } finally {
            try {
                clearViewModelsAndAwaitTerminalJobs(store, main)
                withContext(Dispatchers.IO) { db.clearAllTables() }
            } finally {
                Dispatchers.resetMain()
                main.close()
            }
        }
    }

    private companion object {
        /** The blank a cap leaves on both sides together; a touch there still goes to the nearer cap. */
        const val KEY_GAP_DP = 4
        val DEFAULT_LABELS = listOf(
            "ESC", "CTRL", "HOME", "END", "PGUP", "PGDN", "TAB", "ALT", "SHFT",
            "DEL", "SYM", "FN", "←", "↑", "↓", "→", "⌫", "↵",
        )
        val OLD_COMPACT_SYMBOLS = listOf(
            "~", "_", ".", ":", ";", "'", "\"", "`", "\$", "&", "*", "(", ")", "[", "]", "{", "}", "|",
        )
        val OLD_COMPACT_FN = (1..12).map { "F$it" } + listOf("PGUP", "PGDN", "HOME", "END", "ESC", "⌫")
    }
}
