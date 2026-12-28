package com.jetsetslow.omniterm.data.term

internal actual typealias IdentityHashMap<K, V> = java.util.IdentityHashMap<K, V>

internal actual fun codePointToString(codePoint: Int): String = String(Character.toChars(codePoint))

internal actual fun charCount(codePoint: Int): Int = Character.charCount(codePoint)

internal actual fun isCombiningMarkCategory(codePoint: Int): Boolean {
    val type = Character.getType(codePoint)
    return type == Character.NON_SPACING_MARK.toInt() ||
        type == Character.COMBINING_SPACING_MARK.toInt() ||
        type == Character.ENCLOSING_MARK.toInt()
}
