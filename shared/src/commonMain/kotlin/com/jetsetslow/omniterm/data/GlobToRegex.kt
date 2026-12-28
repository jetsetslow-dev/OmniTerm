package com.jetsetslow.omniterm.data

/**
 * Converts a glob (`*`/`?`) to a case-insensitive [Regex]; every other character is literal.
 * The one shared implementation for the SFTP tab's name filter and the share wildcard
 * search (which cache it by query string in the ViewModel).
 */
fun globToRegex(glob: String): Regex {
    val sb = StringBuilder()
    for (c in glob) when (c) {
        '*' -> sb.append(".*")
        '?' -> sb.append('.')
        else -> sb.append(Regex.escape(c.toString()))
    }
    return Regex(sb.toString(), RegexOption.IGNORE_CASE)
}
