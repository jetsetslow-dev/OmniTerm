package com.jetsetslow.omniterm.data

import androidx.sqlite.SQLiteConnection

/**
 * Runs [JumpHostLinks.migrationLinks] on the `servers`, `credential_profiles` and `ssh_keys` tables of [connection] and writes
 * the links, clearing the linked hosts' copied jump key (the linked host's own is used).
 * Returns how many hosts were linked. Encrypted columns are only tested for emptiness.
 */
internal fun JumpHostLinks.linkExistingJumpHosts(connection: SQLiteConnection) {
    val hosts = connection.rows(
        "SELECT id, name, host, port, username, authType, authKeyAlias, authProfileId, proxyType, proxyHost, " +
            "proxyPort, proxyUser, proxyPassword, proxyKeyAlias, jumpHostId, tunnelId FROM servers",
    ) {
        ServerEntity(
            id = int(0), name = text(1), host = text(2),
            port = int(3), username = text(4), authType = text(5),
            authKeyAlias = textOrNull(6),
            authProfileId = intOrNull(7),
            proxyType = text(8), proxyHost = text(9),
            proxyPort = int(10), proxyUser = text(11),
            proxyPassword = text(12),
            proxyKeyAlias = textOrNull(13),
            jumpHostId = intOrNull(14),
            tunnelId = intOrNull(15),
        )
    }
    val profiles = connection.rows("SELECT id, profileName, username, authType, keyAlias FROM credential_profiles") {
        CredentialProfileEntity(
            id = int(0), profileName = text(1), username = text(2), authType = text(3), keyAlias = textOrNull(4),
        )
    }
    val keys = connection.rows("SELECT alias FROM ssh_keys") {
        SshKeyEntity(alias = text(0), keyType = "", privateKey = "", publicKey = "", fingerprint = "")
    }
    migrationLinks(hosts, profiles, keys).forEach { (id, jumpId) ->
        connection.execSQL("UPDATE servers SET jumpHostId = ?, proxyKeyAlias = NULL WHERE id = ?", listOf(jumpId, id))
    }
}
