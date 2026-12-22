package com.jetsetslow.omniterm

import android.app.Activity
import android.graphics.Paint
import android.graphics.Typeface
import com.jetsetslow.omniterm.ui.AppViewModel

/** Width and height of a terminal cell in px: the metrics `PaneTerminalContent` derives. */
internal fun terminalCellPx(activity: Activity, vm: AppViewModel): Pair<Float, Float> {
    val metrics = activity.resources.displayMetrics
    val appScale = when (vm.textScale) {
        "small" -> 0.8f
        "large" -> 1.1f
        else -> 0.92f
    }
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.MONOSPACE
        textSize = vm.terminalFontSize * metrics.scaledDensity * appScale
    }
    val fm = paint.fontMetrics
    return paint.measureText("M") to (fm.descent - fm.ascent)
}
