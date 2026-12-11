package com.jetsetslow.omniterm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The theme's tokens (palettes, type scale, shapes, spacing, motion, terminal colours) move to the
 * shared iOS code unchanged, so `ui/theme/` uses nothing Android- or JVM-only outside the two
 * platform files: Theme.kt (dynamic colour, the density) and Fonts.kt (fonts from resources).
 * Color.kt used `Math.floorMod`, which does not exist on iOS.
 */
class ThemePortabilityTest {

    private val themeDir: File = generateSequence(File("").absoluteFile) { it.parentFile }
        .map { File(it, "app/src/main/java/com/jetsetslow/omniterm/ui/theme") }
        .firstOrNull { it.isDirectory }
        ?: error("ui/theme was not found")

    /** The files that are the Android entry points. */
    private val platformFiles = setOf("Theme.kt", "Fonts.kt")

    @Test
    fun themeTokensUseNoPlatformApi() {
        val found = themeDir.listFiles { f -> f.extension == "kt" && f.name !in platformFiles }!!
            .sortedBy { it.name }
            .flatMap { file -> platformUses(file.readText()).map { "${file.name}: $it" } }
        assertTrue("Android- or JVM-only API in ui/theme:\n" + found.joinToString("\n"), found.isEmpty())
    }

    /** Negative control: the scan finds each kind of platform use. */
    @Test
    fun theScanFindsPlatformUses() {
        val planted = """
            import android.os.Build
            import java.util.Locale
            val a = R.font.public_sans_regular
            val b = Math.floorMod(3, 2)
            val c = LocalContext.current
            val d = "%.2f".format(1f)
            val e = System.currentTimeMillis()
        """.trimIndent()
        assertEquals(7, platformUses(planted).size)
        // Comments may name them: the reason a token is portable is worth writing down.
        assertEquals(0, platformUses("// Math.floorMod is JVM-only\n/* android.os.Build */").size)
    }

    companion object {
        private val forbidden = listOf(
            Regex("""\bandroid\.[a-z]"""),
            Regex("""\bjava\.[a-z]"""),
            Regex("""\bR\.(font|string|drawable|color|raw)\b"""),
            Regex("""\bMath\."""),
            Regex("""\bBuild\."""),
            Regex("""\bLocalContext\b"""),
            Regex("""\.format\("""),
            Regex("""\bSystem\."""),
        )

        fun platformUses(source: String): List<String> {
            val code = source.replace(Regex("/\\*.*?\\*/", RegexOption.DOT_MATCHES_ALL), "").replace(Regex("//[^\n]*"), "")
            return code.lines().flatMap { line -> forbidden.mapNotNull { re -> re.find(line)?.let { "${it.value} in: ${line.trim()}" } } }
        }
    }
}
