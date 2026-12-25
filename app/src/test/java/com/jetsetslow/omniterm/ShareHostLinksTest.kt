package com.jetsetslow.omniterm

import com.jetsetslow.omniterm.data.CredentialProfileEntity
import com.jetsetslow.omniterm.data.NetworkShareEntity
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.data.shares.ShareHostLinks
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What an SFTP share linked to a saved host keeps, shows and says ([ShareHostLinks]). */
class ShareHostLinksTest {
    private val host = ServerEntity(
        id = 5, name = "nas", host = "nas.invalid", port = 2222, username = "own", authType = "password",
        authPassword = "fixture-host-secret", tunnelId = 3, tunnelHost = "10.0.0.9",
    )
    private val typed = NetworkShareEntity(
        id = 1, name = "media", protocol = "SFTP", address = "old.invalid", port = 2022, sharePath = "srv/media", workgroup = "W",
        username = "typed", password = "fixture-typed-secret", authProfileId = 8, tunnelId = 9, tunnelHost = "10.9.9.9", notes = "n", hostId = 5,
    )

    @Test
    fun aLinkedShareIsStoredWithoutAnAddressLoginOrRoute() {
        assertEquals(
            NetworkShareEntity(id = 1, name = "media", protocol = "SFTP", address = "", port = 22, sharePath = "srv/media", anonymous = false, notes = "n", hostId = 5),
            ShareHostLinks.stored(typed),
        )
        assertEquals(typed.copy(hostId = null), ShareHostLinks.stored(typed.copy(hostId = null)))
        assertNull("only SFTP can use a host's login", ShareHostLinks.stored(typed.copy(protocol = "SMB")).hostId)
    }

    @Test
    fun aLinkedShareShowsItsHostAsItIsNowAndNeverItsSecret() {
        val shown = ShareHostLinks.shown(typed, listOf(host), emptyList())
        assertEquals(listOf("nas.invalid", 2222, "own", 3, "10.0.0.9"), listOf(shown.address, shown.port, shown.username, shown.tunnelId, shown.tunnelHost))
        assertEquals("", shown.password)
        assertNull(shown.authProfileId)

        val profile = CredentialProfileEntity(id = 8, profileName = "p", username = "from-profile", authType = "password", password = "fixture-profile-secret")
        val byProfile = ShareHostLinks.shown(typed, listOf(host.copy(authType = "profile", authProfileId = 8)), listOf(profile))
        assertEquals("from-profile" to "", byProfile.username to byProfile.password)

        assertEquals("a deleted host leaves no address to dial", "", ShareHostLinks.shown(typed, emptyList(), emptyList()).address)
    }

    @Test
    fun aShareWhoseHostIsGoneSaysSoInPlainWords() {
        val shown = ShareHostLinks.shown(typed, listOf(host), emptyList())
        assertNull(ShareHostLinks.problem(shown, host))
        assertTrue(ShareHostLinks.problem(shown, null).orEmpty().contains("no longer exists"))

        val detached = ShareHostLinks.detached(shown)
        assertEquals(listOf(null, "nas.invalid", 2222, 3), listOf(detached.hostId, detached.address, detached.port, detached.tunnelId))
        assertTrue(ShareHostLinks.problem(detached, null).orEmpty().contains("has no login"))
        assertFalse("a user name alone is a login", ShareHostLinks.needsLogin(detached.copy(username = "root")))
        assertFalse(ShareHostLinks.needsLogin(detached.copy(protocol = "SMB")))
    }
}
