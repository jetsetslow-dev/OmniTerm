package com.jetsetslow.omniterm.data

import com.jetsetslow.omniterm.data.ssh.SshCredentials
import com.jetsetslow.omniterm.data.tunnel.HostRoute

/**
 * [srv]'s credentials along its route now ([HostRoute.routeNow]): with a tunnel, the tunnel manager is
 * attached to [repository] first, so the dial finds the tunnel and starts it.
 */
suspend fun HostCredentials.build(repository: AppRepository, srv: ServerEntity, posixShell: Boolean): SshCredentials =
    build(repository, srv, posixShell) { HostRoute.routeNow(repository, it) }
