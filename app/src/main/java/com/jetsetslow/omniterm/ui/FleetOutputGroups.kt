package com.jetsetslow.omniterm.ui

/**
 * Fleet hosts that ended the same way, gathered so a run on many hosts shows one card for each
 * different result ("9 hosts, same result") rather than nine identical ones. The live cards, the
 * history's and the shared report all group this way.
 *
 * Hosts match on status, output, note, whether the output was cut and which attempt it is. Only
 * finished or waiting hosts group ([GROUPED]): a running host's output is still changing, and a
 * dropped tmux run or a host without tmux has actions of its own for one host. A group of failed
 * hosts is retried together from its card. Groups keep the place of their first host.
 *
 * Idea credit: ClusterShell's `clush -b` and pdsh's `dshbak -c`, which gather hosts with identical
 * output.
 */
internal object FleetOutputGroups {
    /** The statuses whose card has no actions for one host alone ([BroadcastHostFooter]). */
    private val GROUPED = setOf(BroadcastStatus.Success, BroadcastStatus.Failure, BroadcastStatus.Waiting, BroadcastStatus.NotRun)

    // A retry's result is never one with the attempt before it, even when both read the same.
    private data class Result(val status: BroadcastStatus, val output: String, val note: String?, val truncated: Boolean, val attempt: Int)

    /** [items] in groups of hosts with the same result, in the order their first host is in. */
    fun group(items: List<BroadcastResultItem>): List<List<BroadcastResultItem>> {
        val groups = LinkedHashMap<Any, MutableList<BroadcastResultItem>>()
        for (item in items) {
            val key: Any = if (item.status in GROUPED) Result(item.status, item.output, item.note, item.truncated, item.attempt) else item.serverId
            groups.getOrPut(key) { mutableListOf() }.add(item)
        }
        return groups.values.toList()
    }
}
