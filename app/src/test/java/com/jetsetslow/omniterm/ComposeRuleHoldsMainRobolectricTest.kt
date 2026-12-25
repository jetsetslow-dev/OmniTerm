package com.jetsetslow.omniterm

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.jetsetslow.omniterm.ui.theme.MyApplicationTheme
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertFalse
import org.junit.Assume.assumeFalse
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The project's Compose rule holds the test's Main while a screen is drawn, as on a phone, where
 * they are one thread (see [withMainHeld]).
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class ComposeRuleHoldsMainRobolectricTest {

    @get:Rule
    val compose = createComposeRule()

    @Before
    fun skipOnAarch64() {
        assumeFalse(
            "Robolectric native runtime is not available on Linux aarch64 hosts.",
            System.getProperty("os.name").equals("Linux", ignoreCase = true) &&
                System.getProperty("os.arch").equals("aarch64", ignoreCase = true),
        )
    }

    /**
     * Main finishes loading while a list is measured: after the list took the rows it composes from
     * (none yet) and before it took the rows it counts (the "Nothing here" row).
     * MonitorActionsRobolectricTest lost this race once on CI ("Index 0, size 0").
     */
    @Test
    fun mainCannotChangeAListWhileItIsMeasured() {
        val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        Dispatchers.setMain(main)
        val measuring = CountDownLatch(1)
        val written = CountDownLatch(1)
        var loading by mutableStateOf(true)
        val writer = thread {
            measuring.await(20, TimeUnit.SECONDS)
            main.dispatch(EmptyCoroutineContext, Runnable {
                Snapshot.withMutableSnapshot { loading = false }
                written.countDown()
            })
        }
        // LazyColumn reads its padding between taking those two.
        val slowPadding = object : PaddingValues by PaddingValues() {
            override fun calculateTopPadding(): Dp {
                measuring.countDown()
                written.await(300, TimeUnit.MILLISECONDS)
                return 0.dp
            }
        }
        try {
            compose.setContent {
                MyApplicationTheme {
                    LazyColumn(contentPadding = slowPadding) { if (!loading) item { Text("Nothing here") } }
                }
            }
            compose.waitUntil(10_000) { compose.onAllNodesWithText("Nothing here").fetchSemanticsNodes().isNotEmpty() }
            writer.join(20_000)
            assertFalse("the write never reached Main", writer.isAlive)
        } finally {
            Dispatchers.resetMain()
            main.close()
        }
    }
}
