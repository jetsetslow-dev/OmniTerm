package com.jetsetslow.omniterm

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.text.TextLayoutResult
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.jetsetslow.omniterm.data.DiskUsage
import com.jetsetslow.omniterm.data.HostMetrics
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.data.SpecKind
import com.jetsetslow.omniterm.data.SpecSection
import com.jetsetslow.omniterm.data.SystemSpecs
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.OmniCard
import com.jetsetslow.omniterm.ui.OverviewTab
import com.jetsetslow.omniterm.ui.PartialNote
import com.jetsetslow.omniterm.ui.ServicesTab
import com.jetsetslow.omniterm.ui.SystemSpecsContent
import com.jetsetslow.omniterm.ui.SystemSpecsState
import com.jetsetslow.omniterm.data.SimService
import com.jetsetslow.omniterm.ui.theme.MyApplicationTheme
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Monitor's rows on a 320 dp phone at text 2.0: a figure stays whole, however little width is left beside it. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w320dp-h800dp")
class MonitorSmallRowsRobolectricTest {

    @get:Rule val compose = createComposeRule()

    @Before
    fun largeText() {
        assumeFalse(
            "Robolectric native runtime is not available on Linux aarch64 hosts.",
            System.getProperty("os.name").equals("Linux", ignoreCase = true) &&
                System.getProperty("os.arch").equals("aarch64", ignoreCase = true),
        )
        RuntimeEnvironment.setFontScale(2.0f)
    }

    /** The CPU share broke after "19", leaving "%" on a line of its own. */
    @Test
    fun theCpuPercentDoesNotBreakBeforeItsSign() {
        val srv = ServerEntity(name = "fixture", host = "fixture.invalid", username = "fixture")
        val model = mockk<AppViewModel>(relaxed = true) {
            every { currentMetricsForServer(srv.id) } returns HostMetrics(19f, 0, 0, 0, 0, 9.61f, 7.21f, 5.45f, 0, 0, cpuTempC = 69f)
            every { fetchCachedSparkline(any()) } returns emptyList()
            every { fetchCachedRamSparkline(any()) } returns emptyList()
            every { fetchCachedSparklineTimestamps(any()) } returns emptyList()
        }
        compose.setContent {
            MyApplicationTheme {
                CompositionLocalProvider(LocalLifecycleOwner provides AnyThreadLifecycle) { OverviewTab(model, srv) }
            }
        }
        val lines = compose.onAllNodesWithText("19%", useUnmergedTree = true).fetchSemanticsNodes().mapNotNull { node ->
            val layouts = mutableListOf<TextLayoutResult>()
            runCatching { node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts) }
            layouts.singleOrNull()?.lineCount
        }
        assertTrue("no laid-out \"19%\" text was found", lines.isNotEmpty())
        assertTrue("the percent sign is on another line: $lines", lines.all { it == 1 })
    }

    /** Disk Mounts: beside its figures a mount was cut to "/…". */
    @Test
    fun aDiskMountShowsItsWholeName() {
        val srv = ServerEntity(name = "fixture", host = "fixture.invalid", username = "fixture")
        val model = mockk<AppViewModel>(relaxed = true) {
            every { currentMetricsForServer(srv.id) } returns
                HostMetrics(19f, 0, 0, 0, 0, 0f, 0f, 0f, 0, 0, disks = listOf(DiskUsage("/srv/backups", "/dev/sdb1", 914_800_000_000, 504_600_000_000)))
            every { fetchCachedSparkline(any()) } returns emptyList()
            every { fetchCachedRamSparkline(any()) } returns emptyList()
            every { fetchCachedSparklineTimestamps(any()) } returns emptyList()
        }
        compose.setContent {
            MyApplicationTheme {
                CompositionLocalProvider(LocalLifecycleOwner provides AnyThreadLifecycle) { OverviewTab(model, srv) }
            }
        }
        compose.onAllNodes(hasScrollToNodeAction()).onFirst().performScrollToNode(hasAnyDescendant(hasText("/srv/backups")))
        val mount = compose.onNodeWithText("/srv/backups", useUnmergedTree = true).fetchSemanticsNode().textLayouts().single()
        assertTrue("the mount is cut", !mount.isCut() && mount.lineCount == 1)
    }

    /** System specs: a section says what could not be read before it is opened. */
    @Test
    fun aClosedSpecsSectionShowsWhatIsMissing() {
        val srv = ServerEntity(name = "fixture", host = "fixture.invalid", username = "fixture")
        val storage = SpecSection(SpecKind.Storage, summary = "1 disk", problem = "df did not answer within 5s")
        val model = mockk<AppViewModel>(relaxed = true) {
            every { systemSpecs } returns mutableStateMapOf(srv.id to SystemSpecsState(SystemSpecs(listOf(storage))))
        }
        compose.setContent { MyApplicationTheme { SystemSpecsContent(model, srv) } }
        compose.onNodeWithTag("specs.problem.Storage").assertIsDisplayed()
    }

    /** The storage note lost its last sentence, the one that says what is still shown. */
    @Test
    fun theStorageNoteShowsItsWholeText() {
        val note = "df did not answer within 5s - an unreachable network mount (NFS/SMB) blocks it. Only local storage is shown."
        compose.setContent { MyApplicationTheme { OmniCard(Modifier.fillMaxWidth()) { PartialNote(note, "note") } } }
        assertTrue("the note is cut", !compose.onNodeWithTag("note").fetchSemanticsNode().textLayouts().single().isCut())
    }

    /** Services: the state badge was squeezed to "ac…" beside the name and description. */
    @Test
    fun theServiceStateBadgeShowsItsWholeWord() {
        serviceRow { badge, _ ->
            assertTrue("the badge is cut", !badge.isCut() && !badge.runsPastItsWidth() && badge.lineCount == 1)
        }
    }

    /** At 411 dp and normal text the badge stays beside the name. */
    @Test
    @Config(sdk = [35], qualifiers = "w411dp-h891dp")
    fun atFullWidthTheServiceStateStaysBesideTheName() {
        RuntimeEnvironment.setFontScale(1f)
        serviceRow { badge, besideTheName ->
            assertTrue("the badge is cut", !badge.isCut())
            assertTrue("the badge moved under the name", besideTheName)
        }
    }

    private fun serviceRow(check: (badge: TextLayoutResult, besideTheName: Boolean) -> Unit) {
        val srv = ServerEntity(name = "fixture", host = "fixture.invalid", username = "fixture")
        val model = mockk<AppViewModel>(relaxed = true) {
            every { services } returns listOf(SimService("monitor-web.service", "Web front end for the fixture", "running", "active", true))
            every { servicesError } returns null
        }
        compose.setContent {
            MyApplicationTheme {
                CompositionLocalProvider(LocalLifecycleOwner provides AnyThreadLifecycle) { ServicesTab(model, srv) }
            }
        }
        compose.waitForIdle()
        val badge = compose.onNodeWithText("active", useUnmergedTree = true).fetchSemanticsNode()
        val name = compose.onNodeWithText("monitor-web.service", useUnmergedTree = true).fetchSemanticsNode()
        check(badge.textLayouts().single(), badge.positionInRoot.y < name.positionInRoot.y + name.size.height)
    }
}
