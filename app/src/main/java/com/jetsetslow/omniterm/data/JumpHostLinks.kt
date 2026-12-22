package com.jetsetslow.omniterm.data

import androidx.sqlite.db.SupportSQLiteDatabase
import com.jetsetslow.omniterm.data.tunnel.FirstHop
import com.jetsetslow.omniterm.data.tunnel.TunnelAddress
import com.jetsetslow.omniterm.data.tunnel.TunnelRules
import java.util.Locale

/**
 * A host's link to the saved host it jumps through ([ServerEntity.jumpHostId]): the rules every
 * place that writes or follows a link shares (the editor, quick connect, the connect-time
 * resolver in [HostCredentials], delete, backup/restore, ssh_config import and the one-time
 * database migration). A link carries no secret: the jump host's password and key stay on the
 * jump host's own row and are read only when a connection is built.
 */
object JumpHostLinks {
    /** Longest chain of links followed when looking for a loop; a longer one is treated as one. */
    @PublishedApi internal const val MAX_CHAIN = 64

    /** [srv]'s linked jump host id, or null when it has none or does not jump over SSH. */
    fun linkedId(srv: ServerEntity): Int? = srv.jumpHostId?.takeIf { srv.proxyType == "ssh" }

    /**
     * Why linking host [hostId] (named [hostName]) to jump host [jumpHostId] would make a loop, or
     * null when it does not: the host itself, or a jump host whose own links lead back to it.
     * [lookup] returns a saved host by id, or null when there is none. Inline so a caller can
     * look rows up from the database.
     */
    inline fun loopProblem(hostId: Int, hostName: String, jumpHostId: Int, lookup: (Int) -> ServerEntity?): String? {
        val names = mutableListOf(hostName)
        val seen = mutableSetOf(hostId)
        var current: Int? = jumpHostId
        var steps = 0
        while (current != null) {
            val row = lookup(current) ?: return null
            names += row.name
            if (!seen.add(current) || ++steps > MAX_CHAIN) {
                return "\"$hostName\" cannot use \"${names[1]}\" as its jump host: the jump hosts go round in a loop " +
                    "(${names.joinToString(" → ")}). Unlink one of them."
            }
            current = linkedId(row)
        }
        return null
    }

    /** Why host [hostName] cannot connect: the saved host it jumps through was deleted. */
    fun missingTargetMessage(hostName: String): String =
        "\"$hostName\" goes through a jump host that no longer exists. Edit the host to choose another jump host, or unlink it."

    /**
     * Why host [hostId] (named [hostName]) cannot be saved or connected with jump host
     * [jumpHostId] among [servers]: that host no longer exists, or the link closes a loop. Null when
     * there is no link or it is sound.
     */
    fun linkProblem(hostId: Int, hostName: String, jumpHostId: Int?, servers: List<ServerEntity>): String? {
        if (jumpHostId == null) return null
        val byId = servers.associateBy { it.id }
        if (jumpHostId !in byId) return missingTargetMessage(hostName)
        return loopProblem(hostId, hostName, jumpHostId) { byId[it] }
    }

    /**
     * The one saved host among [candidates] a jump to [host]:[port] as [user] names, or null when
     * none or more than one does (ambiguous: the jump stays manual). The address is compared as the
     * identity rules compare it (trimmed, case-insensitive), the user as the candidate signs in
     * (its credential profile's user, when it uses one). A candidate must use the same VPN tunnel
     * ([tunnelId], null = none) too: one private address can be a different machine on another network.
     */
    fun uniqueMatch(
        candidates: List<ServerEntity>,
        profiles: List<CredentialProfileEntity>,
        host: String,
        port: Int,
        user: String,
        tunnelId: Int? = null,
    ): ServerEntity? {
        val wantedHost = host.trim().lowercase(Locale.ROOT)
        if (wantedHost.isEmpty() || user.isBlank()) return null
        val matches = candidates.filter { c ->
            c.host.trim().lowercase(Locale.ROOT) == wantedHost && c.port == port &&
                jumpHostFields(c, profiles).username == user
        }
        return matches.singleOrNull()?.takeIf { it.tunnelId == tunnelId }
    }

    /**
     * The links the one-time migration sets, host id to jump host id. A host is linked only when
     * its manual SSH jump names exactly one saved host by address, port and user, it has no jump
     * password of its own (linking would stop using it) and no jump key other than the one that
     * host signs in with. The saved host's own key and profile must still exist among [keys] and
     * [profiles], or a jump that worked would stop working. Any other host, and one whose link would
     * close a loop, stays manual.
     */
    fun migrationLinks(
        rows: List<ServerEntity>,
        profiles: List<CredentialProfileEntity>,
        keys: List<SshKeyEntity> = emptyList(),
    ): Map<Int, Int> {
        val links = mutableMapOf<Int, Int>()
        val byId = rows.associateBy { it.id }
        for (row in rows.sortedBy { it.id }) {
            if (row.proxyType != "ssh" || row.jumpHostId != null || row.proxyHost.isBlank()) continue
            if (row.proxyPassword.isNotEmpty()) continue
            val profile = profiles.firstOrNull { row.authType == "profile" && it.id == row.authProfileId }
            val user = row.proxyUser.ifBlank { HostCredentials.loginName(row, profile) }
            val match = uniqueMatch(rows.filter { it.id != row.id }, profiles, row.proxyHost, row.proxyPort, user, row.tunnelId) ?: continue
            if (missingCredentialMessage(match.authType, match.authKeyAlias, match.authProfileId, keys, profiles) != null) continue
            val ownKey = row.proxyKeyAlias?.takeIf { it.isNotBlank() }
            if (ownKey != null && ownKey != jumpHostFields(match, profiles).keyAlias) continue
            val loop = loopProblem(row.id, row.name, match.id) { id ->
                byId[id]?.let { r -> links[id]?.let { r.copy(proxyType = "ssh", jumpHostId = it) } ?: r }
            }
            if (loop == null) links[row.id] = match.id
        }
        return links
    }

    /**
     * Runs [migrationLinks] on the `servers`, `credential_profiles` and `ssh_keys` tables of [db] and writes
     * the links, clearing the linked hosts' copied jump key (the linked host's own is used).
     * Returns how many hosts were linked. Encrypted columns are only tested for emptiness.
     */
    internal fun linkExistingJumpHosts(db: SupportSQLiteDatabase): Int {
        val rows = mutableListOf<ServerEntity>()
        db.query(
            "SELECT id, name, host, port, username, authType, authKeyAlias, authProfileId, proxyType, proxyHost, " +
                "proxyPort, proxyUser, proxyPassword, proxyKeyAlias, jumpHostId, tunnelId FROM servers",
        ).use { c ->
            while (c.moveToNext()) {
                rows += ServerEntity(
                    id = c.getInt(0), name = c.getString(1).orEmpty(), host = c.getString(2).orEmpty(),
                    port = c.getInt(3), username = c.getString(4).orEmpty(), authType = c.getString(5).orEmpty(),
                    authKeyAlias = if (c.isNull(6)) null else c.getString(6),
                    authProfileId = if (c.isNull(7)) null else c.getInt(7),
                    proxyType = c.getString(8).orEmpty(), proxyHost = c.getString(9).orEmpty(),
                    proxyPort = c.getInt(10), proxyUser = c.getString(11).orEmpty(),
                    proxyPassword = c.getString(12).orEmpty(),
                    proxyKeyAlias = if (c.isNull(13)) null else c.getString(13),
                    jumpHostId = if (c.isNull(14)) null else c.getInt(14),
                    tunnelId = if (c.isNull(15)) null else c.getInt(15),
                )
            }
        }
        val profiles = mutableListOf<CredentialProfileEntity>()
        db.query("SELECT id, profileName, username, authType, keyAlias FROM credential_profiles").use { c ->
            while (c.moveToNext()) {
                profiles += CredentialProfileEntity(
                    id = c.getInt(0), profileName = c.getString(1).orEmpty(), username = c.getString(2).orEmpty(),
                    authType = c.getString(3).orEmpty(), keyAlias = if (c.isNull(4)) null else c.getString(4),
                )
            }
        }
        val keys = mutableListOf<SshKeyEntity>()
        db.query("SELECT alias FROM ssh_keys").use { c ->
            while (c.moveToNext()) {
                keys += SshKeyEntity(alias = c.getString(0).orEmpty(), keyType = "", privateKey = "", publicKey = "", fingerprint = "")
            }
        }
        val links = migrationLinks(rows, profiles, keys)
        links.forEach { (id, jumpId) ->
            db.execSQL("UPDATE servers SET jumpHostId = ?, proxyKeyAlias = NULL WHERE id = ?", arrayOf<Any>(jumpId, id))
        }
        return links.size
    }

    /**
     * [dependent] with its link to [target] replaced by a manual jump to [target]'s current address,
     * port, user and key alias: what a host keeps when its jump host is deleted or is not part of a
     * restore. The jump host's password is never copied; the manual jump asks for it, or signs in with
     * the key, as a manual jump does.
     */
    fun detached(dependent: ServerEntity, target: ServerEntity?, profiles: List<CredentialProfileEntity>): ServerEntity {
        val fields = target?.let { jumpHostFields(it, profiles) }
        return dependent.copy(
            jumpHostId = null,
            proxyHost = fields?.host ?: dependent.proxyHost,
            proxyPort = fields?.port ?: dependent.proxyPort,
            proxyUser = fields?.username ?: dependent.proxyUser,
            proxyKeyAlias = fields?.keyAlias?.takeIf { it.isNotBlank() } ?: dependent.proxyKeyAlias,
        ).carryUnreadableFlagFrom(dependent)
    }

    /**
     * The jump route [srv] shows and exports (an OpenSSH `-J`, a backup's fallback fields): its
     * linked jump host's current fields when it has one among [servers], else its own manual fields.
     */
    fun shownJump(srv: ServerEntity, servers: List<ServerEntity>, profiles: List<CredentialProfileEntity>): JumpHostFields {
        val target = linkedId(srv)?.let { id -> servers.firstOrNull { it.id == id } }
        return target?.let { jumpHostFields(it, profiles) }
            ?: JumpHostFields(srv.proxyHost, srv.proxyPort, srv.proxyUser, srv.proxyKeyAlias.orEmpty())
    }

    /** Where a host going through tunnel [tunnelId] (null: directly) dials its linked jump host [jump] ([TunnelRules.linkedJumpAddress]). */
    fun addressFrom(jump: ServerEntity, tunnelId: Int?): TunnelAddress =
        TunnelRules.linkedJumpAddress(tunnelId, jump.host, jump.tunnelId, jump.tunnelHost)

    /**
     * Where [srv]'s connection starts through its tunnel: at its linked jump host as it is now among
     * [servers] (the address kept beside the link is an old copy and is not dialled), its typed proxy
     * or jump host, or itself.
     */
    fun firstHop(srv: ServerEntity, servers: List<ServerEntity>): FirstHop {
        val jump = linkedId(srv)?.let { id -> servers.firstOrNull { it.id == id } }
        return TunnelRules.firstHop(srv.proxyType, srv.proxyHost, srv.host, srv.tunnelHost, jump?.let { addressFrom(it, srv.tunnelId) })
    }

    /**
     * The links a restore sets once its hosts are in: [pending] maps each restored host's new id to
     * its jump host's id in the backup, [idMap] backup ids to ids here (restored or already saved),
     * and [servers] are the hosts here now. A jump host that is neither restored nor already here,
     * and a link that would close a loop, are left out: that host keeps the jump host's copied
     * address from the backup as a manual jump.
     */
    fun restoredLinks(pending: Map<Int, Int>, idMap: Map<Int, Int>, servers: List<ServerEntity>): Map<Int, Int> {
        val byId = servers.associateBy { it.id }.toMutableMap()
        val links = mutableMapOf<Int, Int>()
        for ((newId, oldJumpId) in pending.toSortedMap()) {
            val host = byId[newId] ?: continue
            val target = idMap[oldJumpId]?.takeIf { it in byId } ?: continue
            if (loopProblem(newId, host.name, target) { byId[it] } != null) continue
            links[newId] = target
            byId[newId] = host.copy(proxyType = "ssh", jumpHostId = target)
        }
        return links
    }

    /** Saved hosts whose jump host is one of [ids]: they lose the link when those hosts are deleted. */
    fun dependentsOf(servers: List<ServerEntity>, ids: Set<Int>): List<ServerEntity> =
        servers.filter { it.id !in ids && linkedId(it) in ids }
}
