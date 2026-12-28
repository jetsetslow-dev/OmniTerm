package com.jetsetslow.omniterm.data

import com.jetsetslow.omniterm.data.ssh.SshCredentials

/**
 * A host's SSH credentials from its saved settings, its key or credential profile, and its proxy,
 * read straight from the database: the one place both the app's screens and its background runs
 * (automation) build them.
 */
object HostCredentials {
    /**
     * Why a [proxyType] proxy to [proxyHost]:[proxyPort] cannot be used, or null when there is no
     * proxy or it is complete. The one check the host form, [build] and a backup restore share:
     * a named proxy with no host or a port outside 1-65535 must never be saved, dialled directly
     * as if there were no proxy, or restored as a silently broken row.
     */
    fun proxyProblem(proxyType: String, proxyHost: String, proxyPort: Int): String? {
        if (proxyType == "none") return null
        val host = proxyHost.trim()
        return if (host.isEmpty() || host.any { it.isWhitespace() } || proxyPort !in 1..65535) {
            "a $proxyType proxy needs a proxy host and a port 1-65535"
        } else {
            null
        }
    }

    /** Who a host signs in as and with what: its own settings, or its credential profile's. */
    private class SignIn(val user: String, val password: String?, val key: SshKeyEntity?)

    /**
     * The jump hop a connection goes through: a linked saved host's current address, port, user,
     * password and key, or the manual proxy fields. Never stored; built for each connection.
     */
    class JumpHop(
        val host: String,
        val port: Int,
        val user: String,
        val password: String,
        val keyPem: String?,
        val certificate: String?,
        /** Its address through the connecting host's tunnel ([SshCredentials.jumpTunnelHost]); null for manual fields. */
        val tunnelHost: String? = null,
    )

    suspend fun build(repository: AppRepository, srv: ServerEntity, posixShell: Boolean): SshCredentials {
        val linkedJump = JumpHostLinks.linkedId(srv)
        // A proxy/jump host that is named but incomplete must fail here, visibly, instead of
        // silently dialling the target directly (applyProxy/isJumpHostsQuietly skipped a blank
        // proxy host or port). The form refuses to save such a host; this is the defence for
        // rows saved before that check, imported, or restored from a backup. A linked jump host
        // is checked on its own row, below.
        if (linkedJump == null) {
            val incompleteProxy = proxyProblem(srv.proxyType, srv.proxyHost, srv.proxyPort)
            require(incompleteProxy == null) {
                "Proxy is incomplete for \"${srv.name}\": $incompleteProxy. Edit the host to complete its proxy settings."
            }
        }
        val signIn = signIn(repository, srv)
        // Through its tunnel, or directly on a Wi-Fi the tunnel is not needed on: decided here, once, for
        // every connection the app makes to the host, and for the address its jump host is dialled at.
        val tunnelNow = com.jetsetslow.omniterm.data.tunnel.HostRoute.tunnelNow(repository, srv.tunnelId)
        val jump = if (linkedJump != null) {
            linkedJumpHop(repository, srv.id, srv.name, linkedJump, tunnelNow)
        } else {
            manualJumpHop(repository, srv)
        }
        if (tunnelNow != null) com.jetsetslow.omniterm.data.tunnel.TunnelManager.attach(repository)
        return SshCredentials(
            srv.host, srv.port, signIn.user, signIn.password, signIn.key?.privateKey,
            proxyType = srv.proxyType,
            proxyHost = jump.host,
            proxyPort = jump.port,
            proxyUser = jump.user,
            proxyPassword = jump.password,
            proxyKeyPem = jump.keyPem,
            certificate = signIn.key?.certificate,
            proxyCertificate = jump.certificate,
            keepAliveSeconds = srv.keepAlive,
            compression = srv.sshCompression,
            agentForwarding = srv.agentForwarding,
            posixShell = posixShell,
            tunnelId = tunnelNow,
            tunnelHost = srv.tunnelHost.takeIf { tunnelNow != null }.orEmpty(),
            jumpTunnelHost = jump.tunnelHost,
        )
    }

    /** [srv]'s manual jump/proxy: its own fields and its jump key, which must still exist. */
    private suspend fun manualJumpHop(repository: AppRepository, srv: ServerEntity): JumpHop {
        val proxyKeyAlias = srv.proxyKeyAlias?.takeIf { it.isNotBlank() }
        val proxyKey = proxyKeyAlias?.let { repository.getKeyByAlias(it) }
        if (proxyKeyAlias != null) {
            requireNotNull(proxyKey) {
                "\"${srv.name}\" uses SSH key \"$proxyKeyAlias\" for its proxy/jump host, which no longer exists. " +
                    "Edit the host to choose another key, or import the key again."
            }
        }
        return JumpHop(srv.proxyHost, srv.proxyPort, srv.proxyUser, srv.proxyPassword, proxyKey?.privateKey, proxyKey?.certificate)
    }

    /**
     * The jump hop through saved host [jumpHostId] for host [hostId] ([hostName]), read from the
     * jump host's row as it is now: its address, port, user, and its own password, key or credential
     * profile. Fails naming the problem when the jump host no longer exists, its links loop back, or
     * its own sign-in cannot be built. [tunnelNow] is the tunnel the host goes through right now, null
     * for none ([com.jetsetslow.omniterm.data.tunnel.HostRoute.tunnelNow]). Shared by [build] and the
     * editor's connection test.
     */
    suspend fun linkedJumpHop(repository: AppRepository, hostId: Int, hostName: String, jumpHostId: Int, tunnelNow: Int?): JumpHop {
        val target = requireNotNull(repository.getServerById(jumpHostId)) { JumpHostLinks.missingTargetMessage(hostName) }
        val loop = JumpHostLinks.loopProblem(hostId, hostName, jumpHostId) { id ->
            if (id == target.id) target else repository.getServerById(id)
        }
        require(loop == null) { loop.orEmpty() }
        proxyProblem("ssh", target.host, target.port)?.let { problem ->
            throw IllegalArgumentException("\"$hostName\" goes through jump host \"${target.name}\": $problem.")
        }
        val signIn = try {
            signIn(repository, target)
        } catch (e: IllegalArgumentException) {
            throw IllegalArgumentException("\"$hostName\" goes through jump host \"${target.name}\". ${e.message}", e)
        }
        val address = JumpHostLinks.addressFrom(target, tunnelNow)
        return JumpHop(
            address.own, target.port, signIn.user, signIn.password.orEmpty(),
            signIn.key?.privateKey, signIn.key?.certificate, address.through,
        )
    }

    /** Who [srv] signs in as, its password and its key, failing with a named reason when one is missing. */
    private suspend fun signIn(repository: AppRepository, srv: ServerEntity): SignIn {
        // Read keys and profiles from the database, never from a screen's flow: with no screen
        // collecting it, such a flow is still empty, and the private key was silently dropped,
        // which surfaced as "invalid credentials" for key and profile sign-in. Only the one key
        // (and profile) this host uses is read and decrypted, not every key on the phone.
        val profile = if (srv.authType == "profile") srv.authProfileId?.let { repository.getCredentialProfileById(it) } else null
        // A host whose profile was deleted after it was saved would otherwise build blank
        // credentials (its own, usually empty, username and no password or key) and fail with a
        // generic sign-in error. Name the missing profile instead; deleting a profile stays
        // allowed, so its hosts become explicitly broken-but-named, never silently.
        if (srv.authType == "profile") {
            requireNotNull(profile) {
                if (srv.authProfileId != null) {
                    "\"${srv.name}\" uses a credential profile (id ${srv.authProfileId}) that no longer exists. " +
                        "Edit the host to choose another profile, or re-create the profile."
                } else {
                    "\"${srv.name}\" has no credential profile selected. Edit the host to choose one."
                }
            }
        }
        val user = loginName(srv, profile)
        // Only password sign-in carries a password of the host's own. A key host must never offer
        // a stale typed-or-saved password alongside its key (JSch tries password auth too), and a
        // profile host uses its profile's password only, never the host's own stored one.
        var pass: String? = if (srv.authType == "password") srv.authPassword else null
        var key: SshKeyEntity? = null
        // A stored password this phone can no longer decrypt reads back blank, exactly like a
        // host saved with none: building password-less credentials would fail as a generic
        // sign-in error. Name the unreadable stored password instead (the host editor shows
        // the same state and asks for the password to be typed again).
        if (srv.authType == "password") {
            require(!srv.authPasswordUnreadable) {
                "\"${srv.name}\" stored password is unreadable on this phone. " +
                    "Edit the host and type its password again."
            }
        }
        when (srv.authType) {
            "key" -> {
                // Same rule as the profile above: a deleted key must name itself here, not build
                // key-less credentials that fail as a generic sign-in error.
                val alias = requireNotNull(srv.authKeyAlias?.takeIf { it.isNotBlank() }) {
                    "\"${srv.name}\" uses key sign-in but has no SSH key selected. Edit the host to choose a key."
                }
                key = requireNotNull(repository.getKeyByAlias(alias)) {
                    "\"${srv.name}\" uses SSH key \"$alias\", which no longer exists. " +
                        "Edit the host to choose another key, or import the key again."
                }
            }
            "profile" -> profile?.let { p ->
                if (p.authType == "password") {
                    require(!p.passwordUnreadable) {
                        "\"${srv.name}\" uses credential profile \"${p.profileName}\", whose stored password " +
                            "is unreadable on this phone. Edit the profile and type its password again."
                    }
                    pass = p.password
                } else {
                    val alias = requireNotNull(p.keyAlias?.takeIf { it.isNotBlank() }) {
                        "\"${srv.name}\" uses credential profile \"${p.profileName}\", which has no SSH key selected. " +
                            "Edit the profile to choose a key."
                    }
                    key = requireNotNull(repository.getKeyByAlias(alias)) {
                        "\"${srv.name}\" uses credential profile \"${p.profileName}\", whose SSH key \"$alias\" no longer exists. " +
                            "Edit the profile to choose another key, or import the key again."
                    }
                }
            }
        }
        return SignIn(user, pass, key)
    }
}
