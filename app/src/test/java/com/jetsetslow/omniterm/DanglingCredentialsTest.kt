package com.jetsetslow.omniterm

import com.jetsetslow.omniterm.data.CredentialProfileEntity
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.data.SshKeyEntity
import com.jetsetslow.omniterm.data.hostsUsingKeyCount
import com.jetsetslow.omniterm.data.hostsUsingProfileCount
import com.jetsetslow.omniterm.data.jumpHostFields
import com.jetsetslow.omniterm.data.missingCredentialMessage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The pure halves of the dangling-credential guards: the delete dialogs' dependent-host counts,
 * the save refusal for a key/profile that no longer exists, and the jump pickers' field
 * resolution through a candidate's credential profile. The database-backed halves (building
 * credentials, the host editor) are covered in HostCredentialsRobolectricTest and
 * HostEditorActionsRobolectricTest.
 */
class DanglingCredentialsTest {

    private val keyProfile = CredentialProfileEntity(
        id = 7, profileName = "Key profile", username = "profile-user", authType = "key", keyAlias = "fixturekey",
    )
    private val passwordProfile = CredentialProfileEntity(
        id = 8, profileName = "Password profile", username = "password-user", authType = "password",
        password = "fixture-secret",
    )
    private val profiles = listOf(keyProfile, passwordProfile)
    private val keys = listOf(
        SshKeyEntity(alias = "fixturekey", keyType = "ED25519", privateKey = "k", publicKey = "p", fingerprint = "f"),
    )

    private fun server(
        id: Int,
        name: String = "Host $id",
        authType: String = "password",
        username: String = "direct-user",
        authKeyAlias: String? = null,
        authProfileId: Int? = null,
        proxyKeyAlias: String? = null,
    ) = ServerEntity(
        id = id, name = name, host = "host$id.invalid", username = username,
        authType = authType, authKeyAlias = authKeyAlias, authProfileId = authProfileId,
        proxyType = if (proxyKeyAlias != null) "ssh" else "none",
        proxyKeyAlias = proxyKeyAlias,
    )

    @Test
    fun keyCountCoversDirectProfileAndJumpUses() {
        val servers = listOf(
            server(1, authType = "key", authKeyAlias = "fixturekey"),
            server(2, authType = "key", authKeyAlias = "otherkey"),
            server(3, authType = "profile", authProfileId = 7),
            server(4, authType = "profile", authProfileId = 8),
            server(5, proxyKeyAlias = "fixturekey"),
            server(6),
        )
        assertEquals(3, hostsUsingKeyCount(servers, profiles, "fixturekey"))
        assertEquals(0, hostsUsingKeyCount(servers, profiles, "unusedkey"))
    }

    @Test
    fun profileCountCoversOnlyItsHosts() {
        val servers = listOf(
            server(1, authType = "profile", authProfileId = 7),
            server(2, authType = "profile", authProfileId = 7),
            server(3, authType = "profile", authProfileId = 8),
            server(4, authType = "key", authKeyAlias = "fixturekey"),
        )
        assertEquals(2, hostsUsingProfileCount(servers, 7))
        assertEquals(1, hostsUsingProfileCount(servers, 8))
        assertEquals(0, hostsUsingProfileCount(servers, 99))
    }

    @Test
    fun jumpFieldsResolveThroughAKeyProfile() {
        val candidate = server(1, authType = "profile", username = "", authProfileId = 7)
            .copy(host = "jump.invalid", port = 2222)
        val fields = jumpHostFields(candidate, profiles)
        assertEquals("jump.invalid", fields.host)
        assertEquals(2222, fields.port)
        assertEquals("profile-user", fields.username)
        assertEquals("fixturekey", fields.keyAlias)
    }

    @Test
    fun jumpFieldsForAPasswordProfileSetTheUserOnly() {
        val candidate = server(1, authType = "profile", username = "", authProfileId = 8)
        val fields = jumpHostFields(candidate, profiles)
        assertEquals("password-user", fields.username)
        // Never a key, and no password field exists to leak the profile password into.
        assertEquals("", fields.keyAlias)
    }

    @Test
    fun jumpFieldsForDirectCandidatesCopyAsBefore() {
        val keyCandidate = server(1, authType = "key", authKeyAlias = "fixturekey")
        assertEquals("direct-user", jumpHostFields(keyCandidate, profiles).username)
        assertEquals("fixturekey", jumpHostFields(keyCandidate, profiles).keyAlias)

        val passwordCandidate = server(2, authType = "password")
        assertEquals("direct-user", jumpHostFields(passwordCandidate, profiles).username)
        assertEquals("", jumpHostFields(passwordCandidate, profiles).keyAlias)
    }

    @Test
    fun jumpFieldsWithAMissingProfileFallBackToTheCandidateUser() {
        val candidate = server(1, authType = "profile", username = "stored-user", authProfileId = 99)
        val fields = jumpHostFields(candidate, profiles)
        assertEquals("stored-user", fields.username)
        assertEquals("", fields.keyAlias)
    }

    @Test
    fun missingCredentialMessageNamesTheMissingKeyAndProfile() {
        assertNull(missingCredentialMessage("key", "fixturekey", null, keys, profiles))
        assertNull(missingCredentialMessage("profile", null, 7, keys, profiles))
        assertNull(missingCredentialMessage("password", null, null, keys, profiles))

        val missingKey = missingCredentialMessage("key", "gonekey", null, keys, profiles)
        assertNotNull(missingKey)
        assertTrue(missingKey!!, missingKey.contains("gonekey"))
        assertTrue(missingKey, missingKey.contains("no longer exists"))

        val missingProfile = missingCredentialMessage("profile", null, 42, keys, profiles)
        assertNotNull(missingProfile)
        assertTrue(missingProfile!!, missingProfile.contains("42"))
        assertTrue(missingProfile, missingProfile.contains("no longer exists"))
    }

    @Test
    fun missingCredentialMessageNamesTheProfilesOwnKeyAndTheJumpKey() {
        // The selected profile exists and its key is present: fine, with or without a jump key.
        assertNull(missingCredentialMessage("profile", null, 7, keys, profiles))
        assertNull(missingCredentialMessage("password", null, null, keys, profiles, proxyKeyAlias = "fixturekey"))

        // The profile's own key was deleted after the profile (and host) picked it.
        val goneProfileKey = missingCredentialMessage("profile", null, 7, keys.filterNot { it.alias == "fixturekey" }, profiles)
        assertNotNull(goneProfileKey)
        assertTrue(goneProfileKey!!, goneProfileKey.contains("Key profile"))
        assertTrue(goneProfileKey, goneProfileKey.contains("fixturekey"))
        assertTrue(goneProfileKey, goneProfileKey.contains("no longer exists"))

        // A key profile that never had a key selected.
        val keyless = CredentialProfileEntity(
            id = 9, profileName = "Keyless profile", username = "profile-user", authType = "key", keyAlias = null,
        )
        val noKeySelected = missingCredentialMessage("profile", null, 9, keys, profiles + keyless)
        assertNotNull(noKeySelected)
        assertTrue(noKeySelected!!, noKeySelected.contains("Keyless profile"))
        assertTrue(noKeySelected, noKeySelected.contains("no SSH key selected"))

        // A password profile never needs a key of its own.
        assertNull(missingCredentialMessage("profile", null, 8, keys, profiles))

        // The jump/proxy key: checked for every sign-in type, named as the jump key.
        val goneJumpKey = missingCredentialMessage("password", null, null, keys, profiles, proxyKeyAlias = "gonejump")
        assertNotNull(goneJumpKey)
        assertTrue(goneJumpKey!!, goneJumpKey.contains("gonejump"))
        assertTrue(goneJumpKey, goneJumpKey.contains("proxy/jump"))
        assertTrue(goneJumpKey, goneJumpKey.contains("no longer exists"))

        // The direct credential wins over the jump key when both are gone.
        val directFirst = missingCredentialMessage("key", "gonekey", null, keys, profiles, proxyKeyAlias = "gonejump")
        assertNotNull(directFirst)
        assertTrue(directFirst!!, directFirst.contains("gonekey"))
    }
}
