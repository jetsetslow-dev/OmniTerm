package com.jetsetslow.omniterm

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.data.SimDockerImage
import com.jetsetslow.omniterm.data.SimDockerNetwork
import com.jetsetslow.omniterm.data.SimDockerVolume
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.ImageList
import com.jetsetslow.omniterm.ui.InfraSectionPicker
import com.jetsetslow.omniterm.ui.NetworkList
import com.jetsetslow.omniterm.ui.OmniSection
import com.jetsetslow.omniterm.ui.VolumeList
import com.jetsetslow.omniterm.ui.theme.MyApplicationTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeFalse
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Infra's navigation and container list rows: the sections are one menu with the rest of them
 * inside, Prune is offered only when the list has something, counts are plurals, and Remove and
 * Prune still ask first (Remove stays enabled on an in-use row, which the runtime refuses itself).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w320dp-h800dp")
class InfraScreenRobolectricTest {
    @get:Rule val compose = createComposeRule()
    private val store = ViewModelStore()
    private lateinit var model: AppViewModel

    @Before
    fun setUp() {
        assumeFalse(
            "Robolectric native runtime is not available on Linux aarch64 hosts.",
            System.getProperty("os.name").equals("Linux", ignoreCase = true) &&
                System.getProperty("os.arch").equals("aarch64", ignoreCase = true),
        )
        model = AppViewModel(ApplicationProvider.getApplicationContext<Application>()).also { store.put("test", it) }
    }

    @After
    fun tearDown() = store.clear()

    private val sections = listOf(
        OmniSection("Ansible", "infra.section.ansible"),
        OmniSection("Containers", "infra.section.containers"),
        OmniSection("Kubernetes", "infra.section.kubernetes"),
        OmniSection("Terraform", "infra.section.terraform"),
    )

    /** One section is on screen; all four are in its menu, and picking one closes it on the new label. */
    @Test
    fun theSectionsAreOneMenu() {
        var selected by mutableStateOf(0)
        var picked = -1
        compose.setContent {
            MyApplicationTheme { InfraSectionPicker(sections, selected, onSelect = { selected = it; picked = it }) }
        }
        compose.onNodeWithTag("infra.section.picker").assertTextEquals("Ansible")
        sections.forEach { compose.onNodeWithTag(it.testTag).assertDoesNotExist() }
        compose.onNodeWithTag("infra.section.picker").performClick()
        compose.waitForIdle()
        sections.forEach { compose.onNodeWithTag(it.testTag).assertExists() }
        compose.onNodeWithTag("infra.section.terraform").performClick()
        compose.waitForIdle()
        assertEquals(3, picked)
        compose.onNodeWithTag("infra.section.picker").assertTextEquals("Terraform")
        compose.onAllNodesWithTag("infra.section.terraform").assertCountEquals(0)
    }

    private fun image(tag: String, inUse: Boolean = false) =
        SimDockerImage(id = "sha256:$tag", repository = "nginx", tag = tag, size = "", created = "", inUse = inUse)

    @Test
    fun imagesOfferPruneOnlyWhenThereAreImagesAndAskBeforePruning() {
        var images by mutableStateOf(emptyList<SimDockerImage>())
        compose.setContent { MyApplicationTheme { ImageList(model, images) } }
        compose.onNodeWithText("Prune Unused").assertDoesNotExist()
        images = listOf(image("latest"))
        compose.waitForIdle()
        compose.onNodeWithText("Prune Unused").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Prune Unused Images?").assertExists()
        compose.onNodeWithText("Cancel").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Prune Unused Images?").assertDoesNotExist()
    }

    @Test
    fun volumesOfferPruneOnlyWhenThereAreVolumes() {
        var volumes by mutableStateOf(emptyList<SimDockerVolume>())
        compose.setContent { MyApplicationTheme { VolumeList(model, volumes) } }
        compose.onNodeWithText("Prune Unused").assertDoesNotExist()
        volumes = listOf(SimDockerVolume(name = "data", driver = "local", mountpoint = "/var/lib/docker/volumes/data"))
        compose.waitForIdle()
        compose.onNodeWithText("Prune Unused").assertExists()
    }

    @Test
    fun networksOfferPruneOnlyWhenThereAreNetworksAndCountTheirContainers() {
        var networks by mutableStateOf(emptyList<SimDockerNetwork>())
        compose.setContent { MyApplicationTheme { NetworkList(model, networks) } }
        compose.onNodeWithText("Prune Unused").assertDoesNotExist()
        networks = listOf(
            SimDockerNetwork(id = "aaaaaaaaaaaa", name = "one", driver = "bridge", containerCount = 1),
            SimDockerNetwork(id = "bbbbbbbbbbbb", name = "two", driver = "bridge", containerCount = 2),
        )
        compose.waitForIdle()
        compose.onNodeWithText("Prune Unused").assertExists()
        compose.onNodeWithText("1 container").assertExists()
        compose.onNodeWithText("2 containers").assertExists()
    }

    /** Each runtime's default network is not removable; a custom network on either runtime is. */
    @Test
    fun networksHideRemoveForTheDefaultNetworkOfTheirRuntime() {
        compose.setContent {
            MyApplicationTheme {
                NetworkList(
                    model,
                    listOf(
                        SimDockerNetwork(id = "aaaaaaaaaaaa", name = "podman", driver = "bridge", runtime = "podman"),
                        SimDockerNetwork(id = "bbbbbbbbbbbb", name = "bridge", driver = "bridge", runtime = "docker"),
                        SimDockerNetwork(id = "cccccccccccc", name = "custom", driver = "bridge", runtime = "podman"),
                    ),
                )
            }
        }
        compose.waitForIdle()
        compose.onAllNodesWithText("Remove").assertCountEquals(1)
    }

    /** The in-use badge stays, Remove is not blocked for it (the runtime refuses), and Remove asks first. */
    @Test
    fun removingAnImageStillAsksWhileItIsInUse() {
        compose.setContent { MyApplicationTheme { ImageList(model, listOf(image("latest", inUse = true))) } }
        compose.onNodeWithText("In Use").assertExists()
        compose.onNodeWithTag("images.remove.docker.nginx:latest").assertIsEnabled()
        compose.onNodeWithTag("images.remove.docker.nginx:latest").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Remove Image?").assertExists()
        compose.onNodeWithText("Cancel").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Remove Image?").assertDoesNotExist()
    }

    /** Same rule for volumes: the badge stays, Remove is not blocked, and it asks first. */
    @Test
    fun removingAVolumeStillAsksWhileItIsInUse() {
        val volume = SimDockerVolume(name = "data", driver = "local", mountpoint = "/var/lib/docker/volumes/data", inUse = true)
        compose.setContent { MyApplicationTheme { VolumeList(model, listOf(volume)) } }
        compose.onNodeWithText("In Use").assertExists()
        compose.onNodeWithText("Remove").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Remove Volume?").assertExists()
        compose.onNodeWithText("Cancel").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Remove Volume?").assertDoesNotExist()
    }
}
