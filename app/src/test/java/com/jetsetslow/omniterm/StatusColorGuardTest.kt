package com.jetsetslow.omniterm

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Screens paint a status colour only through the theme's tokens (`OmniTheme.status`), so it stays
 * readable in every theme. About 500 places used `OmniColors.green/red/amber/cyan` or `Color.Red`
 * directly: the same neon on white as on black. Only `ui/theme/` defines colours.
 *
 * A host's status dot always shows its state; the host's own colour goes on its stripe, not on the dot.
 */
class StatusColorGuardTest {

    private val root: File = generateSequence(File("").absoluteFile) { it.parentFile }
        .map { File(it, "app/src/main/java/com/jetsetslow/omniterm") }
        .firstOrNull { it.isDirectory }
        ?: error("the app's sources were not found")

    /** Each source outside `ui/theme/`, with its comments removed. */
    private val sources: Map<String, String> = root.walkTopDown()
        .filter { it.isFile && it.extension == "kt" && !it.path.contains("/ui/theme/") }
        .associate { it.relativeTo(root).path to stripComments(it.readText()) }

    /** Comments go, their line breaks stay, so a hit's line number is the file's. */
    private fun stripComments(text: String): String =
        text.replace(Regex("/\\*.*?\\*/", RegexOption.DOT_MATCHES_ALL)) { "\n".repeat(it.value.count { c -> c == '\n' }) }
            .replace(Regex("//[^\n]*"), "")

    private val direct = listOf(
        Regex("""OmniColors\.(green|red|amber|cyan|purple|orange|textMuted|textSecondary|textPrimary|border|borderHi|cyanDim|greenDim|amberDim|redDim|purpleDim|bg[0-4])\b"""),
        Regex("""\bColor\.(Red|Green|Yellow|Cyan|Magenta|Gray|LightGray|DarkGray)\b"""),
    )

    /** A raw colour literal is a colour defined outside the theme. The code editor's syntax palette is its own theme. */
    private val rawLiteral = Regex("""\bColor\(0x[0-9A-Fa-f]{6,8}""")
    private val ownPalettes = setOf("ui/HighlightPaletteTheme.kt")

    private fun hits(pattern: Regex, skip: Set<String> = emptySet()): List<String> = sources
        .filterKeys { it !in skip }
        .flatMap { (file, text) ->
            pattern.findAll(text).map { match ->
                val line = text.substring(0, match.range.first).count { it == '\n' } + 1
                "$file:$line: ${match.value.lines().first().trim()}"
            }.toList()
        }

    @Test
    fun noScreenPaintsAStatusColourDirectly() {
        val found = direct.flatMap { hits(it) } + hits(rawLiteral, skip = ownPalettes)
        assertTrue("${found.size} direct colour uses:\n" + found.take(40).joinToString("\n"), found.isEmpty())
    }

    /**
     * A button filled with a status colour takes its text colour from the fill (`statusButtonColors`).
     * Material's default kept the theme's onPrimary: white on the neon cyan NEW SESSION was 1.5:1.
     */
    @Test
    fun buttonsFilledWithAStatusColourPickTheirTextFromTheFill() {
        val found = hits(Regex("""buttonColors\(\s*containerColor\s*=\s*OmniTheme\.status"""))
        assertTrue("status-filled buttons with default text:\n" + found.joinToString("\n"), found.isEmpty())
    }

    /**
     * Content on the primary accent is the theme's own content colour, never fixed white: white on
     * Dark's accent is 2.16:1 and on High Contrast Dark's cyan 1.25:1. The transfers count badge and
     * every in-button spinner were the last hard-coded whites in these two screens.
     */
    @Test
    fun primaryAccentContentIsNeverHardCodedWhite() {
        val found = hits(Regex("""\bColor\.White\b"""))
            .filter { it.startsWith("ui/SftpScreen.kt") || it.startsWith("ui/ToolsScreen.kt") || it.startsWith("ui/AlertsScreen.kt") }
        assertTrue("white where the theme's content colour belongs:\n" + found.joinToString("\n"), found.isEmpty())
    }

    @Test
    fun noStatusDotIsGivenAHostColour() {
        val found = hits(Regex("""\bStatusDot\((?:[^()]|\([^()]*\))*\bcolor\s*="""))
        assertTrue("status dots given a colour:\n" + found.joinToString("\n"), found.isEmpty())
    }
}
