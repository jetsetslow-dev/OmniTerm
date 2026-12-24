package com.jetsetslow.omniterm

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.FleetScreen
import com.jetsetslow.omniterm.ui.HOST_BAR_DETAIL_TAG
import com.jetsetslow.omniterm.ui.HOST_BAR_NAME_TAG
import com.jetsetslow.omniterm.ui.MonitorScreen
import com.jetsetslow.omniterm.ui.TerminalSessionManager
import com.jetsetslow.omniterm.ui.theme.MyApplicationTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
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
 * At 360 dp and the largest text sizes the Fleet header, a Fleet card's name and the Monitor bar's
 * name and host line show every part of their text: they wrap onto another line instead of being
 * cut off.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h800dp")
@OptIn(ExperimentalCoroutinesApi::class)
class FleetFontScaleRobolectricTest {

    @get:Rule val compose = createComposeRule()

    private val fontScale = mutableFloatStateOf(1f)

    @Before
    fun skipOnAarch64() {
        assumeFalse(
            "Robolectric native runtime is not available on Linux aarch64 hosts.",
            System.getProperty("os.name").equals("Linux", ignoreCase = true) &&
                System.getProperty("os.arch").equals("aarch64", ignoreCase = true),
        )
    }

    @Test
    fun fleetHeaderAndCardNameFitAtEveryScale() = withModel { model ->
        compose.setContent {
            val density = LocalDensity.current
            MyApplicationTheme {
                CompositionLocalProvider(
                    LocalLifecycleOwner provides AnyThreadLifecycle,
                    LocalDensity provides Density(density.density, fontScale = fontScale.floatValue),
                ) {
                    Box(Modifier.width(360.dp).height(760.dp)) { FleetScreen(model) }
                }
            }
        }
        compose.waitUntil(10_000) {
            compose.onAllNodesWithText(NAME, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        }
        compose.waitForIdle()
        val failures = StringBuilder()
        for (scale in SCALES) {
            setScale(scale)
            headerTexts().forEach { (text, layout) ->
                report(failures, scale, "Fleet header", text, layout)
            }
            val name = layoutOf(compose.onNodeWithText(NAME, useUnmergedTree = true))
            report(failures, scale, "Fleet card name", NAME, name)
        }
        assertTrue("cut text:\n$failures", failures.isEmpty())
    }

    @Test
    fun fleetHeaderUpdatedWrapsBelowTheCountsAt360dpAndFontScale13() = withModel { model ->
        compose.setContent {
            val density = LocalDensity.current
            MyApplicationTheme {
                CompositionLocalProvider(
                    LocalLifecycleOwner provides AnyThreadLifecycle,
                    LocalDensity provides Density(density.density, fontScale = fontScale.floatValue),
                ) {
                    Box(Modifier.width(360.dp).height(760.dp)) { FleetScreen(model) }
                }
            }
        }
        compose.waitUntil(10_000) {
            compose.onAllNodesWithText(NAME, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        }
        compose.waitForIdle()

        setScale(1.3f)
        val online = boundsOf(compose.onNodeWithText(ONLINE, useUnmergedTree = true))
        val updated = updatedBounds()
        assertTrue(
            "at 360 dp and font scale 1.3 the freshness wraps below the counts: online=$online updated=$updated",
            updated.top >= online.bottom - 0.5f,
        )
    }

    private fun boundsOf(node: androidx.compose.ui.test.SemanticsNodeInteraction) =
        node.fetchSemanticsNode().boundsInWindow

    private fun updatedBounds(): androidx.compose.ui.geometry.Rect {
        val nodes = compose.onAllNodesWithText("Updated", substring = true, useUnmergedTree = true)
            .fetchSemanticsNodes()
        assertTrue("the freshness text is shown", nodes.isNotEmpty())
        return nodes.first().boundsInWindow
    }

    @Test
    fun monitorBarNameAndHostLineFitAtEveryScale() = withModel { model ->
        compose.setContent {
            val density = LocalDensity.current
            MyApplicationTheme {
                CompositionLocalProvider(
                    LocalLifecycleOwner provides AnyThreadLifecycle,
                    LocalDensity provides Density(density.density, fontScale = fontScale.floatValue),
                ) {
                    Box(Modifier.width(360.dp).height(760.dp)) { MonitorScreen(model) }
                }
            }
        }
        compose.waitUntil(10_000) {
            compose.onAllNodesWithText(NAME, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        }
        compose.waitForIdle()
        val failures = StringBuilder()
        for (scale in SCALES) {
            setScale(scale)
            val name = layoutOf(compose.onNodeWithTag(HOST_BAR_NAME_TAG, useUnmergedTree = true))
            report(failures, scale, "Monitor bar name", NAME, name)
            val detail = layoutOf(compose.onNodeWithTag(HOST_BAR_DETAIL_TAG, useUnmergedTree = true))
            report(failures, scale, "Monitor bar host line", detail.layoutInput.text.text, detail)
        }
        assertTrue("cut text:\n$failures", failures.isEmpty())
    }

    private fun setScale(scale: Float) {
        compose.runOnIdle { fontScale.floatValue = scale }
        compose.waitForIdle()
    }

    /** Every text under the Fleet header, with its layout. */
    private fun headerTexts(): List<Pair<String, TextLayoutResult>> = compose.onAllNodes(
        SemanticsMatcher.keyIsDefined(SemanticsProperties.Text) and hasAnyAncestor(hasTestTag(FLEET_SUMMARY_TAG)),
        useUnmergedTree = true,
    ).fetchSemanticsNodes().map { node ->
        val layouts = mutableListOf<TextLayoutResult>()
        node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts)
        val layout = layouts.single()
        layout.layoutInput.text.text to layout
    }

    private fun layoutOf(node: androidx.compose.ui.test.SemanticsNodeInteraction): TextLayoutResult {
        val layouts = mutableListOf<TextLayoutResult>()
        node.fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts)
        return layouts.single()
    }

    private fun report(failures: StringBuilder, scale: Float, where: String, text: String, layout: TextLayoutResult) {
        val cutLines = (0 until layout.lineCount).filter {
            layout.isLineEllipsized(it) || layout.getLineRight(it) > layout.size.width + 0.5f
        }
        if (cutLines.isNotEmpty() || layout.multiParagraph.didExceedMaxLines) {
            failures.append(
                "scale=$scale $where \"$text\": cutLines=$cutLines " +
                    "didExceedMaxLines=${layout.multiParagraph.didExceedMaxLines} " +
                    "maxLines=${layout.layoutInput.maxLines} overflow=${layout.layoutInput.overflow} " +
                    "lines=${layout.lineCount} size=${layout.size.width}x${layout.size.height} " +
                    "paragraph=${layout.multiParagraph.width}x${layout.multiParagraph.height} " +
                    "lineRight=${(0 until layout.lineCount).map { layout.getLineRight(it) }}\n",
            )
        }
    }

    private fun withModel(block: suspend (AppViewModel) -> Unit) = runBlocking {
        val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        Dispatchers.setMain(main)
        val store = ViewModelStore()
        val application = ApplicationProvider.getApplicationContext<Application>()
        val db = AppDatabase.getDatabase(application)
        try {
            TerminalSessionManager.clearAll()
            withContext(Dispatchers.IO) { db.clearAllTables() }
            AppRepository(db).insertServer(ServerEntity(name = NAME, host = "bar.invalid", username = "fixture"))
            val model = withContext(main) { AppViewModel(application, RecordingShellTransport()) }
            store.put("font", model)
            waitWhileOnMain(main, 10_000) { model.servers.value.none { it.name == NAME && it.status == "online" } }
            block(model)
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
        const val NAME = "prod-database-primary"
        const val ONLINE = "1 / 1 Online"
        const val FLEET_SUMMARY_TAG = "fleet.summary"
        val SCALES = listOf(1f, 1.3f, 2f)
    }
}
