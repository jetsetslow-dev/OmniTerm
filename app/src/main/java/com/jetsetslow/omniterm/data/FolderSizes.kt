package com.jetsetslow.omniterm.data

/**
 * What `du` said about one folder. [bytes] is null when it gave no number at all. [complete] is false
 * when it could not read everything inside, so the real size is higher than [bytes].
 */
data class MeasuredFolder(val bytes: Long?, val complete: Boolean, val timedOut: Boolean = false)

/**
 * The sizes of the folders in one listing, filled in one by one as the host measures them.
 *
 * [names] are measured in order. [before] holds the sizes from the previous measurement of the same
 * folder, shown until the new ones arrive.
 */
data class FolderSizes(
    val serverId: Int,
    val path: String,
    val names: List<String>,
    val measured: Map<String, MeasuredFolder> = emptyMap(),
    val before: Map<String, MeasuredFolder> = emptyMap(),
    val state: State = State.RUNNING,
    val error: String? = null,
) {
    enum class State { RUNNING, DONE, STOPPED, FAILED }

    /** The folder being measured right now. */
    val current: String? = if (state == State.RUNNING) names.getOrNull(measured.size) else null

    /** True when every folder was measured in full, so a total is exact rather than a minimum. */
    val exact: Boolean = measured.size == names.size && measured.values.all { it.complete }

    fun of(name: String): MeasuredFolder? = measured[name] ?: before[name]

    /** Everything in the listing: its files, [fileBytes], and every folder measured so far. */
    fun total(fileBytes: Long): Long = fileBytes + names.sumOf { of(it)?.bytes ?: 0L }

    fun with(results: List<IndexedValue<MeasuredFolder>>): FolderSizes =
        copy(measured = measured + results.mapNotNull { (index, size) -> names.getOrNull(index)?.let { it to size } })

    /** Starts over on [names] of the same folder, keeping the sizes known so far on screen meanwhile. */
    fun again(names: List<String>): FolderSizes = FolderSizes(serverId, path, names, before = before + measured)
}

/** Reads the output of [RemoteCommands.folderSizes] as it arrives, in chunks that may end mid-line. */
class FolderSizeReader {
    private var pending = ""

    /** The folders whose size [chunk] completed, by their index. */
    fun read(chunk: String): List<IndexedValue<MeasuredFolder>> {
        val text = pending + chunk
        val end = text.lastIndexOf('\n')
        pending = text.substring(end + 1)
        return if (end < 0) emptyList() else text.substring(0, end).lineSequence().mapNotNull(::parse).toList()
    }

    private fun parse(line: String): IndexedValue<MeasuredFolder>? {
        // Whatever else the login prints (a banner, sudo's lecture) carries no marker.
        val fields = line.substringAfter(RemoteCommands.FOLDER_SIZE_MARKER, "").trimEnd('\r').split(' ')
        if (fields.size != 3) return null
        val index = fields[0].toIntOrNull() ?: return null
        val exit = fields[2].toIntOrNull() ?: return null
        val bytes = fields[1].toLongOrNull()?.let { it * 1024 }
        return IndexedValue(index, MeasuredFolder(bytes, complete = bytes != null && exit == 0, timedOut = exit in TIMED_OUT))
    }

    private companion object {
        /** `timeout`'s own exit code, and a shell's for the SIGALRM of the perl fallback. */
        val TIMED_OUT = setOf(124, 142)
    }
}
