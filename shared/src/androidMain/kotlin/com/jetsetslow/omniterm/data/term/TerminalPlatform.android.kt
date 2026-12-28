package com.jetsetslow.omniterm.data.term

internal actual typealias IdentityHashMap<K, V> = java.util.IdentityHashMap<K, V>

internal actual fun codePointToString(codePoint: Int): String = String(Character.toChars(codePoint))

internal actual fun charCount(codePoint: Int): Int = Character.charCount(codePoint)

internal actual fun isCombiningMark(codePoint: Int): Boolean {
    val type = Character.getType(codePoint)
    return type == Character.NON_SPACING_MARK.toInt() ||
        type == Character.COMBINING_SPACING_MARK.toInt() ||
        type == Character.ENCLOSING_MARK.toInt() ||
        codePoint == 0x00AD || codePoint == 0x061C ||
        codePoint in 0x1160..0x11FF || codePoint in 0x200B..0x200F ||
        codePoint in 0x202A..0x202E || codePoint in 0x2060..0x206F ||
        codePoint == 0xFEFF || codePoint == 0x200D ||
        codePoint in 0x1F3FB..0x1F3FF || codePoint in 0xE0020..0xE007F ||
        codePoint in 0xFE00..0xFE0F || codePoint in 0xE0100..0xE01EF
}
