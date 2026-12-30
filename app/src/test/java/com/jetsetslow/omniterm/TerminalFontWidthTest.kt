package com.jetsetslow.omniterm

import com.jetsetslow.omniterm.data.term.UnicodeWidthTable
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.awt.Font
import java.awt.font.FontRenderContext
import java.awt.geom.AffineTransform
import java.io.File
import kotlin.math.abs

/**
 * The terminal's bundled face against the emulator's width table: every character a terminal program
 * draws frames, bars and text with is in the font and exactly one cell wide, regular and bold.
 * Characters the font lacks (CJK, emoji, braille) come from Android's fonts, each centred in the cells
 * the table gives it.
 */
class TerminalFontWidthTest {
    private val context = FontRenderContext(AffineTransform(), true, true)

    private fun font(name: String): Font {
        val file = listOf(File("../shared/src/androidMain/res/font/$name"), File("shared/src/androidMain/res/font/$name")).first { it.isFile }
        return Font.createFont(Font.TRUETYPE_FONT, file).deriveFont(1000f)
    }

    private fun Font.advance(codePoint: Int): Double =
        getStringBounds(String(Character.toChars(codePoint)), context).width

    private val oneCell = mapOf(
        "ASCII" to (0x20..0x7E),
        "Latin-1" to (0xA0..0xFF) - 0xAD, // the soft hyphen draws nothing
        "Greek" to (0x391..0x3C9) - 0x3A2, // unassigned
        "Cyrillic" to (0x410..0x44F),
        "box drawing" to (0x2500..0x257F),
        "block elements" to (0x2580..0x259F),
        "Powerline" to (0xE0A0..0xE0A2) + (0xE0B0..0xE0B3),
    )

    @Test
    fun everyFrameBarAndTextCharacterIsOneCellWide() {
        val bad = listOf("jetbrains_mono_regular.ttf", "jetbrains_mono_bold.ttf").flatMap { name ->
            val font = font(name)
            val cell = font.advance('M'.code)
            assertEquals("$name: regular and bold share the grid", 600.0, cell, 0.5)
            oneCell.flatMap { (range, codePoints) ->
                codePoints.mapNotNull { c ->
                    val label = "$name, $range U+%04X".format(c)
                    when {
                        UnicodeWidthTable.isWide(c) -> "$label: two cells in the width table"
                        !font.canDisplay(c) -> "$label: not in the font"
                        abs(font.advance(c) - cell) > 0.5 -> "$label: ${font.advance(c)} wide, a cell is $cell"
                        else -> null
                    }
                }
            }
        }
        assertTrue(bad.joinToString("\n"), bad.isEmpty())
    }
}
