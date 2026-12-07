package com.jetsetslow.omniterm.ui

import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.Composable

/**
 * The one way to give a lazy list's items keys.
 *
 * A LazyColumn or LazyRow throws "Key … was already used" the moment two of its items share a key,
 * and keys built from what a host or a server lists can repeat: one Docker image ID under two tags,
 * a WebDAV server naming a file twice, a saved bookmark stored twice. [uniqueKeys] keeps each
 * item's own key and gives a repeat that key plus its occurrence number, so the list keeps each
 * row's scroll position and state and can never crash on a repeat. `LazyListKeyGuardTest` fails
 * the build when a list passes `key =` to `items` or `itemsIndexed` directly instead.
 */
internal object LazyKeys {
    /** Between a repeated key and its occurrence number; no host or file name contains it. */
    private const val REPEAT = '\u0000'

    /**
     * [keys] with every repeat made unique: the first occurrence keeps its key, later ones become
     * "key<NUL>2", "key<NUL>3"… (a String, so Android can still save it in a Bundle).
     */
    fun uniqueKeys(keys: List<Any>): List<Any> {
        val used = HashSet<Any>(keys.size * 2)
        var repeats: HashMap<Any, Int>? = null
        return keys.map { key ->
            if (used.add(key)) return@map key
            val seen = repeats ?: HashMap<Any, Int>().also { repeats = it }
            var n = seen[key] ?: 1
            var candidate: String
            do {
                n += 1
                candidate = "$key$REPEAT$n"
            } while (!used.add(candidate))
            seen[key] = n
            candidate
        }
    }
}

/** [LazyListScope.items] whose keys are always unique: see [LazyKeys]. */
internal inline fun <T> LazyListScope.uniqueItems(
    items: List<T>,
    noinline key: (item: T) -> Any,
    crossinline itemContent: @Composable LazyItemScope.(item: T) -> Unit,
) {
    val keys = LazyKeys.uniqueKeys(items.map(key))
    items(count = items.size, key = { keys[it] }) { itemContent(items[it]) }
}

/** [LazyListScope.itemsIndexed] whose keys are always unique: see [LazyKeys]. */
internal inline fun <T> LazyListScope.uniqueItemsIndexed(
    items: List<T>,
    noinline key: (index: Int, item: T) -> Any,
    crossinline itemContent: @Composable LazyItemScope.(index: Int, item: T) -> Unit,
) {
    val keys = LazyKeys.uniqueKeys(items.mapIndexed(key))
    items(count = items.size, key = { keys[it] }) { itemContent(it, items[it]) }
}
