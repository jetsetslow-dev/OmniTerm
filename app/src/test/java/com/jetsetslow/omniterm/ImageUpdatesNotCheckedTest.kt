package com.jetsetslow.omniterm

import com.jetsetslow.omniterm.data.ImageUpdates
import org.junit.Assert.assertEquals
import org.junit.Test

class ImageUpdatesNotCheckedTest {
    @Test
    fun everyUncheckedReportBranchKeepsItsImageDisplayAndReason() {
        val images = listOf(
            ImageUpdates.Local("docker", "nginx@sha256:old", setOf("sha256:old")),
            ImageUpdates.Local("docker", "gone:latest", null, missing = true),
            ImageUpdates.Local("docker", "mine:latest", emptySet()),
            ImageUpdates.Local("docker", "failed:latest", setOf("sha256:old")),
            ImageUpdates.Local("docker", "unchecked:latest", setOf("sha256:old")),
        )
        val report = ImageUpdates.report(
            ImageUpdates.Listing(images, curl = true),
            mapOf("docker.io/library/failed:latest" to ImageUpdates.Remote.Failed("registry unavailable")),
            now = 123L,
        )

        assertEquals(123L, report.checkedAt)
        assertEquals(
            listOf(
                ImageUpdates.Status(
                    "docker", "nginx@sha256:old", "nginx@sha256:old",
                    ImageUpdates.State.NOT_CHECKED, "pinned to a digest",
                ),
                ImageUpdates.Status(
                    "docker", "gone:latest", "gone:latest",
                    ImageUpdates.State.NOT_CHECKED, "the image is no longer on this host",
                ),
                ImageUpdates.Status(
                    "docker", "mine:latest", "mine:latest",
                    ImageUpdates.State.NOT_CHECKED, "built on this host",
                ),
                ImageUpdates.Status(
                    "docker", "failed:latest", "failed:latest",
                    ImageUpdates.State.NOT_CHECKED, "registry unavailable",
                ),
                ImageUpdates.Status(
                    "docker", "unchecked:latest", "unchecked:latest",
                    ImageUpdates.State.NOT_CHECKED, "more than 40 images; not asked",
                ),
            ),
            report.images,
        )
    }
}
