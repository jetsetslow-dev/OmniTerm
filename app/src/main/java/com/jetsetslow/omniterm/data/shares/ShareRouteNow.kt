package com.jetsetslow.omniterm.data.shares

import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.NetworkShareEntity
import com.jetsetslow.omniterm.data.tunnel.HostRoute

/**
 * [share]'s route now. Through a tunnel, the tunnel manager is attached to [repository]
 * first, so the tunnel is found and started, as a host's connection does.
 */
suspend fun ShareRoute.Companion.now(repository: AppRepository, share: NetworkShareEntity): ShareRoute {
    val tunnel = HostRoute.routeNow(repository, share.tunnelId) ?: return ShareRoute.DIRECT
    return ShareRoute.forTunnel(share, tunnel)
}
