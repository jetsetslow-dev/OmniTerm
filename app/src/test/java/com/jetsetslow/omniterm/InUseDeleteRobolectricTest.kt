package com.jetsetslow.omniterm

import android.app.Application
import android.net.Uri
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.CredentialProfileEntity
import com.jetsetslow.omniterm.data.KubeClusterEntity
import com.jetsetslow.omniterm.data.NetworkShareEntity
import com.jetsetslow.omniterm.data.ProxmoxServerEntity
import com.jetsetslow.omniterm.data.ResourceUser
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.data.SnmpDeviceEntity
import com.jetsetslow.omniterm.data.SshKeyEntity
import com.jetsetslow.omniterm.data.TelnetHostEntity
import com.jetsetslow.omniterm.data.TunnelEntity
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.BackupSelection
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executors

/**
 * A key, credential profile or tunnel something still uses is never deleted, whoever asks: the
 * repository refuses in the delete's own transaction and says what uses it. That holds for a
 * backup restored onto the phone too, since restored rows are counted like any other.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@OptIn(ExperimentalCoroutinesApi::class)
class InUseDeleteRobolectricTest {
    @get:Rule val keyStore = TestAndroidKeyStore()

    private val application get() = ApplicationProvider.getApplicationContext<Application>()

    private fun withRepo(block: suspend (AppRepository) -> Unit) = runBlocking {
        val db = AppDatabase.getDatabase(application)
        withContext(Dispatchers.IO) { db.clearAllTables() }
        try {
            block(AppRepository(db))
        } finally {
            withContext(Dispatchers.IO) { db.clearAllTables() }
        }
    }

    private fun withModel(block: suspend (AppViewModel, CoroutineDispatcher, AppRepository) -> Unit) = runBlocking {
        val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        Dispatchers.setMain(main)
        val store = ViewModelStore()
        val db = AppDatabase.getDatabase(application)
        try {
            withContext(Dispatchers.IO) { db.clearAllTables() }
            val model = withContext(main) { AppViewModel(application) }
            store.put("in-use", model)
            block(model, main, AppRepository(db))
        } finally {
            try {
                clearViewModelsAndAwaitTerminalJobs(store, main)
                withContext(Dispatchers.IO) { db.clearAllTables() }
            } finally {
                Dispatchers.resetMain()
                main.close()
            }
        }
    }

    private suspend fun AppRepository.key(alias: String): SshKeyEntity {
        insertKey(SshKeyEntity(alias = alias, keyType = "ED25519", privateKey = "fixture-private-$alias", publicKey = "fixture-public-$alias", fingerprint = "SHA256:$alias"))
        return getKeyByAlias(alias)!!
    }

    private suspend fun AppRepository.profile(name: String, keyAlias: String? = null): CredentialProfileEntity {
        val id = insertProfile(
            CredentialProfileEntity(
                profileName = name, username = "fixture-user",
                authType = if (keyAlias != null) "key" else "password",
                keyAlias = keyAlias, password = if (keyAlias == null) "fixture-profile-secret" else null,
            ),
        ).toInt()
        return getCredentialProfileById(id)!!
    }

    private suspend fun AppRepository.host(name: String, build: ServerEntity.() -> ServerEntity = { this }): Int =
        insertServer(ServerEntity(name = name, host = "$name.invalid", username = "fixture-user", authType = "password", authPassword = "fixture-secret").build()).toInt()

    private suspend fun AppRepository.sftpShare(name: String, profileId: Int? = null, tunnelId: Int? = null): Int =
        insertNetworkShare(
            NetworkShareEntity(name = name, protocol = "SFTP", address = "$name.invalid", port = 22, authProfileId = profileId, anonymous = profileId == null, tunnelId = tunnelId),
        ).toInt()

    private fun List<ResourceUser>.names() = map { it.name }.toSet()

    @Test
    fun aKeyIsKeptWhileAHostAJumpOrAProfileUsesIt() = withRepo { repo ->
        val signIn = repo.key("sign-in key")
        val jump = repo.key("jump key")
        val viaProfile = repo.key("profile key")
        val unused = repo.key("unused key")
        val signInHost = repo.host("signs in") { copy(authType = "key", authKeyAlias = signIn.alias, authPassword = null) }
        val jumpHost = repo.host("jumps") { copy(proxyType = "ssh", proxyHost = "bastion.invalid", proxyPort = 22, proxyKeyAlias = jump.alias) }
        val profile = repo.profile("Key profile", viaProfile.alias)

        assertEquals(setOf("signs in"), repo.deleteKey(signIn).names())
        assertEquals(setOf("jumps"), repo.deleteKey(jump).names())
        assertEquals(setOf("Key profile"), repo.deleteKey(viaProfile).names())
        assertNotNull(repo.getKeyByAlias(signIn.alias))
        assertNotNull(repo.getKeyByAlias(jump.alias))
        assertNotNull(repo.getKeyByAlias(viaProfile.alias))

        assertTrue(repo.deleteKey(unused).isEmpty())
        assertNull(repo.getKeyByAlias(unused.alias))

        // Once its users let go of it, it goes.
        repo.updateServer(repo.getServerById(signInHost)!!.copy(authType = "password", authPassword = "fixture-secret"))
        repo.updateServer(repo.getServerById(jumpHost)!!.copy(proxyType = "none", proxyKeyAlias = null))
        assertTrue(repo.deleteProfile(profile).isEmpty())
        assertTrue(repo.deleteKey(signIn).isEmpty())
        assertTrue(repo.deleteKey(jump).isEmpty())
        assertTrue(repo.deleteKey(viaProfile).isEmpty())
        assertTrue(repo.getAllKeys().isEmpty())
    }

    @Test
    fun aProfileIsKeptWhileAHostOrAShareUsesIt() = withRepo { repo ->
        val byHost = repo.profile("Host profile")
        val byShare = repo.profile("Share profile")
        val unused = repo.profile("Unused profile")
        repo.host("profiled") { copy(authType = "profile", authProfileId = byHost.id, authPassword = null) }
        // A share's profile counts even though no host uses it (the old count missed shares).
        repo.sftpShare("media", profileId = byShare.id)
        // A host that switched to a password keeps the old id; that is not a use.
        repo.host("switched") { copy(authType = "password", authProfileId = unused.id) }

        assertEquals(setOf("profiled"), repo.deleteProfile(byHost).names())
        assertEquals(setOf("media"), repo.deleteProfile(byShare).names())
        assertNotNull(repo.getCredentialProfileById(byHost.id))
        assertNotNull(repo.getCredentialProfileById(byShare.id))
        assertTrue(repo.deleteProfile(unused).isEmpty())
        assertNull(repo.getCredentialProfileById(unused.id))
    }

    @Test
    fun aTunnelIsKeptWhileAnythingGoesThroughIt() = withRepo { repo ->
        val tunnel = repo.insertTunnel(TunnelEntity(name = "Lab", config = "[Interface]\n# fixture\n"))
        repo.host("nas") { copy(tunnelId = tunnel) }
        repo.sftpShare("media", tunnelId = tunnel)
        repo.insertSnmpDevice(SnmpDeviceEntity(name = "switch", host = "switch.invalid", tunnelId = tunnel))
        repo.insertProxmoxServer(ProxmoxServerEntity(name = "pve", host = "pve.invalid", tunnelId = tunnel))
        repo.insertKubeCluster(KubeClusterEntity(name = "k8s", server = "https://k8s.invalid:6443", tunnelId = tunnel))
        repo.insertTelnetHost(TelnetHostEntity(name = "console", host = "console.invalid", port = 23, tunnelId = tunnel))
        assertEquals(setOf("nas", "media", "switch", "pve", "k8s", "console"), repo.deleteTunnel(tunnel).names())
        assertNotNull(repo.getTunnel(tunnel))
    }

    /** The ViewModel's delete reports the users and changes nothing; a delete that goes through reports none. */
    @Test
    fun theViewModelDeleteReportsWhatUsesIt() = withModel { model, main, repo ->
        val key = repo.key("used key")
        val profile = repo.profile("Key profile", key.alias)
        repo.sftpShare("media", profileId = profile.id)
        val refused = CompletableDeferred<List<ResourceUser>>()
        withContext(main) { model.deleteKey(key) { refused.complete(it) } }
        assertEquals(listOf("Key profile"), withTimeout(10_000) { refused.await() }.map { it.name })
        assertNotNull(repo.getKeyByAlias(key.alias))
        // Everything that uses it, the profile's share included, is what the dialog lists.
        assertEquals(setOf("Key profile", "media"), model.usageOf(com.jetsetslow.omniterm.data.SharedResource.Key(key.alias)).names())

        val tunnelRefusal = CompletableDeferred<String?>()
        val tunnel = repo.insertTunnel(TunnelEntity(name = "Lab", config = "[Interface]\n# fixture\n"))
        repo.host("nas") { copy(tunnelId = tunnel) }
        withContext(main) { model.deleteTunnel(tunnel) { tunnelRefusal.complete(it) } }
        assertEquals("Still used by nas. Change them to use something else, or nothing, first.", withTimeout(10_000) { tunnelRefusal.await() })

        val unused = repo.key("unused key")
        val deleted = CompletableDeferred<List<ResourceUser>>()
        withContext(main) { model.deleteKey(unused) { deleted.complete(it) } }
        assertTrue(withTimeout(10_000) { deleted.await() }.isEmpty())
        assertNull(repo.getKeyByAlias(unused.alias))
    }

    /** The way out for a key only a key profile uses: point the profile at another key, then delete. */
    @Test
    fun aKeyProfileCanMoveToAnotherKeySoTheOldOneCanGo() = withModel { model, main, repo ->
        val old = repo.key("old key")
        val new = repo.key("new key")
        val profile = repo.profile("Key profile", old.alias)
        val missing = CompletableDeferred<Pair<Boolean, String>>()
        withContext(main) { model.updateCredentialProfile(profile, "Key profile", "fixture-user", "", "no such key") { ok, m -> missing.complete(ok to m) } }
        assertEquals(false, withTimeout(10_000) { missing.await() }.first)
        assertEquals(old.alias, repo.getCredentialProfileById(profile.id)!!.keyAlias)

        val moved = CompletableDeferred<Pair<Boolean, String>>()
        withContext(main) { model.updateCredentialProfile(profile, "Key profile", "fixture-user", "", new.alias) { ok, m -> moved.complete(ok to m) } }
        val (ok, message) = withTimeout(10_000) { moved.await() }
        assertTrue(message, ok)
        assertTrue(repo.deleteKey(old).isEmpty())
        assertEquals(setOf("Key profile"), repo.deleteKey(new).names())
    }

    /** Restored rows are users like any other: a restore never leaves a deletable key, profile or tunnel behind a host. */
    @Test
    fun whatARestoredBackupUsesCannotBeDeleted() = withModel { model, main, repo ->
        val key = repo.key("restored key")
        val keyProfile = repo.profile("Restored key profile", key.alias)
        val passwordProfile = repo.profile("Restored share profile")
        val tunnel = repo.insertTunnel(TunnelEntity(name = "Restored tunnel", config = "[Interface]\n# fixture\n"))
        repo.host("restored host") { copy(authType = "profile", authProfileId = keyProfile.id, authPassword = null, tunnelId = tunnel) }
        repo.sftpShare("restored share", profileId = passwordProfile.id)

        val uri = Uri.parse("content://backup-fixture/in-use.json")
        val bytes = ByteArrayOutputStream()
        shadowOf(application.contentResolver).registerOutputStream(uri, bytes)
        val exported = CompletableDeferred<Pair<Boolean, String>>()
        withContext(main) { model.exportBackup(uri, PASSPHRASE, application, SELECTION) { ok, message -> exported.complete(ok to message) } }
        val (exportOk, exportMessage) = withTimeout(10_000) { exported.await() }
        assertTrue(exportMessage, exportOk)
        waitWhileOnMain(main) { model.backupExportRunning }

        withContext(Dispatchers.IO) { AppDatabase.getDatabase(application).clearAllTables() }
        val restored = CompletableDeferred<Pair<Boolean, String>>()
        withContext(main) { model.restoreEncryptedBackup(bytes.toString(Charsets.UTF_8), PASSPHRASE, SELECTION) { ok, message -> restored.complete(ok to message) } }
        val (restoreOk, restoreMessage) = withTimeout(10_000) { restored.await() }
        assertTrue(restoreMessage, restoreOk)
        waitWhileOnMain(main) { model.backupRestoreRunning }

        val restoredKey = repo.getKeyByAlias(key.alias)!!
        val profiles = repo.getAllProfiles().associateBy { it.profileName }
        val restoredTunnel = repo.getAllTunnels().single()
        assertEquals(setOf("Restored key profile"), repo.deleteKey(restoredKey).names())
        assertEquals(setOf("restored host"), repo.deleteProfile(profiles.getValue("Restored key profile")).names())
        assertEquals(setOf("restored share"), repo.deleteProfile(profiles.getValue("Restored share profile")).names())
        assertEquals(setOf("restored host"), repo.deleteTunnel(restoredTunnel.id).names())
        assertNotNull(repo.getKeyByAlias(key.alias))
        assertEquals(2, repo.getAllProfiles().size)
        assertNotNull(repo.getTunnel(restoredTunnel.id))
    }

    private companion object {
        const val PASSPHRASE = "in-use-delete-passphrase"
        val SELECTION = BackupSelection.NONE.copy(servers = true, sshKeys = true, credentialProfiles = true, networkShares = true)
    }
}
