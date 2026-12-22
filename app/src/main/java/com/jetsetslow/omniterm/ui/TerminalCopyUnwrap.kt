package com.jetsetslow.omniterm.ui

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
