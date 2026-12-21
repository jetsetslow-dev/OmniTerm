package com.jetsetslow.omniterm

import android.app.Application
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.data.AlertRuleEntity
import com.jetsetslow.omniterm.data.AnsiblePlaybookEntity
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.CredentialProfileEntity
import com.jetsetslow.omniterm.data.NetworkShareEntity
import com.jetsetslow.omniterm.data.PersistentSessionEntity
import com.jetsetslow.omniterm.data.PortForwardEntity
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.data.SshKeyEntity
import com.jetsetslow.omniterm.data.StackRegistryEntity
import com.jetsetslow.omniterm.data.TerraformConfigEntity
import com.jetsetslow.omniterm.data.TunnelEntity
import com.jetsetslow.omniterm.data.ssh.SshHostKeyTrust
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.Screen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.Executors

/**
 * The free build's "Choose host to keep" dialog removes every host but one. It used to delete every
 * SSH key the kept host did not use itself as well: keys a credential profile (and the shares on it)
 * still used, keys no host used yet, and generated keys that exist nowhere else. The limit is on
 * hosts only, so keys, profiles, shares and tunnels must all survive it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class HostLimitKeepsKeysRobolectricTest {

    @get:Rule val keyStore = TestAndroidKeyStore()

    private fun key(alias: String) = SshKeyEntity(
        alias = alias, keyType = "ED25519", privateKey = "fixture-private-$alias",
        publicKey = "ssh-ed25519 AAAA $alias", fingerprint = "fixture-fp-$alias",
    )

    @Test
    fun keepingOneHostKeepsEveryKeyProfileShareAndTunnel() = withModel { repository, keepOnly ->
        val keys = listOf("profile key", "removed host key", "standalone key")
        keys.forEach { repository.insertKey(key(it)) }
        val profileId = repository.insertProfile(
            CredentialProfileEntity(profileName = "Fixture profile", username = "fixture", authType = "key", keyAlias = "profile key"),
        ).toInt()
        repository.insertNetworkShare(
            NetworkShareEntity(name = "Fixture share", protocol = "SFTP", address = "share.invalid", port = 22, authProfileId = profileId, anonymous = false),
        )
        val tunnelId = repository.insertTunnel(TunnelEntity(name = "Fixture tunnel", config = "fixture-config"))
        val keep = repository.insertServer(host("Kept", "kept.invalid")).toInt()
        repository.insertServer(host("Removed", "removed.invalid").copy(authType = "key", authPassword = null, authKeyAlias = "removed host key", tunnelId = tunnelId))

        keepOnly(keep)

        assertEquals(listOf(keep), repository.getAllServers().map { it.id })
        assertEquals(
            "no key goes with the removed hosts, and each is still readable",
            keys.map { it to "fixture-private-$it" },
            repository.getAllKeys().map { it.alias to it.privateKey }.sortedBy { it.first },
        )
        assertEquals(listOf(profileId), repository.getAllProfiles().map { it.id })
        assertEquals(listOf("Fixture share"), repository.getAllNetworkShares().map { it.name })
        assertEquals(listOf(tunnelId), repository.getAllTunnels().map { it.id })
    }

    /** The other half: what is stored for a removed host does go, and nothing of the kept host's or of no host's. */
    @Test
    fun onlyWhatBelongsToARemovedHostGoesWithIt() = withModel { repository, keepOnly ->
        val keep = repository.insertServer(host("Kept", "kept.invalid")).toInt()
        val removed = repository.insertServer(host("Removed", "removed.invalid")).toInt()
        repository.insertServer(host("Same machine", "kept.invalid").copy(port = 2222))
        listOf(keep to "kept", removed to "removed").forEach { (id, name) ->
            repository.insertPortForward(PortForwardEntity(serverId = id, name = name, bindPort = 18080))
            repository.insertRule(AlertRuleEntity(serverId = id, metricName = "CPU Usage", thresholdValue = 90f, severity = "WARNING"))
            repository.upsertStacks(listOf(StackRegistryEntity(serverId = id, runtime = "docker", project = name, workingDir = "/srv", configFiles = "/srv/compose.yml")))
            repository.upsertPersistentSession(PersistentSessionEntity("omniterm-$name", id, name))
            repository.insertAnsiblePlaybook(AnsiblePlaybookEntity(name = name, controlHostId = id, rawYaml = "- hosts: all"))
            repository.insertTerraformConfig(TerraformConfigEntity(name = name, controlHostId = id, mainTf = ""))
            repository.insertSetting("sftp_bookmarks_$id", "/srv/$name")
        }
        repository.insertRule(AlertRuleEntity(serverId = 0, metricName = "CPU Usage", thresholdValue = 90f, severity = "WARNING"))
        // A share may have the same id as a removed host: its bookmarks are its own.
        repository.insertSetting("share_bookmarks_$removed", "/share")
        SshHostKeyTrust.replaceEntries(
            mapOf("kept.invalid|ssh-ed25519" to "AAAAkept", "removed.invalid|ssh-ed25519" to "AAAAremoved", "share.invalid|ssh-ed25519" to "AAAAshare"),
        )

        keepOnly(keep)

        assertEquals(listOf("kept"), repository.getAllPortForwards().map { it.name })
        assertEquals(listOf(0, keep), repository.getAllRules().map { it.serverId }.sorted())
        assertEquals(listOf("kept"), repository.getStacksForServer(keep).map { it.project })
        assertEquals(emptyList<String>(), repository.getStacksForServer(removed).map { it.project })
        assertEquals(listOf("kept"), repository.getPersistentSessions().map { it.serverName })
        assertEquals(listOf("kept"), repository.getAllAnsiblePlaybooks().map { it.name })
        assertEquals(listOf("kept"), repository.getAllTerraformConfigs().map { it.name })
        assertEquals("/srv/kept", repository.getSetting("sftp_bookmarks_$keep"))
        assertNull(repository.getSetting("sftp_bookmarks_$removed"))
        assertEquals("/share", repository.getSetting("share_bookmarks_$removed"))
        assertEquals(
            "the kept host's machine stays trusted though a removed host shares it",
            setOf("kept.invalid|ssh-ed25519", "share.invalid|ssh-ed25519"),
            SshHostKeyTrust.exportEntries().keys,
        )
    }

    private fun host(name: String, address: String) =
        ServerEntity(name = name, host = address, username = "fixture", authType = "password", authPassword = "fixture-secret")

    /** Runs [block] on an empty database; its second argument is the dialog's "Keep selected", waited for. */
    private fun withModel(block: suspend (AppRepository, suspend (Int) -> Unit) -> Unit) = runBlocking {
        val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        Dispatchers.setMain(main)
        val store = ViewModelStore()
        try {
            val application = ApplicationProvider.getApplicationContext<Application>()
            val db = AppDatabase.getDatabase(application)
            withContext(Dispatchers.IO) { db.clearAllTables() }
            val repository = AppRepository(db)
            val model = withContext(main) { AppViewModel(application, QuietHosts()) }
            store.put("test", model)
            block(repository) { keep ->
                withContext(main) {
                    model.navigateTo(Screen.Tools)
                    model.keepOnlyHostAfterLimitChange(keep)
                }
                // Back to Hosts is its last step, after everything it deletes.
                withTimeout(10_000) {
                    while (withContext(main) { model.currentScreen } != Screen.Servers) delay(20)
                }
            }
        } finally {
            try {
                clearViewModelsAndAwaitTerminalJobs(store, main)
            } finally {
                Dispatchers.resetMain()
                main.close()
            }
        }
    }
}
