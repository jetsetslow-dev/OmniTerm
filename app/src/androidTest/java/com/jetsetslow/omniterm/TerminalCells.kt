package com.jetsetslow.omniterm

import android.app.Activity
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.theme.TerminalFonts

/** Width and height of a terminal cell in px, measured as the terminal measures it. */
internal fun terminalCellPx(activity: Activity, vm: AppViewModel): Pair<Float, Float> {
    val appScale = when (vm.textScale) {
        "small" -> 0.8f
        "large" -> 1.1f
        else -> 0.92f
    }
    return TerminalFonts.terminalCellPx(activity, vm.terminalFontSize * activity.resources.displayMetrics.scaledDensity * appScale)
}
