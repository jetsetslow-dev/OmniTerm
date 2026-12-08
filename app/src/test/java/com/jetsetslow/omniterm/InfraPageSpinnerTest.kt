package com.jetsetslow.omniterm

import com.jetsetslow.omniterm.ui.infraPageWaits
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Containers' lists wait on a spinner only while the list a page shows is empty: on a host running
 * no containers, a reload left Images, Volumes and Networks for a spinner each time and lost their
 * scroll (found by the crash fix unit on the runtime fixtures, `E2eImageTagsTest`).
 */
class InfraPageSpinnerTest {
    private val none = emptyList<Any>()
    private val some = listOf(Any())

    @Test
    fun aReloadKeepsAPageThatHasItsListWhileTheContainersAreNone() {
        for (page in 2..4) assertFalse("page $page", infraPageWaits(page, loading = true, containers = none, images = some, volumes = some, networks = some))
    }

    @Test
    fun aPageWithNothingYetWaitsAndNothingWaitsOnceLoaded() {
        assertTrue(infraPageWaits(0, loading = true, containers = none, images = some, volumes = some, networks = some))
        assertTrue(infraPageWaits(2, loading = true, containers = some, images = none, volumes = some, networks = some))
        assertFalse(infraPageWaits(0, loading = false, containers = none, images = none, volumes = none, networks = none))
    }
}
