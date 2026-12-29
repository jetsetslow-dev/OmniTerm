package com.jetsetslow.omniterm.ui.theme

import android.content.Context
import android.graphics.Paint
import android.graphics.Typeface
import androidx.core.content.res.ResourcesCompat
import com.jetsetslow.omniterm.shared.R

/** [OmniFonts.mono] as the platform typefaces the terminal's Canvas and text views draw with. */
object TerminalFonts {
    /** The terminal's face for a Canvas or a TextView; Android's own monospace if it cannot be read. */
    fun terminalTypeface(context: Context): Typeface =
        ResourcesCompat.getFont(context, R.font.jetbrains_mono_regular) ?: Typeface.MONOSPACE

    /** [terminalTypeface] for bold text. */
    fun terminalBoldTypeface(context: Context): Typeface =
        ResourcesCompat.getFont(context, R.font.jetbrains_mono_bold)
            ?: Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)

    /** Width and height in px of one terminal cell at [fontSizePx]. */
    fun terminalCellPx(context: Context, fontSizePx: Float): Pair<Float, Float> {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = terminalTypeface(context)
            textSize = fontSizePx
        }
        val fm = paint.fontMetrics
        return paint.measureText("M") to (fm.descent - fm.ascent)
    }
}
