package com.jetsetslow.omniterm

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.CredentialProfileEntity
import com.jetsetslow.omniterm.data.HostCredentials
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.data.SshKeyEntity
import com.jetsetslow.omniterm.data.build
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A host whose key or credential profile was deleted after it was saved builds an explicit error
 * naming the missing credential, instead of blank credentials that surface as a generic sign-in
 * failure. Deleting the credential itself stays allowed (the Tools dialogs warn with the
 * dependent-host count); these hosts are broken-but-named until edited.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class HostCredentialsRobolectricTest {

    @get:Rule val keyStore = TestAndroidKeyStore()

    private val application: Application get() = ApplicationProvider.getApplicationContext()
    private val repository: AppRepository get() = AppRepository(AppDatabase.getDatabase(application))

    @Before
    fun clearTables() {
        runBlocking { withContext(Dispatchers.IO) { AppDatabase.getDatabase(application).clearAllTables() } }
    }

    private fun insertFixtureKey(): SshKeyEntity = runBlocking {
        repository.insertKey(
            SshKeyEntity(
                alias = "fixturekey",
                keyType = "ED25519",
                privateKey = "fixture-private-key",
                publicKey = "fixture-public-key",
                fingerprint = "fixture-fingerprint",
            ),
        )
        repository.getKeyByAlias("fixturekey")!!
    }

    private fun insertFixtureProfile(keyAlias: String?): CredentialProfileEntity = runBlocking {
        val id = repository.insertProfile(
            CredentialProfileEntity(
                profileName = "Fixture profile",
                username = "fixture-user",
                authType = if (keyAlias != null) "key" else "password",
                keyAlias = keyAlias,
                password = "fixture-profile-secret",
            ),
        )
        repository.getCredentialProfileById(id.toInt())!!
    }

    private fun buildError(server: ServerEntity): String = runBlocking {
        try {
            HostCredentials.build(repository, server, posixShell = false)
            fail("credentials built for a host whose credential was deleted")
            ""
        } catch (error: IllegalArgumentException) {
            error.message.orEmpty()
        }
    }

    @Test
    fun existingCredentialsStillBuild() {
        val key = insertFixtureKey()
        val direct = ServerEntity(
            name = "Direct fixture", host = "direct.invalid", username = "fixture-user",
            authType = "key", authKeyAlias = key.alias,
        )
        val built = runBlocking { HostCredentials.build(repository, direct, posixShell = false) }
        assertEquals("fixture-private-key", built.privateKeyPem)

        val profile = insertFixtureProfile(keyAlias = null)
        val indirect = ServerEntity(
            name = "Indirect fixture", host = "indirect.invalid", username = "",
            authType = "profile", authProfileId = profile.id,
        )
        val builtIndirect = runBlocking { HostCredentials.build(repository, indirect, posixShell = false) }
        assertEquals("fixture-user", builtIndirect.username)
        assertEquals("fixture-profile-secret", builtIndirect.password)
    }

    @Test
    fun deleteKeyUsedByHostLeavesExplicitError() {
        val key = insertFixtureKey()
        val host = ServerEntity(
            name = "Key fixture", host = "key.invalid", username = "fixture-user",
            authType = "key", authKeyAlias = key.alias,
        )
        runBlocking { repository.deleteKey(key) }

        val message = buildError(host)
        assertTrue(message, message.contains("Key fixture"))
        assertTrue(message, message.contains("fixturekey"))
        assertTrue(message, message.contains("no longer exists"))
    }

    @Test
    fun deleteProfileUsedByHostLeavesExplicitError() {
        val profile = insertFixtureProfile(keyAlias = null)
        val host = ServerEntity(
            name = "Profile fixture", host = "profile.invalid", username = "",
            authType = "profile", authProfileId = profile.id,
        )
        runBlocking { repository.deleteProfile(profile) }

        val message = buildError(host)
        assertTrue(message, message.contains("Profile fixture"))
        assertTrue(message, message.contains("no longer exists"))
        assertTrue(message, message.contains(profile.id.toString()))
    }

    @Test
    fun deleteKeyUsedByProfileLeavesExplicitError() {
        val key = insertFixtureKey()
        val profile = insertFixtureProfile(keyAlias = key.alias)
        val host = ServerEntity(
            name = "Profile key fixture", host = "profilekey.invalid", username = "",
            authType = "profile", authProfileId = profile.id,
        )
        // The repository refuses to delete a key a profile uses, so the dangling state only comes
        // from data saved before that (or a partial restore): made here under the repository.
        runBlocking { AppDatabase.getDatabase(application).sshKeyDao().deleteKey(key) }

        val message = buildError(host)
        assertTrue(message, message.contains("Fixture profile"))
        assertTrue(message, message.contains("fixturekey"))
        assertTrue(message, message.contains("no longer exists"))
    }

    @Test
    fun unreadableStoredHostPasswordIsNamed() {
        val id = runBlocking {
            val hostId = repository.insertServer(
                ServerEntity(
                    name = "Unreadable fixture", host = "unreadable.invalid", username = "fixture-user",
                    authType = "password", authPassword = "fixture-secret",
                ),
            ).toInt()
            // Corrupt the stored ciphertext (a lost Keystore key): it now reads back blank.
            val db = AppDatabase.getDatabase(application)
            val raw = db.serverDao().getServerById(hostId)!!
            db.serverDao().updateServer(raw.copy(authPassword = "enc:v1:AAAAcorruptAAAA"))
            hostId
        }
        val host = runBlocking { repository.getServerById(id)!! }
        assertTrue("the unreadable state is flagged, not blank-as-if-none", host.authPasswordUnreadable)
        assertEquals(null, host.authPassword)

        val message = buildError(host)
        assertTrue(message, message.contains("Unreadable fixture"))
        assertTrue(message, message.contains("unreadable"))
    }

    @Test
    fun unreadableStoredProfilePasswordIsNamed() {
        val profile = insertFixtureProfile(keyAlias = null)
        runBlocking {
            val db = AppDatabase.getDatabase(application)
            val raw = db.credentialProfileDao().getProfileById(profile.id)!!
            db.credentialProfileDao().insertProfile(raw.copy(password = "enc:v1:AAAAcorruptAAAA"))
        }
        val readBack = runBlocking { repository.getCredentialProfileById(profile.id)!! }
        assertTrue(readBack.passwordUnreadable)
        assertEquals(null, readBack.password)

        val host = ServerEntity(
            name = "Profile unreadable fixture", host = "profileunreadable.invalid", username = "",
            authType = "profile", authProfileId = profile.id,
        )
        val message = buildError(host)
        assertTrue(message, message.contains("Fixture profile"))
        assertTrue(message, message.contains("unreadable"))
    }

    @Test
    fun deleteProxyKeyLeavesExplicitError() {
        val key = insertFixtureKey()
        val host = ServerEntity(
            name = "Jump fixture", host = "jump.invalid", username = "fixture-user",
            authType = "password", authPassword = "fixture-secret",
            proxyType = "ssh", proxyHost = "jumpbox.invalid", proxyPort = 22, proxyKeyAlias = key.alias,
        )
        runBlocking { repository.deleteKey(key) }

        val message = buildError(host)
        assertTrue(message, message.contains("fixturekey"))
        assertTrue(message, message.contains("proxy/jump"))
        assertTrue(message, message.contains("no longer exists"))
    }
}
