package com.jetsetslow.omniterm.data

/** Where the sudo password of a host comes from, for the screens that say so. Never the password itself. */
sealed interface SudoPasswordSource {
    /** The host has its own. */
    data object Host : SudoPasswordSource

    /** The host has none, and its credential profile [name] has one; [unreadable] when this phone cannot decrypt it. */
    data class Profile(val name: String, val unreadable: Boolean = false) : SudoPasswordSource

    /** Neither has one. */
    data object None : SudoPasswordSource
}

/**
 * The one rule for a host's sudo password: its own when it has one, else its credential profile's.
 * It answers with the password only, never with a host that holds it, so the profile's password
 * cannot be saved into the host by a later edit, copy or backup.
 */
object SudoPasswords {
    /** The profile whose sudo password [srv] may use: the one it signs in with. */
    fun linkedProfileId(srv: ServerEntity): Int? = srv.authProfileId?.takeIf { srv.authType == "profile" }

    fun of(srv: ServerEntity, profile: CredentialProfileEntity?): String =
        srv.sudoPassword.ifBlank { linked(srv, profile)?.sudoPassword?.takeIf { it.isNotBlank() }.orEmpty() }

    fun source(srv: ServerEntity, profile: CredentialProfileEntity?): SudoPasswordSource =
        if (srv.sudoPassword.isNotBlank()) SudoPasswordSource.Host else source(linked(srv, profile))

    /** What [profile] gives a host that uses it and has none of its own. */
    fun source(profile: CredentialProfileEntity?): SudoPasswordSource = when {
        profile == null -> SudoPasswordSource.None
        profile.sudoPasswordUnreadable -> SudoPasswordSource.Profile(profile.profileName, unreadable = true)
        profile.sudoPassword.isNullOrBlank() -> SudoPasswordSource.None
        else -> SudoPasswordSource.Profile(profile.profileName)
    }

    private fun linked(srv: ServerEntity, profile: CredentialProfileEntity?) = profile?.takeIf { it.id == linkedProfileId(srv) }
}

/**
 * The sudo password to use on [srv] now. A screen or a long run can hold a copy of the host from
 * before its password was added or changed, so the saved host is read again, as long as it is still
 * the same machine.
 */
suspend fun AppRepository.sudoPasswordOf(srv: ServerEntity): String {
    val saved = getServerById(srv.id)?.takeIf { it.host == srv.host && it.port == srv.port } ?: srv
    return SudoPasswords.of(saved, SudoPasswords.linkedProfileId(saved)?.let { getCredentialProfileById(it) })
}
