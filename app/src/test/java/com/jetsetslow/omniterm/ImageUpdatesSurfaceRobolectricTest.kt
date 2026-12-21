package com.jetsetslow.omniterm

import androidx.compose.foundation.layout.Column
import androidx.compose.ui.test.onNodeWithText
import com.jetsetslow.omniterm.data.ImageUpdates
import com.jetsetslow.omniterm.data.ImageUpdates.State
import com.jetsetslow.omniterm.ui.ImageUpdatesBanner
import com.jetsetslow.omniterm.ui.ImageUpdatesHeader
import com.jetsetslow.omniterm.ui.theme.MyApplicationTheme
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

        compose.onNodeWithText("1 image has an update. See Images.").assertExists()
        compose.onNodeWithText("1 image has an update").assertExists()
    }
}
