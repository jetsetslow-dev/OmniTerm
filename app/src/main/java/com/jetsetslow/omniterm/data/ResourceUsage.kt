package com.jetsetslow.omniterm.data

/**
 * A saved thing other saved things point at: an SSH key (by alias), a credential profile or a
 * tunnel (by id). One of these is never deleted while anything still uses it ([ResourceUsage]).
 */
sealed interface SharedResource {
    data class Key(val alias: String) : SharedResource
    data class Profile(val id: Int) : SharedResource
    data class Tunnel(val id: Int) : SharedResource
}

/**
 * One saved thing that uses a [SharedResource]. [via] is the credential profile it uses a key
 * through, null when it uses the resource itself: only those ([direct]) stop a delete, since
 * changing the profile, not them, is what frees the key.
 */
data class ResourceUser(val kind: Kind, val id: Int, val name: String, val via: String? = null) {
    enum class Kind { HOST, PROFILE, SHARE, SNMP_DEVICE, PROXMOX_SERVER }

    val direct: Boolean get() = via == null
}

/**
 * The rows usage is read from. Only plaintext reference columns are read, so building it never
 * needs a secret decrypted: the repository passes its rows as stored.
 */
data class UsageRows(
    val servers: List<ServerEntity> = emptyList(),
    val profiles: List<CredentialProfileEntity> = emptyList(),
    val shares: List<NetworkShareEntity> = emptyList(),
    val snmpDevices: List<SnmpDeviceEntity> = emptyList(),
    val proxmoxServers: List<ProxmoxServerEntity> = emptyList(),
) {
    /** These rows with every secret column blanked, as a screen holds them: usage reads none of them. */
    fun referencesOnly() = UsageRows(
        servers = servers.map { it.copy(authPassword = null, sudoPassword = "", proxyPassword = "") },
        profiles = profiles.map { it.copy(password = null) },
        shares = shares.map { it.copy(password = "") },
        snmpDevices = snmpDevices.map { it.copy(community = "", authPassword = "", privPassword = "") },
        proxmoxServers = proxmoxServers.map { it.copy(tokenSecret = "") },
    )
}

/**
 * Who uses a key, credential profile or tunnel: the one count behind every delete refusal and every
 * "used by" line. A new reference column belongs here, in [usageOf]'s branch for what it points at,
 * and nowhere else.
 *
 * Telnet hosts, Kubernetes clusters, Wake-on-LAN targets and MCP reference none of the three.
 */
object ResourceUsage {

    fun usageOf(resource: SharedResource, rows: UsageRows): List<ResourceUser> = when (resource) {
        is SharedResource.Key -> keyUsers(resource.alias, rows)
        is SharedResource.Profile -> profileUsers(resource.id, rows, via = null)
        is SharedResource.Tunnel -> tunnelUsers(resource.id, rows)
    }.sortedWith(compareBy<ResourceUser> { !it.direct }.thenBy { it.kind }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.name })

    /** The users that stop [resource]'s delete: the ones using it themselves. */
    fun blockers(resource: SharedResource, rows: UsageRows): List<ResourceUser> = usageOf(resource, rows).filter { it.direct }

    /** How many saved hosts sign in with [resource], themselves or through a profile, for a list's "Used by N hosts". */
    fun hostCount(resource: SharedResource, rows: UsageRows): Int =
        usageOf(resource, rows).filter { it.kind == ResourceUser.Kind.HOST }.distinctBy { it.id }.size

    private fun keyUsers(alias: String, rows: UsageRows): List<ResourceUser> {
        if (alias.isBlank()) return emptyList()
        // A host's own sign-in key counts only while it signs in by key; its jump key counts
        // whenever it is set, since HostCredentials requires that key to exist whatever the proxy.
        // TODO(fix-jump-host-link): a host linked to a saved jump host (jumpHostId) signs its jump
        // hop in with that host's key; count it here, via the jump host, once that column exists.
        val hosts = rows.servers.filter { srv ->
            (srv.authType == "key" && srv.authKeyAlias == alias) || srv.proxyKeyAlias == alias
        }.map { ResourceUser(ResourceUser.Kind.HOST, it.id, it.name) }
        val keyProfiles = rows.profiles.filter { it.authType != "password" && it.keyAlias == alias }
        return hosts +
            keyProfiles.map { ResourceUser(ResourceUser.Kind.PROFILE, it.id, it.profileName) } +
            keyProfiles.flatMap { profileUsers(it.id, rows, via = it.profileName) }
    }

    private fun profileUsers(id: Int, rows: UsageRows, via: String?): List<ResourceUser> =
        rows.servers.filter { it.authType == "profile" && it.authProfileId == id }
            .map { ResourceUser(ResourceUser.Kind.HOST, it.id, it.name, via) } +
            rows.shares.filter { it.authProfileId == id }
                .map { ResourceUser(ResourceUser.Kind.SHARE, it.id, it.name, via) }

    private fun tunnelUsers(id: Int, rows: UsageRows): List<ResourceUser> =
        rows.servers.filter { it.tunnelId == id }.map { ResourceUser(ResourceUser.Kind.HOST, it.id, it.name) } +
            rows.shares.filter { it.tunnelId == id }.map { ResourceUser(ResourceUser.Kind.SHARE, it.id, it.name) } +
            rows.snmpDevices.filter { it.tunnelId == id }.map { ResourceUser(ResourceUser.Kind.SNMP_DEVICE, it.id, it.name) } +
            rows.proxmoxServers.filter { it.tunnelId == id }.map { ResourceUser(ResourceUser.Kind.PROXMOX_SERVER, it.id, it.name) }
}

/** One line saying why a delete was refused: what still uses it, and that those change first. */
fun inUseRefusal(users: List<ResourceUser>): String =
    "Still used by ${users.joinToString(", ") { it.name }}. Change them to use something else, or nothing, first."
