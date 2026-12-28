package com.jetsetslow.omniterm.data.shares

import com.jetsetslow.omniterm.data.CredentialProfileEntity
import com.jetsetslow.omniterm.data.NetworkShareEntity
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.data.jumpHostFields

/**
 * An SFTP share's link to a saved host ([NetworkShareEntity.hostId]). The share's row keeps its own
 * name, path and notes only ([stored]); its address, port, user and tunnel are the host's, filled in
 * each time the share is read ([shown]), so an edit to the host reaches it. The host's password and
 * key are never put on the share: a connection builds the host's own credentials.
 */
object ShareHostLinks {
    private const val SSH_PORT = 22

    /** The saved host [share] uses, or null when it has a login of its own. Only an SFTP share can use one. */
    fun linkedId(share: NetworkShareEntity): Int? =
        share.hostId?.takeIf { share.protocol.equals("SFTP", ignoreCase = true) }

    fun linkedTo(shares: List<NetworkShareEntity>, hostIds: Set<Int>): List<NetworkShareEntity> =
        shares.filter { share -> linkedId(share)?.let { it in hostIds } == true }

    /**
     * [share] as it is written: a linked one without address, login or route, so no old copy can ever
     * be dialled or offered; one of another protocol without the link.
     */
    fun stored(share: NetworkShareEntity): NetworkShareEntity = when {
        share.hostId == null -> share
        linkedId(share) == null -> share.copy(hostId = null)
        else -> share.copy(
            address = "", port = SSH_PORT, workgroup = "", username = "", password = "", authProfileId = null,
            anonymous = false, useHttps = false, tunnelId = null, tunnelHost = "",
        )
    }

    /**
     * [share] as the app reads it: a linked one with its host's address, port, user and tunnel from
     * [servers] as they are now. With that host gone the address stays blank.
     */
    fun shown(share: NetworkShareEntity, servers: List<ServerEntity>, profiles: List<CredentialProfileEntity>): NetworkShareEntity {
        val id = linkedId(share) ?: return share
        val bare = stored(share)
        val host = servers.firstOrNull { it.id == id } ?: return bare
        return bare.copy(
            address = host.host, port = host.port, username = jumpHostFields(host, profiles).username,
            tunnelId = host.tunnelId, tunnelHost = if (host.tunnelId != null) host.tunnelHost else "",
        )
    }

    /**
     * [shown] share without its link: it keeps the host's address, port and tunnel and has no login
     * at all, so it says it needs one ([needsLogin]) instead of connecting.
     */
    fun detached(shown: NetworkShareEntity): NetworkShareEntity = shown.copy(
        hostId = null, username = "", password = "", authProfileId = null, anonymous = false, lastStatus = "unknown",
    )

    /**
     * Whether [share] is an SFTP share without a login, as one whose host was deleted is. A user name
     * with no password is a login: some servers (Tailscale SSH) ask for nothing more.
     */
    fun needsLogin(share: NetworkShareEntity): Boolean =
        share.protocol.equals("SFTP", ignoreCase = true) && share.hostId == null &&
            share.authProfileId == null && share.username.isBlank()

    /** Why [share] cannot connect at all, [host] being the one it is linked to; null when it can try. */
    fun problem(share: NetworkShareEntity, host: ServerEntity?): String? = when {
        needsLogin(share) -> needsLoginMessage(share.name)
        linkedId(share) != null && host == null -> missingHostMessage(share.name)
        else -> null
    }

    fun needsLoginMessage(shareName: String): String =
        "Share \"$shareName\" has no login. Edit it to pick a saved host or credential profile, or enter a user name and password."

    fun missingHostMessage(shareName: String): String =
        "Share \"$shareName\" uses a saved host that no longer exists. Edit the share to choose another host, or unlink it."
}
