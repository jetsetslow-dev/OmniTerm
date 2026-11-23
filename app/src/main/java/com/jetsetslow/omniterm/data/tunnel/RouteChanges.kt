package com.jetsetslow.omniterm.data.tunnel

import com.jetsetslow.omniterm.data.TunnelEntity
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

/**
 * Which tunnels' hosts change route, and when: as the phone joins or leaves a Wi-Fi a tunnel is not
 * needed on (or moves between Wi-Fi and mobile data), and as a tunnel's list of such Wi-Fi is saved
 * while the phone is on one of them ([TunnelNetworks]). The view model moves those hosts off their
 * old route and checks them again; anything else that follows a host's route (a share reached
 * through its host's tunnel) collects [moves].
 */
object RouteChanges {
    /** Tunnels whose hosts now go [direct]ly, and those whose hosts are back behind them ([tunnelled]). */
    data class Moved(val direct: Set<Int> = emptySet(), val tunnelled: Set<Int> = emptySet()) {
        val tunnels: Set<Int> get() = direct + tunnelled
        fun isEmpty(): Boolean = direct.isEmpty() && tunnelled.isEmpty()
    }

    /** The phone moved from Wi-Fi [was] to [now] (null: not on Wi-Fi, or Android did not say which). */
    fun onNetwork(tunnels: List<TunnelEntity>, was: String?, now: String?): Moved {
        val moved = tunnels.filter { TunnelNetworks.goesDirect(it.directWifi, was) != TunnelNetworks.goesDirect(it.directWifi, now) }
        val (direct, tunnelled) = moved.partition { TunnelNetworks.goesDirect(it.directWifi, now) }
        return Moved(direct.mapTo(HashSet()) { it.id }, tunnelled.mapTo(HashSet()) { it.id })
    }

    /** Tunnel [id]'s Wi-Fi list was saved, from [before] to [after] (as stored), with the phone on [wifi]. */
    fun onListSaved(id: Int, before: String, after: String, wifi: String?): Moved {
        val wasDirect = TunnelNetworks.goesDirect(before, wifi)
        val nowDirect = TunnelNetworks.goesDirect(after, wifi)
        return when {
            wasDirect == nowDirect -> Moved()
            nowDirect -> Moved(direct = setOf(id))
            else -> Moved(tunnelled = setOf(id))
        }
    }

    private val _moves = MutableSharedFlow<Moved>(extraBufferCapacity = 16)

    /** Each change, once its hosts have left the route they were on. */
    val moves: SharedFlow<Moved> = _moves.asSharedFlow()

    internal fun announce(moved: Moved) {
        if (!moved.isEmpty()) _moves.tryEmit(moved)
    }
}
