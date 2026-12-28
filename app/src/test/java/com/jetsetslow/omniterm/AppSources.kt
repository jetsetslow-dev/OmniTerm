package com.jetsetslow.omniterm

import java.io.File

/** The app's own Kotlin sources, for a test that checks a rule no running code can show. */
internal fun appSources(): File = generateSequence(File("").absoluteFile) { it.parentFile }
    .map { File(it, "app/src/main/java/com/jetsetslow/omniterm") }
    .firstOrNull { it.isDirectory }
    ?: error("the app's sources were not found")

internal fun sharedSources(): File = generateSequence(File("").absoluteFile) { it.parentFile }
    .map { File(it, "shared/src/commonMain/kotlin/com/jetsetslow/omniterm") }
    .firstOrNull { it.isDirectory }
    ?: error("the shared sources were not found")

/**
 * Comments go, their line breaks stay, so a hit's line number is the file's. Strings are kept and
 * skipped over, so a wildcard MIME type in quotes or a URL's `//` is not read as a comment.
 */
internal fun stripComments(text: String): String {
    val out = StringBuilder(text.length)
    var i = 0
    fun copyQuoted(quote: Char) { // a "string" or 'c'har on one line, with its escapes
        var j = i + 1
        while (j < text.length && text[j] != quote && text[j] != '\n') j += if (text[j] == '\\') 2 else 1
        j = minOf(j + 1, text.length)
        out.append(text, i, j)
        i = j
    }
    while (i < text.length) {
        when {
            text.startsWith("\"\"\"", i) -> {
                val end = text.indexOf("\"\"\"", i + 3).let { if (it < 0) text.length else it + 3 }
                out.append(text, i, end)
                i = end
            }
            text[i] == '"' || text[i] == '\'' -> copyQuoted(text[i])
            text.startsWith("//", i) -> i = text.indexOf('\n', i).let { if (it < 0) text.length else it }
            text.startsWith("/*", i) -> {
                val end = text.indexOf("*/", i + 2).let { if (it < 0) text.length else it + 2 }
                repeat(text.substring(i, end).count { it == '\n' }) { out.append('\n') }
                i = end
            }
            else -> out.append(text[i++])
        }
    }
    return out.toString()
}
