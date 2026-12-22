package com.jetsetslow.omniterm

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * No text is smaller than the type scale's floor: `OmniTypeScale.FLOOR` is 11 sp
 * (`ui/theme/Type.kt`), yet literal sizes below it were scattered over the screens
 * (10 sp and under). A literal `fontSize` or `lineHeight` below the floor, and a
 * named size constant (`val Tag = 10.sp`, used as a font size through
 * `OmniTextSize.Tag`) below it, are therefore caught here. `letterSpacing` is
 * tracking, not a size, so its 0–2 sp values are not counted.
 *
 * The counts in [baseline] are the sites that already exist; a new one fails
 * this test, and removing one fails it until the baseline is lowered with the
 * change. Raising a site to 11 sp or more is the fix, never a baseline edit
 * that hides a new small size.
 */
class FontSizeFloorGuardTest {

    private val root: File = generateSequence(File("").absoluteFile) { it.parentFile }
        .map { File(it, "app/src/main/java/com/jetsetslow/omniterm") }
        .firstOrNull { it.isDirectory }
        ?: error("the app's sources were not found")

    /** Sub-floor literal sizes already in the tree, per file, when this guard was added. */
    private val baseline = mapOf(
        "ui/AppUi.kt" to 5,
        "ui/AuthCreateDialogs.kt" to 3,
        "ui/CodeEditor.kt" to 3,
        "ui/ComposeBuilder.kt" to 4,
        "ui/FleetScreen.kt" to 10,
        "ui/InfraScreen.kt" to 9,
        "ui/KubernetesTab.kt" to 2,
        "ui/MetricHistoryCard.kt" to 2,
        "ui/MonitorScreen.kt" to 8,
        "ui/OmniComponents.kt" to 4,
        "ui/SftpScreen.kt" to 11,
        "ui/ShellScreen.kt" to 17,
        "ui/SnmpScreen.kt" to 1,
        "ui/ToolsScreen.kt" to 15,
    )

    private val sizeParam = Regex("""\b(?:fontSize|lineHeight)\s*=\s*(\d+(?:\.\d+)?)\.sp\b""")
    private val namedSize = Regex("""\bval\s+\w+\s*=\s*(\d+(?:\.\d+)?)\.sp\b""")

    /** `path:line: text` for each sub-floor size in [sources]: each Kotlin file's text, comments removed. */
    internal fun belowFloor(sources: Map<String, String>): List<String> = sources.flatMap { (file, text) ->
        (sizeParam.findAll(text) + namedSize.findAll(text))
            .filter { it.groupValues[1].toDouble() < 11.0 }
            .map { match ->
                val line = text.substring(0, match.range.first).count { it == '\n' } + 1
                "$file:$line: ${text.lines()[line - 1].trim()}"
            }
            .toList()
    }

    private fun stripComments(text: String): String =
        text.replace(Regex("/\\*.*?\\*/", RegexOption.DOT_MATCHES_ALL)) { "\n".repeat(it.value.count { c -> c == '\n' }) }
            .replace(Regex("//[^\n]*"), "")

    @Test
    fun noNewTextSizeBelowTheFloor() {
        val sources = root.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .associate { it.relativeTo(root).path to stripComments(it.readText()) }
        val found = belowFloor(sources)
        val counts = found.groupingBy { it.substringBefore(':') }.eachCount()
        val drift = (counts.keys + baseline.keys).sorted()
            .filter { counts[it] != baseline[it] }
            .map { file -> "$file: ${counts[file] ?: 0} sub-floor sizes, baseline ${baseline[file] ?: 0}" }
        assertTrue(
            "text sizes below the 11 sp floor changed; raise new sizes to at least 11 sp, " +
                "or lower the baseline only when removing one:\n" +
                (drift.joinToString("\n") + "\n" + found.joinToString("\n")),
            drift.isEmpty(),
        )
    }

    /** The guard itself: a planted small size of either spelling is caught, and the floor itself and tracking are not. */
    @Test
    fun theGuardCatchesANewSmallSize() {
        val planted = mapOf(
            "ui/Planted.kt" to "Text(\"x\", fontSize = 10.sp)\n" +
                "val style = TextStyle(fontSize = 9.sp)\n" +
                "val copy = base.copy(lineHeight = 8.sp)\n" +
                "val Tag = 10.sp\n" +
                "Text(\"y\", fontSize = 11.sp, letterSpacing = 1.sp)\n" +
                "Text(\"z\", fontSize = 12.sp)\n",
        )
        val found = belowFloor(planted)
        assertTrue(found.joinToString(), found.size == 4 && found.all { it.startsWith("ui/Planted.kt") })
    }
}
