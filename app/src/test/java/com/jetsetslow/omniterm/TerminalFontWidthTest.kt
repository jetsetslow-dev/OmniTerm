package com.jetsetslow.omniterm

import com.jetsetslow.omniterm.data.term.UnicodeWidthTable
import org.junit.Assert.assertTrue
import org.junit.Test
import java.awt.Font
import java.awt.font.FontRenderContext
import java.awt.geom.AffineTransform
import java.io.File
import kotlin.math.abs

class TerminalFontWidthTest {
    private val frc = FontRenderContext(AffineTransform(), true, true)

    private fun loadFont(name: String): Font {
        val candidates = listOf(
            File("src/main/res/font/$name"),
            File("app/src/main/res/font/$name"),
        )
        val file = candidates.firstOrNull { it.isFile }
            ?: error("font not found: $name (cwd=${File(".").absolutePath})")
        return Font.createFont(Font.TRUETYPE_FONT, file).deriveFont(14f)
    }

    private fun advance(font: Font, ch: String): Double =
        font.getStringBounds(ch, frc).width

    @Test
    fun jetbrainsMonoCellWidthsMatchTerminalWidthTable() {
        val regular = loadFont("jetbrains_mono_regular.ttf")
        val bold = loadFont("jetbrains_mono_bold.ttf")
        val mWidth = advance(regular, "M")
        assertTrue("M width must be positive", mWidth > 0.0)
        val mBold = advance(bold, "M")
        assertTrue("bold M width must be positive", mBold > 0.0)

        val singleCell = linkedMapOf(
            "ASCII A" to "A",
            "ASCII space" to " ",
            "ASCII tilde" to "~",
            "box horizontal" to "\u2500",
            "box vertical" to "\u2502",
            "box corner" to "\u256D",
            "block full" to "\u2588",
            "block light shade" to "\u2591",
            "block upper half" to "\u2580",
            "powerline arrow" to "\uE0B0",
            "powerline branch" to "\uE0A0",
        )
        val wide = linkedMapOf(
            "CJK" to "\u4E2D",
            "hiragana" to "\u3042",
            "emoji" to "\uD83D\uDE00",
        )

        val failures = mutableListOf<String>()
        for ((label, ch) in singleCell) {
            val cp = ch.codePointAt(0)
            val tableWidth = if (UnicodeWidthTable.isWide(cp)) 2 else 1
            if (tableWidth != 1) {
                failures += "$label: width table says $tableWidth, expected 1"
                continue
            }
            val a = advance(regular, ch)
            val b = advance(bold, ch)
            if (abs(a - mWidth) > 0.5) failures += "$label: regular advance $a != M $mWidth"
            if (abs(b - mBold) > 0.5) failures += "$label: bold advance $b != M $mBold"
            if (!regular.canDisplay(cp)) failures += "$label: JetBrains Mono regular missing glyph"
            if (!bold.canDisplay(cp)) failures += "$label: JetBrains Mono bold missing glyph"
        }
        for ((label, ch) in wide) {
            val cp = ch.codePointAt(0)
            val tableWidth = if (UnicodeWidthTable.isWide(cp)) 2 else 1
            if (tableWidth != 2) {
                failures += "$label: width table says $tableWidth, expected 2"
                continue
            }
            val a = advance(regular, ch)
            if (a > mWidth * 2.0 + 0.5) failures += "$label: regular advance $a > 2*M ${mWidth * 2.0}"
        }

        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }
}
