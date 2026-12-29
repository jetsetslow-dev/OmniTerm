package com.jetsetslow.omniterm.data

/**
 * The sudo password to use on [srv] now. A screen or a long run can hold a copy of the host from
 * before its password was added or changed, so the saved host is read again, as long as it is still
 * the same machine.
 */
suspend fun AppRepository.sudoPasswordOf(srv: ServerEntity): String {
    val saved = getServerById(srv.id)?.takeIf { it.host == srv.host && it.port == srv.port } ?: srv
    return SudoPasswords.of(saved, SudoPasswords.linkedProfileId(saved)?.let { getCredentialProfileById(it) })
}
