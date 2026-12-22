package com.jetsetslow.omniterm

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.jetsetslow.omniterm.data.ImageUpdates
import com.jetsetslow.omniterm.data.ImageUpdates.State
import com.jetsetslow.omniterm.data.SimContainer
import com.jetsetslow.omniterm.data.SimDockerImage
import com.jetsetslow.omniterm.ui.ImageUpdateLine
import com.jetsetslow.omniterm.ui.ImageUpdateList
import com.jetsetslow.omniterm.ui.ImageUpdatesBanner
import com.jetsetslow.omniterm.ui.ImageUpdatesHeader
import com.jetsetslow.omniterm.ui.imageSections
import com.jetsetslow.omniterm.ui.stackSummaries
import com.jetsetslow.omniterm.ui.updatableImages
import com.jetsetslow.omniterm.ui.updateNames
import com.jetsetslow.omniterm.ui.theme.MyApplicationTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assume.assumeFalse
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class ImageUpdatesSurfaceRobolectricTest {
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
    fun imageSurfacesCountOneUpdateAcrossRuntimes() {
        val report = ImageUpdates.Report(
            checkedAt = 1L,
            images = listOf(
                ImageUpdates.Status("docker", "nginx:1.27", "nginx:1.27", State.UPDATE),
                ImageUpdates.Status("podman", "docker.io/library/nginx:1.27", "nginx:1.27", State.UPDATE),
            ),
        )
        compose.setContent {
            MyApplicationTheme {
                Column {
                    ImageUpdatesBanner(report) {}
                    ImageUpdatesHeader(report, checking = false, onCheck = {})
                }
            }
        }

        compose.onAllNodesWithText("1 image has an update", useUnmergedTree = true).assertCountEquals(2)
        compose.onNodeWithText("nginx:1.27", useUnmergedTree = true).assertExists()
    }

    private fun status(name: String, state: State = State.UPDATE, reason: String = "") = ImageUpdates.Status("docker", name, name, state, reason)

    private fun container(name: String, image: String, group: String = "media", dir: String = "/srv/$group") = SimContainer(
        id = "id-$name", name = name, image = image, ports = "—", status = "running", group = group, serverId = 1,
        composeWorkingDir = if (group == "standalone") "" else dir, composeService = if (group == "standalone") "" else name,
    )

    private fun row(repository: String, tag: String, id: String = "0123456789ab") =
        SimDockerImage(id = id, repository = repository, tag = tag, size = "", created = "", runtime = "docker")

    @Test
    fun theBannerNamesThreeImagesThenCountsTheRest() {
        var opened = 0
        compose.setContent {
            MyApplicationTheme { ImageUpdatesBanner(ImageUpdates.Report(1L, listOf("a:1", "b:1", "c:1", "d:1", "e:1").map(::status))) { opened++ } }
        }
        compose.onNodeWithText("a:1, b:1, c:1 +2 more", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("stacks.imageUpdates").performClick()
        assertEquals(1, opened)
    }

    /** Each counted image is listed with who runs it, whatever became of its containers. */
    @Test
    fun everyCountedImageIsListedWithWhoUsesIt() {
        val stacks = stackSummaries(
            listOf(container("web", "nginx"), container("proxy", "docker.io/library/nginx:latest"), container("db", "redis:7"), container("tool", "nginx:latest", "standalone")),
            emptyList(),
        )
        val report = ImageUpdates.Report(1L, listOf(status("nginx:latest"), status("gone:1"), status("redis:7", State.CURRENT)))
        val images = updatableImages(report, stacks)
        assertEquals(ImageUpdates.names(report), images.map { it.name })
        assertEquals(listOf("media" to listOf("proxy", "web")), images[0].stacks.map { it.stack.name to it.services })
        assertEquals(listOf("tool"), images[0].containers)
        assertFalse(images[1].isUsed)
        assertEquals(listOf("nginx:latest"), report.updateNames(stacks.first().containers))
    }

    @Test
    fun imagesWithAnUpdateComeFirstAndNoneIsMissing() {
        val report = ImageUpdates.Report(1L, listOf(status("nginx:latest"), status("moved:1"), status("redis:7", State.CURRENT)))
        val rows = listOf(row("redis", "7"), row("nginx", "latest"), row("<none>", "<none>"))
        val sections = imageSections(rows, report)
        assertEquals(listOf("nginx"), sections.updates.map { it.repository })
        assertEquals("its tag moved on, so no row carries its name", listOf("moved:1"), sections.unlisted)
        assertEquals(listOf("redis", "<none>"), sections.others.map { it.repository })
        assertEquals("before a check the list is as it was", rows, imageSections(rows, null).others)
    }

    /** Update per stack that Compose can run; why there is none otherwise; and why it is greyed out. */
    @Test
    fun theListUpdatesTheStacksItCan() {
        val stacks = stackSummaries(
            listOf(container("web", "nginx:latest"), container("old", "nginx:latest", "lost", dir = ""), container("tool", "nginx:latest", "standalone")), emptyList(),
        )
        val updated = mutableListOf<String>()
        var enabled by mutableStateOf(true)
        compose.setContent {
            MyApplicationTheme {
                ImageUpdateList(
                    ImageUpdates.Report(1L, listOf(status("nginx:latest"))), stacks, checking = false, unreachable = false, actionsEnabled = enabled,
                    onCheck = {}, onUpdate = { updated += it.name }, onDismiss = {},
                )
            }
        }
        compose.onNodeWithTag("imageUpdates.update.docker.media.nginx:latest").performClick()
        assertEquals(listOf("media"), updated)
        compose.onNodeWithTag("imageUpdates.update.docker.lost.nginx:latest").assertDoesNotExist()
        compose.onNodeWithText("The folder of its Compose file is not known", substring = true).assertExists()
        compose.onNodeWithText("Started without Compose", substring = true).assertExists()
        enabled = false
        compose.waitForIdle()
        compose.onNodeWithTag("imageUpdates.update.docker.media.nginx:latest").assertIsNotEnabled()
        compose.onNodeWithTag("infra.stacks.busy").assertExists()
    }

    @Test
    fun theHeaderSaysWhatACheckLeftOutOrWhyThereIsNone() {
        var unreachable by mutableStateOf(false)
        compose.setContent {
            MyApplicationTheme {
                ImageUpdatesHeader(ImageUpdates.Report(1L, emptyList(), overLimit = 7, outdated = true), checking = false, unreachable = unreachable, onCheck = {})
            }
        }
        compose.onNodeWithText("Only the first 40 images were checked; 7 were left out.").assertExists()
        compose.onNodeWithText("An update or a pull ran since then.", substring = true).assertExists()
        unreachable = true
        compose.waitForIdle()
        compose.onNodeWithText("The host could not be asked.", substring = true).assertExists()
    }

    @Test
    fun anImageTheCheckDidNotCoverSaysWhy() {
        val report = ImageUpdates.Report(1L, listOf(status("mine:dev", State.NOT_CHECKED, "built on this host")))
        compose.setContent {
            MyApplicationTheme {
                Column { listOf(row("mine", "dev"), row("spare", "1"), row("new", "1").copy(inUse = true)).forEach { ImageUpdateLine(report, it) } }
            }
        }
        compose.onNodeWithTag("images.update.docker.mine:dev").assertTextEquals("Not checked: built on this host")
        compose.onNodeWithTag("images.update.docker.spare:1").assertTextEquals("Not checked: no container uses it")
        compose.onNodeWithTag("images.update.docker.new:1").assertTextEquals("Not checked: it was not part of the last check")
    }
}
