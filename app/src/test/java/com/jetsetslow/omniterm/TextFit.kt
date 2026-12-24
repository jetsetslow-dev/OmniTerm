package com.jetsetslow.omniterm

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.TextLayoutResult

/** How every text under this node was laid out. */
internal fun SemanticsNode.textLayouts(): List<TextLayoutResult> {
    val own = mutableListOf<TextLayoutResult>()
    val laidOut = config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(own) == true
    return (if (laidOut) own else emptyList<TextLayoutResult>()) + children.flatMap { it.textLayouts() }
}

/** Text really cut: a line ends in an ellipsis, or the text runs past its height. (hasVisualOverflow alone also trips on a fitting middle-ellipsis chip.) */
internal fun TextLayoutResult.isCut() = didOverflowHeight || (0 until lineCount).any { isLineEllipsized(it) }

/** A line is wider than the space the text got. (didOverflowWidth compares the paragraph's limit instead, so it is true for a short text in a wide row.) */
internal fun TextLayoutResult.runsPastItsWidth() = (0 until lineCount).any { getLineRight(it) - getLineLeft(it) > size.width + 1 }

/** A line ends in the middle of a word, because the text got less width than its longest word needs. */
internal fun TextLayoutResult.splitsAWord(): Boolean {
    val text = layoutInput.text.text
    return (0 until lineCount - 1).any { line ->
        val end = getLineEnd(line)
        end in 1 until text.length && text[end - 1].isLetterOrDigit() && text[end].isLetterOrDigit()
    }
}
