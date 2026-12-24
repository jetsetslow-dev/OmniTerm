package com.jetsetslow.omniterm

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import kotlin.math.abs

/** Whether two solid colours are the same to the eye. */
internal fun near(a: Color, b: Color) =
    abs(a.red - b.red) < 0.02f && abs(a.green - b.green) < 0.02f && abs(a.blue - b.blue) < 0.02f && a.alpha > 0.98f

/**
 * The scroll arrows drawn in the sideways [row], in root pixels, found by their [arrowColor], and those of the row's
 * visible buttons they lie on. No arrow (null) means the whole row fits.
 */
internal fun ComposeContentTestRule.buttonsUnderScrollArrows(row: SemanticsMatcher, arrowColor: Color): Pair<Rect?, List<Rect>> {
    val node = onNode(row, useUnmergedTree = true)
    val at = node.fetchSemanticsNode().boundsInRoot
    val pixels = node.captureToImage().toPixelMap()
    var arrows: Rect? = null
    for (x in 0 until pixels.width) {
        val ys = (0 until pixels.height).filter { near(pixels[x, it], arrowColor) }
        // A filled column, not the edge of a letter that happens to have the colour.
        if (ys.size < 8 * density.density) continue
        val column = Rect(at.left + x, at.top + ys.first(), at.left + x + 1, at.top + ys.last() + 1)
        arrows = arrows?.let {
            Rect(it.left, minOf(it.top, column.top), column.right, maxOf(it.bottom, column.bottom))
        } ?: column
    }
    val buttons = onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.OnClick) and hasAnyAncestor(row), useUnmergedTree = true)
        .fetchSemanticsNodes().map { it.boundsInRoot }.filter { it.width > 0f && it.height > 0f }
    check(buttons.isNotEmpty()) { "no button of the row is in sight" }
    return arrows to buttons.filter { button -> arrows?.overlaps(button) == true }
}
