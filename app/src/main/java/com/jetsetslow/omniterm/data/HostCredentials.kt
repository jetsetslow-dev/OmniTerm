package com.jetsetslow.omniterm.data

import com.jetsetslow.omniterm.data.ssh.SshCredentials

/**
 * A host's SSH credentials from its saved settings, its key or credential profile, and its proxy,
 * read straight from the database: the one place both the app's screens and its background runs
 * (automation) build them.
 */
object HostCredentials {
    /**
     * [srv]'s credentials. [posixShell] says the host is known to have a Unix shell, so the app's
     * own commands can go to `sh`; a command the user wrote goes to the login shell (false).
     */
    /** The user [srv] signs in as: its credential profile's, when it uses [profile], else its own. */
    fun loginName(srv: ServerEntity, profile: CredentialProfileEntity?): String =
        profile?.takeIf { srv.authType == "profile" && it.id == srv.authProfileId }?.username ?: srv.username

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

    suspend fun build(repository: AppRepository, srv: ServerEntity, posixShell: Boolean): SshCredentials {
        // A proxy/jump host that is named but incomplete must fail here, visibly, instead of
        // silently dialling the target directly (applyProxy/isJumpHostsQuietly skipped a blank
        // proxy host or port). The form refuses to save such a host; this is the defence for
        // rows saved before that check, imported, or restored from a backup.
        val incompleteProxy = proxyProblem(srv.proxyType, srv.proxyHost, srv.proxyPort)
        require(incompleteProxy == null) {
            "Proxy is incomplete for \"${srv.name}\": $incompleteProxy. Edit the host to complete its proxy settings."
        }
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
        val proxyKeyAlias = srv.proxyKeyAlias?.takeIf { it.isNotBlank() }
        val proxyKey = proxyKeyAlias?.let { repository.getKeyByAlias(it) }
        if (proxyKeyAlias != null) {
            requireNotNull(proxyKey) {
                "\"${srv.name}\" uses SSH key \"$proxyKeyAlias\" for its proxy/jump host, which no longer exists. " +
                    "Edit the host to choose another key, or import the key again."
            }
        }
        // Through its tunnel, or directly on a Wi-Fi the tunnel is not needed on: decided here, for
        // every connection the app makes to the host.
        val tunnelNow = com.jetsetslow.omniterm.data.tunnel.HostRoute.tunnelNow(repository, srv.tunnelId)
        if (tunnelNow != null) com.jetsetslow.omniterm.data.tunnel.TunnelManager.attach(repository)
        return SshCredentials(
            srv.host, srv.port, user, pass, key?.privateKey,
            proxyType = srv.proxyType,
            proxyHost = srv.proxyHost,
            proxyPort = srv.proxyPort,
            proxyUser = srv.proxyUser,
            proxyPassword = srv.proxyPassword,
            proxyKeyPem = proxyKey?.privateKey,
            certificate = key?.certificate,
            proxyCertificate = proxyKey?.certificate,
            keepAliveSeconds = srv.keepAlive,
            compression = srv.sshCompression,
            agentForwarding = srv.agentForwarding,
            posixShell = posixShell,
            tunnelId = tunnelNow,
            tunnelHost = srv.tunnelHost.takeIf { tunnelNow != null }.orEmpty(),
        )
    }
}

/** Saved hosts that sign in with SSH key [keyAlias]: directly, through a credential profile that uses the key, or as a proxy/jump key. Deleting the key is allowed; the delete dialog warns with this count. */
fun hostsUsingKeyCount(servers: List<ServerEntity>, profiles: List<CredentialProfileEntity>, keyAlias: String): Int {
    val profileIds = profiles.filter { it.authType != "password" && it.keyAlias == keyAlias }.map { it.id }.toSet()
    return servers.count { srv ->
        (srv.authType == "key" && srv.authKeyAlias == keyAlias) ||
            (srv.authType == "profile" && srv.authProfileId in profileIds) ||
            srv.proxyKeyAlias == keyAlias
    }
}

/** Saved hosts that sign in through credential profile [profileId]. Deleting the profile is allowed; the delete dialog warns with this count. */
fun hostsUsingProfileCount(servers: List<ServerEntity>, profileId: Int): Int =
    servers.count { it.authType == "profile" && it.authProfileId == profileId }

/**
 * Why sign-in chosen as [authType] with [keyAlias]/[profileId] (and [proxyKeyAlias] for the
 * proxy/jump hop) cannot be saved against [keys]/[profiles], naming the credential that no
 * longer exists, or null when it still does. Existence cannot be pure-checked in the form's
 * draft check, so the host editor, the ViewModel's add/update entry points and the draft
 * connection test share this one check on the rows they already have — including the selected
 * profile's own key and the jump key, which each used to be re-derived (or missed) per caller.
 */
fun missingCredentialMessage(
    authType: String,
    keyAlias: String?,
    profileId: Int?,
    keys: List<SshKeyEntity>,
    profiles: List<CredentialProfileEntity>,
    proxyKeyAlias: String? = null,
): String? {
    val direct = when (authType) {
        "key" -> {
            val alias = keyAlias?.takeIf { it.isNotBlank() }
            when {
                alias == null -> "Select a key."
                keys.none { it.alias == alias } ->
                    "The SSH key \"$alias\" no longer exists. Choose another key or import it again."
                else -> null
            }
        }
        "profile" -> when {
            profileId == null -> "Select a credential profile."
            profiles.none { it.id == profileId } ->
                "The credential profile (id $profileId) no longer exists. Choose another profile or re-create it."
            else -> {
                // The profile's own key: a key profile whose key was deleted (or never chosen)
                // signs in with nothing, so the save/test must name it here too.
                val profile = profiles.first { it.id == profileId }
                val alias = profile.keyAlias?.takeIf { it.isNotBlank() }
                when {
                    profile.authType == "password" -> null
                    alias == null -> "Credential profile \"${profile.profileName}\" has no SSH key selected."
                    keys.none { it.alias == alias } ->
                        "Credential profile \"${profile.profileName}\" uses SSH key \"$alias\", which no longer exists."
                    else -> null
                }
            }
        }
        else -> null
    }
    if (direct != null) return direct
    val jumpAlias = proxyKeyAlias?.takeIf { it.isNotBlank() }
    return if (jumpAlias != null && keys.none { it.alias == jumpAlias }) {
        "The proxy/jump SSH key \"$jumpAlias\" no longer exists."
    } else {
        null
    }
}

/** What a saved host contributes to another host's proxy/jump fields when it is picked as the jump host. */
data class JumpHostFields(val host: String, val port: Int, val username: String, val keyAlias: String)

/**
 * [candidate]'s jump fields: its address and port, the user it signs in as (its credential
 * profile's, when it uses one), and its key alias when it signs in with a key directly or through
 * its profile. A password profile contributes its user only — never its password, which must not
 * be copied into a form field — and a missing profile falls back to the candidate's own user.
 */
fun jumpHostFields(candidate: ServerEntity, profiles: List<CredentialProfileEntity>): JumpHostFields {
    val profile = if (candidate.authType == "profile") {
        profiles.firstOrNull { it.id == candidate.authProfileId }
    } else {
        null
    }
    val keyAlias = when {
        candidate.authType == "key" -> candidate.authKeyAlias.orEmpty()
        profile != null && profile.authType != "password" -> profile.keyAlias.orEmpty()
        else -> ""
    }
    return JumpHostFields(candidate.host, candidate.port, profile?.username ?: candidate.username, keyAlias)
}
