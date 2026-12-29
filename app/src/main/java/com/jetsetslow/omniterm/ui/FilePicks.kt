package com.jetsetslow.omniterm.ui

import com.jetsetslow.omniterm.data.SftpFile
import java.util.IdentityHashMap

/**
 * One listed folder whose rows are picked one by one, shared by Files and Shares.
 *
 * Some servers list two entries with the same name. Each row's key is its path plus its place among
 * the entries with that path, so ticking one never ticks the other. The place follows what the
 * entries show (kind, size, date), not where they stand in the list, so sorting keeps the pick.
 */
internal class FilePicks(entries: List<SftpFile>, private val dir: String) {
    private val keys = IdentityHashMap<SftpFile, String>(entries.size)
    private val byKey = HashMap<String, SftpFile>(entries.size * 2)
    private val sharedPaths = HashSet<String>()

    /** Every row's key, in list order. */
    val all: List<String>

    init {
        for ((path, same) in entries.groupBy(::pathOf)) {
            if (same.size > 1) sharedPaths += path
            val placed = if (same.size > 1) same.sortedWith(AMONG_EQUALS) else same
            placed.forEachIndexed { place, entry -> put(entry, keyAt(path, place)) }
        }
        all = entries.map(::keyOf)
    }

    private fun put(entry: SftpFile, key: String) {
        keys[entry] = key
        byKey[key] = entry
    }

    private fun keyAt(path: String, place: Int) = "$path\u0000$place"

    fun pathOf(entry: SftpFile): String = joinRemotePath(dir, entry.encodedName ?: entry.name)

    fun keyOf(entry: SftpFile): String = keys[entry] ?: keyAt(pathOf(entry), 0)

    /** The entries behind [picked], in the order they were picked. */
    fun entriesOf(picked: Collection<String>): List<SftpFile> = picked.mapNotNull(byKey::get)

    /**
     * The first of [files] whose path another listed entry has too. A server is only ever told a
     * path, so a delete, move or rename of it could hit the wrong one of the two.
     */
    fun firstSharingItsPath(files: List<SftpFile>): SftpFile? =
        if (sharedPaths.isEmpty()) null else files.firstOrNull { pathOf(it) in sharedPaths }

    private companion object {
        val AMONG_EQUALS = compareBy<SftpFile>({ it.isDirectory }, { it.isSymbolicLink }, { it.size }, { it.modDate })
    }
}
