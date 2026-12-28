package com.jetsetslow.omniterm.ui

import android.view.ActionMode
import android.view.Menu
import android.view.MenuItem
import android.widget.TextView

/**
 * Joins hard-wrapped rows from a full-screen app (Claude Code, vim, less) back into logical lines
 * for [Copy unwrapped]. A row joined onto the previous one is a row starting with exactly two
 * spaces (the continuation indent those apps use); the indent is dropped. Blank lines stay
 * paragraph breaks, bullet and numbered-list rows stay on their own line, and rows indented four
 * or more spaces (code) are never joined. A join inside a path/URL token adds no space; a join
 * between words adds one.
 */
internal fun unwrapCopiedTerminalText(text: String): String {
    val out = ArrayList<String>()
    var paragraphOpen = false
    var previousWasCode = false
    for (line in text.split('\n')) {
        if (line.isBlank()) {
            out.add("")
            paragraphOpen = false
            previousWasCode = false
            continue
        }
        val continuation = line.startsWith("  ") && !line.startsWith("   ")
        val stripped = if (continuation) line.substring(2) else line
        if (continuation && paragraphOpen && !previousWasCode && !startsListItem(stripped)) {
            val previous = out[out.lastIndex]
            out[out.lastIndex] = previous + joinSeparator(previous, stripped) + stripped.trimEnd()
        } else {
            out.add(line.trimEnd())
        }
        paragraphOpen = true
        previousWasCode = line.startsWith("    ") || line.startsWith("\t")
    }
    return out.joinToString("\n")
}

private fun startsListItem(line: String): Boolean {
    if (line.startsWith("• ") || line.startsWith("- ") || line.startsWith("* ") || line.startsWith("+ ")) {
        return true
    }
    var index = 0
    while (index < line.length && line[index].isDigit()) index++
    return index > 0 && index + 1 < line.length && (line[index] == '.' || line[index] == ')') && line[index + 1] == ' '
}

/** No space inside a path/URL token broken across rows; one space between ordinary words. */
private fun joinSeparator(previous: String, current: String): String {
    val previousToken = previous.substringAfterLast(' ').substringAfterLast('\t')
    val currentToken = current.substringBefore(' ').substringBefore('\t')
    val tokenChars = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789-._~:/?#@!$&'()*+,;=%"
    val brokenToken = previousToken.isNotEmpty() && currentToken.isNotEmpty() &&
        previousToken.all { it in tokenChars } && currentToken.all { it in tokenChars } &&
        (previousToken.contains('/') || currentToken.contains('/'))
    return if (brokenToken) "" else " "
}

/** The selected part of this view's text, null when nothing is selected. */
internal fun TextView.selectedText(): String? {
    val from = minOf(selectionStart, selectionEnd)
    val to = maxOf(selectionStart, selectionEnd)
    return if (from in 0 until to) text.substring(from, to) else null
}

/**
 * Adds [label] beside Copy in the menu Android shows over selected text; it hands over the selection.
 * Copy itself stays exact: joining indented rows would break a copied YAML file or script.
 */
internal fun TextView.offerSelectionAction(label: String, onSelected: (String) -> Unit) {
    customSelectionActionModeCallback = object : ActionMode.Callback {
        private var item: MenuItem? = null

        override fun onCreateActionMode(mode: ActionMode, menu: Menu): Boolean {
            val besideCopy = menu.findItem(android.R.id.copy)?.order ?: Menu.NONE
            item = menu.add(Menu.NONE, Menu.NONE, besideCopy, label).apply { setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS) }
            return true
        }

        override fun onPrepareActionMode(mode: ActionMode, menu: Menu) = false

        override fun onActionItemClicked(mode: ActionMode, clicked: MenuItem): Boolean {
            if (clicked !== item) return false
            selectedText()?.let(onSelected)
            mode.finish()
            return true
        }

        override fun onDestroyActionMode(mode: ActionMode) {
            item = null
        }
    }
}
