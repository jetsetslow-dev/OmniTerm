package com.jetsetslow.omniterm

import com.google.common.truth.Truth.assertWithMessage
import java.io.File
import org.junit.Test

/**
 * Every Hosts filter is part of the list's top-anchor order (U5-7):
 * rememberTopAnchoredLazyListState returns to the top on a new order, and the
 * status/tag chips joined the filter panel after groups, so a status or tag
 * change while scrolled down must anchor the same way a group change does.
 */
class HostsFilterTopAnchorSourceTest {

    private val root: File = generateSequence(File("").absoluteFile) { it.parentFile }
        .map { File(it, "app/src/main/java/com/jetsetslow/omniterm") }
        .firstOrNull { it.isDirectory }
        ?: error("the app's sources were not found")

    @Test
    fun statusAndTagFiltersAreInTheTopAnchorOrder() {
        val appUi = File(root, "ui/AppUi.kt").readText()
        val anchor = appUi.indexOf("rememberTopAnchoredLazyListState(")
        val order = appUi.substring(anchor, appUi.indexOf("keys = filteredList.map { it.id }", anchor))
        for (chip in listOf("serversStatusChip", "selectedTagChips", "serversTagsMatchAll", "selectedGroupChips", "serverSearchText")) {
            assertWithMessage("hosts list order misses $chip:\n$order").that(order.contains(chip)).isTrue()
        }
    }
}
