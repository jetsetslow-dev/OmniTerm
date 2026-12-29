package com.jetsetslow.omniterm.data

/**
 * The ASCII form of a host name that DNS and certificates use ("bücher.de" is "xn--bcher-kva.de"),
 * or null when it has none. An ASCII label stays as typed.
 */
internal expect fun asciiHostName(name: String): String?

/**
 * [asciiHostName] for platforms without `java.net.IDN`: RFC 3490 with the Punycode of RFC 3492.
 * [compatibilityForm] is the platform's Unicode normalization form KC. It does not refuse the
 * characters RFC 3454 prohibits (a DNS server has no such name to answer for), nor those newer than
 * Unicode 3.2, such as emoji.
 */
internal fun plainAsciiHostName(name: String, compatibilityForm: (String) -> String): String? {
    val labels = name.split('.', '\u3002', '\uFF0E', '\uFF61').map { label ->
        if (label.all { it.code < 0x80 }) return@map label
        val prepared = compatibilityForm(foldCase(compatibilityForm(label)))
        when {
            prepared.all { it.code < 0x80 } -> prepared
            prepared.startsWith(ACE_PREFIX) -> return null
            else -> ACE_PREFIX + (punycode(prepared) ?: return null)
        }
    }
    val named = if (labels.last().isEmpty()) labels.dropLast(1) else labels
    return if (named.all { it.length in 1..MAX_LABEL }) labels.joinToString(".") else null
}

private const val ACE_PREFIX = "xn--"
private const val MAX_LABEL = 63

/** Lower case, with the two common letters whose folded form is another one. */
private fun foldCase(label: String) = label.lowercase().replace("ß", "ss").replace('ς', 'σ')

// The parameters RFC 3492 section 5 sets for host names.
private const val BASE = 36
private const val T_MIN = 1
private const val T_MAX = 26
private const val SKEW = 38
private const val DAMP = 700
private const val INITIAL_BIAS = 72
private const val INITIAL_N = 0x80

/** RFC 3492 section 6.3, or null when the label is too long to encode. */
private fun punycode(label: String): String? {
    val points = codePoints(label)
    val basic = points.filter { it < INITIAL_N }
    val out = StringBuilder()
    basic.forEach { out.append(it.toChar()) }
    if (basic.isNotEmpty()) out.append('-')
    var n = INITIAL_N
    var delta = 0L
    var bias = INITIAL_BIAS
    var handled = basic.size
    while (handled < points.size) {
        val next = points.filter { it >= n }.min()
        delta += (next - n).toLong() * (handled + 1)
        n = next
        for (point in points) {
            if (point < n) delta++
            if (delta > Int.MAX_VALUE) return null
            if (point != n) continue
            appendVariableLength(out, delta.toInt(), bias)
            bias = adaptedBias(delta.toInt(), handled + 1, first = handled == basic.size)
            delta = 0
            handled++
        }
        delta++
        n++
    }
    return out.toString()
}

private fun codePoints(text: String): List<Int> = buildList {
    var i = 0
    while (i < text.length) {
        val high = text[i++]
        if (high.isHighSurrogate() && i < text.length && text[i].isLowSurrogate()) {
            add(0x10000 + ((high.code - 0xD800) shl 10) + (text[i++].code - 0xDC00))
        } else {
            add(high.code)
        }
    }
}

private fun appendVariableLength(out: StringBuilder, delta: Int, bias: Int) {
    var q = delta
    var k = BASE
    while (true) {
        val threshold = (k - bias).coerceIn(T_MIN, T_MAX)
        if (q < threshold) break
        out.append(digit(threshold + (q - threshold) % (BASE - threshold)))
        q = (q - threshold) / (BASE - threshold)
        k += BASE
    }
    out.append(digit(q))
}

private fun digit(value: Int): Char = if (value < 26) 'a' + value else '0' + (value - 26)

private fun adaptedBias(delta: Int, points: Int, first: Boolean): Int {
    var rest = if (first) delta / DAMP else delta / 2
    rest += rest / points
    var k = 0
    while (rest > (BASE - T_MIN) * T_MAX / 2) {
        rest /= BASE - T_MIN
        k += BASE
    }
    return k + (BASE - T_MIN + 1) * rest / (rest + SKEW)
}
