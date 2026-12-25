package com.jetsetslow.omniterm.data.tunnel

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

/**
 * Which tunnels' hosts change route, and when: as the phone joins or leaves a home Wi-Fi (or moves
 * between it and mobile data), and as the list of home Wi-Fi networks is changed while the phone is
 * on one of them ([TunnelNetworks]). The view model moves those hosts off their
 * old route and checks them again; anything else that follows a tunnel's route (a network share
 * with that tunnel) collects [moves].
 */
object RouteChanges {
    /** Tunnels whose hosts now go [direct]ly, and those whose hosts are back behind them ([tunnelled]). */
    data class Moved(val direct: Set<Int> = emptySet(), val tunnelled: Set<Int> = emptySet()) {
        val tunnels: Set<Int> get() = direct + tunnelled
        fun isEmpty(): Boolean = direct.isEmpty() && tunnelled.isEmpty()
    }

    /** The phone moved from Wi-Fi [was] to [now] (null: not on Wi-Fi, or Android did not say which), with home list [list] (as stored). */
    fun onNetwork(tunnels: Collection<Int>, list: String, was: String?, now: String?): Moved =
        moved(tunnels, TunnelNetworks.goesDirect(list, was), TunnelNetworks.goesDirect(list, now))

    /** The home list changed from [before] to [after] (as stored), with the phone on [wifi]. */
    fun onListSaved(tunnels: Collection<Int>, before: String, after: String, wifi: String?): Moved =
        moved(tunnels, TunnelNetworks.goesDirect(before, wifi), TunnelNetworks.goesDirect(after, wifi))

    /** The list is every tunnel's, so either all of [tunnels] change route or none does. */
    private fun moved(tunnels: Collection<Int>, wasDirect: Boolean, nowDirect: Boolean): Moved = when {
        wasDirect == nowDirect -> Moved()
        nowDirect -> Moved(direct = tunnels.toSet())
        else -> Moved(tunnelled = tunnels.toSet())
    }

    private val _moves = MutableSharedFlow<Moved>(extraBufferCapacity = 16)

    /** Each change, once its hosts have left the route they were on. */
    val moves: SharedFlow<Moved> = _moves.asSharedFlow()

    internal fun announce(moved: Moved) {
        if (!moved.isEmpty()) _moves.tryEmit(moved)
    }
}
