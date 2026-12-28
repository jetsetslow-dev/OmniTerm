package com.jetsetslow.omniterm.data.term

internal expect class IdentityHashMap<K, V>() : MutableMap<K, V>

internal expect fun codePointToString(codePoint: Int): String
internal expect fun charCount(codePoint: Int): Int
internal expect fun isCombiningMarkCategory(codePoint: Int): Boolean

internal fun isCombiningMark(codePoint: Int): Boolean {
    if (codePoint == 0x00AD || codePoint == 0x061C ||
        codePoint in 0x1160..0x11FF || codePoint in 0x200B..0x200F ||
        codePoint in 0x202A..0x202E || codePoint in 0x2060..0x206F ||
        codePoint == 0xFEFF || codePoint == 0x200D ||
        codePoint in 0x1F3FB..0x1F3FF || codePoint in 0xE0020..0xE007F ||
        codePoint in 0xFE00..0xFE0F || codePoint in 0xE0100..0xE01EF
    ) return true
    return isCombiningMarkCategory(codePoint)
}

internal fun codePoints(text: String): IntArray {
    if (text.isEmpty()) return IntArray(0)
    val out = ArrayList<Int>(text.length)
    var i = 0
    while (i < text.length) {
        val c = text[i]
        if (c.isHighSurrogate() && i + 1 < text.length) {
            val low = text[i + 1]
            if (low.isLowSurrogate()) {
                out.add(((c.code - 0xD800) shl 10) + (low.code - 0xDC00) + 0x10000)
                i += 2
                continue
            }
        }
        out.add(c.code)
        i++
    }
    return out.toIntArray()
}

internal fun codePointAt(text: String, index: Int): Int {
    val c = text[index]
    if (c.isHighSurrogate() && index + 1 < text.length) {
        val low = text[index + 1]
        if (low.isLowSurrogate()) return ((c.code - 0xD800) shl 10) + (low.code - 0xDC00) + 0x10000
    }
    return c.code
}

internal fun codePointBefore(text: String, index: Int): Int {
    val c = text[index - 1]
    if (c.isLowSurrogate() && index - 2 >= 0) {
        val high = text[index - 2]
        if (high.isHighSurrogate()) return ((high.code - 0xD800) shl 10) + (c.code - 0xDC00) + 0x10000
    }
    return c.code
}

internal fun codePointCount(text: String): Int {
    var count = 0
    var i = 0
    while (i < text.length) {
        val c = text[i]
        i += if (c.isHighSurrogate() && i + 1 < text.length && text[i + 1].isLowSurrogate()) 2 else 1
        count++
    }
    return count
}
