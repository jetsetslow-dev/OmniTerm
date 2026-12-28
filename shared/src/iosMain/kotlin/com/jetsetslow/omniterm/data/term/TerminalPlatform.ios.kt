package com.jetsetslow.omniterm.data.term

import platform.Foundation.NSCharacterSet
import kotlin.experimental.ExperimentalNativeApi
import kotlin.native.identityHashCode

@OptIn(ExperimentalNativeApi::class)
internal actual class IdentityHashMap<K, V> : MutableMap<K, V> {
    private class Entry<K, V>(override val key: K, override var value: V) : MutableMap.MutableEntry<K, V> {
        override fun setValue(newValue: V): V {
            val old = value
            value = newValue
            return old
        }
    }

    private val buckets = HashMap<Int, MutableList<Entry<K, V>>>()
    override val size: Int get() = buckets.values.sumOf { it.size }

    override val entries: MutableSet<MutableMap.MutableEntry<K, V>>
        get() = buckets.values.flatten().toMutableSet()

    override val keys: MutableSet<K>
        get() = entries.map { it.key }.toMutableSet()

    override val values: MutableCollection<V>
        get() = entries.map { it.value }.toMutableList()

    override fun clear() {
        buckets.clear()
    }

    override fun isEmpty(): Boolean = size == 0

    override fun remove(key: K): V? {
        val bucket = buckets[key.identityHashCode()] ?: return null
        val it = bucket.iterator()
        while (it.hasNext()) {
            val e = it.next()
            if (e.key === key) {
                it.remove()
                if (bucket.isEmpty()) buckets.remove(key.identityHashCode())
                return e.value
            }
        }
        return null
    }

    override fun putAll(from: Map<out K, V>) {
        from.forEach { (k, v) -> put(k, v) }
    }

    override fun put(key: K, value: V): V? {
        val h = key.identityHashCode()
        val bucket = buckets.getOrPut(h) { mutableListOf() }
        for (e in bucket) {
            if (e.key === key) {
                val old = e.value
                e.value = value
                return old
            }
        }
        bucket.add(Entry(key, value))
        return null
    }

    override fun get(key: K): V? {
        val bucket = buckets[key.identityHashCode()] ?: return null
        for (e in bucket) {
            if (e.key === key) return e.value
        }
        return null
    }

    override fun containsValue(value: V): Boolean = values.any { it == value }

    override fun containsKey(key: K): Boolean = get(key) != null
}

internal actual fun codePointToString(codePoint: Int): String {
    if (codePoint <= 0xFFFF) return codePoint.toChar().toString()
    val offset = codePoint - 0x10000
    val high = (offset shr 10) + 0xD800
    val low = (offset and 0x3FF) + 0xDC00
    return charArrayOf(high.toChar(), low.toChar()).concatToString()
}

internal actual fun charCount(codePoint: Int): Int = if (codePoint > 0xFFFF) 2 else 1

internal actual fun isCombiningMark(codePoint: Int): Boolean {
    if (codePoint == 0x00AD || codePoint == 0x061C ||
        codePoint in 0x1160..0x11FF || codePoint in 0x200B..0x200F ||
        codePoint in 0x202A..0x202E || codePoint in 0x2060..0x206F ||
        codePoint == 0xFEFF || codePoint == 0x200D ||
        codePoint in 0x1F3FB..0x1F3FF || codePoint in 0xE0020..0xE007F ||
        codePoint in 0xFE00..0xFE0F || codePoint in 0xE0100..0xE01EF
    ) return true
    return if (codePoint <= 0xFFFF) {
        val cat = codePoint.toChar().category
        cat == CharCategory.NON_SPACING_MARK || cat == CharCategory.COMBINING_SPACING_MARK || cat == CharCategory.ENCLOSING_MARK
    } else {
        NSCharacterSet.nonBaseCharacterSet.longCharacterIsMember(codePoint.toUInt())
    }
}
