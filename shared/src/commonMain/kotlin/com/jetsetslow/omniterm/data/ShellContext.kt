package com.jetsetslow.omniterm.data

/** Where in a script a value would land: what [ScriptParams] must escape it for. */
internal enum class ShellContext {
    Plain,
    Double,
    Single,

    /** A here-document, backticks, arithmetic, a comment, or anything not followed for certain. */
    Unsure;

    companion object {
        private val CASE = Regex("""\bcase\b""")
        private val HEREDOC = Regex("""<<-?[ \t]*(['"]?)([^\s'"<>|&;()]+)\1""")

        /** The context right after [script], read as sh or bash reads it. */
        fun posix(script: String): ShellContext {
            // The quotes and substitutions open at this point, innermost last.
            val open = ArrayDeque<Char>()
            val heredocs = ArrayDeque<String>()
            var i = 0
            fun at(text: String) = script.startsWith(text, i)
            while (i < script.length) {
                val c = script[i]
                when (open.lastOrNull()) {
                    '\'' -> if (c == '\'') open.removeLast()
                    // $'…', `…`, ${…} inside "…" and $((…)): followed only as far as their end.
                    'E' -> if (c == '\\') i++ else if (c == '\'') open.removeLast()
                    '`' -> if (c == '\\') i++ else if (c == '`') open.removeLast()
                    '{', 'A' -> return Unsure
                    '"' -> when {
                        c == '\\' -> i++
                        c == '"' -> open.removeLast()
                        c == '`' -> open.addLast('`')
                        at("$((") -> open.addLast('A')
                        at("$(") -> { open.addLast('('); i++ }
                        at("\${") -> open.addLast('{')
                    }
                    else -> when {
                        c == '\\' -> i++
                        at("$'") -> { open.addLast('E'); i++ }
                        c == '\'' || c == '"' || c == '`' -> open.addLast(c)
                        at("$((") || at("((") -> open.addLast('A')
                        c == '(' -> open.addLast('(')
                        c == ')' -> if (open.isNotEmpty()) open.removeLast()
                        c == '#' && (i == 0 || script[i - 1] in " \t\n;&|(") -> {
                            val end = script.indexOf('\n', i)
                            if (end < 0) return Unsure
                            i = end - 1
                        }
                        at("<<<") -> i += 2
                        at("<<") -> {
                            val word = HEREDOC.matchAt(script, i) ?: return Unsure
                            heredocs.addLast(word.groupValues[2])
                            i = word.range.last
                        }
                        c == '\n' && heredocs.isNotEmpty() -> {
                            i = afterHeredocs(script, i + 1, heredocs)
                            if (i < 0) return Unsure
                            heredocs.clear()
                            continue
                        }
                    }
                }
                i++
            }
            // A `case` pattern's lone ")" looks like the end of the substitution around it.
            if (CASE.containsMatchIn(script) && "$(" in script) return Unsure
            return when (open.lastOrNull()) {
                null, '(' -> if (i > script.length) Unsure else Plain
                '\'' -> Single
                '"' -> if (i > script.length) Unsure else Double
                else -> Unsure
            }
        }

        /** Where the line after the last of the [ends] starts, or -1 while one of them is still open. */
        private fun afterHeredocs(script: String, from: Int, ends: Collection<String>): Int {
            var start = from
            for (word in ends) {
                while (true) {
                    val end = script.indexOf('\n', start)
                    if (end < 0) return -1
                    val line = script.substring(start, end)
                    start = end + 1
                    if (line.trimStart('\t') == word) break
                }
            }
            return start
        }

        /** The context right after [script] on its last line, as cmd and PowerShell both read it. */
        fun windows(script: String): ShellContext {
            val line = script.substringAfterLast('\n')
            if (line.count { it == '"' } % 2 == 1) return Double
            return if (line.count { it == '\'' } % 2 == 1) Single else Plain
        }
    }
}
