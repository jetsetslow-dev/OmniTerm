package com.jetsetslow.omniterm

import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test
import java.io.File

/**
 * A device suite that keeps pictures turns OmniTerm's screenshot block off and back on through
 * `allowE2eScreenshots` and `blockE2eScreenshots` (androidTest's E2eScreenshots.kt), which wait for
 * the window to change. Three suites had their own copies: two wrote the setting to the database
 * and never waited for the window, so a picture could still be black.
 */
class E2eScreenshotBlockStaysSharedTest {
    private val suites = generateSequence(File("").absoluteFile) { it.parentFile }
        .map { File(it, "app/src/androidTest/java").takeIf(File::isDirectory) ?: File(it, "src/androidTest/java") }
        .first { it.isDirectory }

    @Test
    fun onlyTheSharedHelperTogglesTheScreenshotBlock() {
        val toggles = Regex("""saveFlagSecureToggle\(|"flag_secure"""")
        val found = suites.walkTopDown()
            .filter { it.isFile && it.extension == "kt" && toggles.containsMatchIn(it.readText()) }
            .map { it.name }
            .toList()
        // E2eLabSeedTest seeds a lab phone with the block off for good, on purpose.
        assertWithMessage("device suites that toggle the screenshot block themselves")
            .that(found).containsExactly("E2eScreenshots.kt", "E2eLabSeedTest.kt")
    }
}
