package com.jetsetslow.omniterm.data.shares

/**
 * Strict base64 decode of [encoded] (whitespace ignored, as line-wrapped encoder output has
 * it), or null when the text is not canonical padded base64. This is the byte-exact leg of the
 * sudo editor read: the host base64-encodes the file so the exec channel's lossy String decode
 * can never mangle bytes before [decodeUtf8Strict] judges them — a Latin-1 or binary file then
 * refuses at open instead of opening as replacement characters and being written back corrupted.
 * Hand-rolled because `java.util.Base64` needs API 26 and the app supports 24.
 */
fun decodeBase64Strict(encoded: String): ByteArray? {
    val clean = encoded.filterNot { it == '\n' || it == '\r' || it == '\t' || it == ' ' }
    if (clean.isEmpty()) return ByteArray(0)
    if (clean.length % 4 != 0) return null
    val padding = clean.takeLastWhile { it == '=' }.length
    if (padding > 2) return null
    fun valueOf(c: Char): Int = when (c) {
        in 'A'..'Z' -> c - 'A'
        in 'a'..'z' -> c - 'a' + 26
        in '0'..'9' -> c - '0' + 52
        '+' -> 62
        '/' -> 63
        else -> -1
    }
    val out = ByteArray(clean.length / 4 * 3)
    var outIndex = 0
    var index = 0
    while (index < clean.length) {
        val lastGroup = index + 4 == clean.length
        val a = valueOf(clean[index])
        val b = valueOf(clean[index + 1])
        val cPadding = lastGroup && padding == 2
        val dPadding = lastGroup && padding >= 1
        val c = if (cPadding) 0 else valueOf(clean[index + 2])
        val d = if (dPadding) 0 else valueOf(clean[index + 3])
        if (a < 0 || b < 0 || c < 0 || d < 0) return null
        if (!lastGroup && (clean[index + 2] == '=' || clean[index + 3] == '=')) return null
        out[outIndex++] = ((a shl 2) or (b shr 4)).toByte()
        if (!cPadding) out[outIndex++] = (((b and 15) shl 4) or (c shr 2)).toByte()
        if (!dPadding) out[outIndex++] = (((c and 3) shl 6) or d).toByte()
        index += 4
    }
    return out.copyOf(outIndex)
}
