package com.jetsetslow.omniterm.data

import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * Runs [JumpHostLinks.migrationLinks] on the `servers`, `credential_profiles` and `ssh_keys` tables of [db] and writes
 * the links, clearing the linked hosts' copied jump key (the linked host's own is used).
 * Returns how many hosts were linked. Encrypted columns are only tested for emptiness.
 */
internal fun JumpHostLinks.linkExistingJumpHosts(db: SupportSQLiteDatabase): Int {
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
