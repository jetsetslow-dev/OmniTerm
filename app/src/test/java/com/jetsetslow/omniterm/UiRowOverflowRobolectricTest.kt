package com.jetsetslow.omniterm

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.ServersMainView
import com.jetsetslow.omniterm.ui.TerminalSessionManager
import com.jetsetslow.omniterm.ui.theme.MyApplicationTheme
import kotlinx.coroutines.CoroutineDispatcher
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
 * UI-09: the bulk-select bar over the hosts list was one fixed-width `Row` ("N selected", 3 text
 * buttons, Group and 2 icon buttons), so at phone width with the system font scale at 2.0 the
 * later actions were squeezed to nothing. It is composed at 360 dp with text at 200%, and every
 * label must keep at least the width its own text needs.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h800dp")
@OptIn(ExperimentalCoroutinesApi::class)
class UiRowOverflowRobolectricTest {

    @get:Rule val compose = createComposeRule()

    @Before
    fun skipOnAarch64() {
        assumeFalse(
            "Robolectric native runtime is not available on Linux aarch64 hosts.",
            System.getProperty("os.name").equals("Linux", ignoreCase = true) &&
                System.getProperty("os.arch").equals("aarch64", ignoreCase = true),
        )
    }

    @Test
    fun bulkActionBarKeepsEveryLabelAtPhoneWidthAnd200PercentText() = withModel { model, main ->
        withContext(main) { model.isMultiSelectMode = true }
        compose.setContent {
            MyApplicationTheme(darkTheme = false) {
                val density = LocalDensity.current
                CompositionLocalProvider(
                    LocalLifecycleOwner provides AnyThreadLifecycle,
                    LocalDensity provides Density(density.density, fontScale = 2f),
                ) {
                    Box(Modifier.width(360.dp).height(720.dp)) { ServersMainView(model) }
                }
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText("Select All").assertLabelFits("Select All")
        compose.onNodeWithText("Edit").assertLabelFits("Edit")
        compose.onNodeWithText("Test").assertLabelFits("Test")
        compose.onNodeWithText("Group").assertLabelFits("Group")
    }

    private fun withModel(block: suspend (AppViewModel, CoroutineDispatcher) -> Unit) = runBlocking {
        val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        Dispatchers.setMain(main)
        val store = ViewModelStore()
        val application = ApplicationProvider.getApplicationContext<Application>()
        val db = AppDatabase.getDatabase(application)
        try {
            TerminalSessionManager.clearAll()
            withContext(Dispatchers.IO) { db.clearAllTables() }
            val model = withContext(main) { AppViewModel(application) }
            store.put("ui", model)
            block(model, main)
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
}

/** The node is at least as wide as the longest line its own label needs, so nothing is squeezed. */
private fun SemanticsNodeInteraction.assertLabelFits(what: String) {
    val node = fetchSemanticsNode()
    val layouts = mutableListOf<TextLayoutResult>()
    performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
    val needed = layouts.maxOf { it.multiParagraph.intrinsics.maxIntrinsicWidth }
    assertTrue(
        "$what: laid out ${node.size.width}px wide but its label needs ${needed}px",
        node.size.width + 1 >= needed,
    )
}
