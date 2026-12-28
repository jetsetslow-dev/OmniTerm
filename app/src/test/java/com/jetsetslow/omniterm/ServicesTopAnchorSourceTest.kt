package com.jetsetslow.omniterm

import com.google.common.truth.Truth.assertWithMessage
import java.io.File
import org.junit.Test

/**
 * Services re-sort must return the list to the top (U5-2): like Processes,
 * the Services LazyColumn needs a top-anchored state keyed by the name order.
 */
class ServicesTopAnchorSourceTest {

    private val root: File = generateSequence(File("").absoluteFile) { it.parentFile }
        .map { File(it, "app/src/main/java/com/jetsetslow/omniterm") }
        .firstOrNull { it.isDirectory }
        ?: error("the app's sources were not found")

    @Test
    fun servicesListUsesTopAnchoredState() {
        val source = File(root, "ui/MonitorScreen.kt").readText()
        val start = source.indexOf("fun ServicesTab(")
        val end = source.indexOf("fun LogsTab(")
        val block = source.substring(start, end)
        assertWithMessage("ServicesTab list is missing rememberTopAnchoredLazyListState")
            .that(block.contains("rememberTopAnchoredLazyListState("))
            .isTrue()
    }
}
