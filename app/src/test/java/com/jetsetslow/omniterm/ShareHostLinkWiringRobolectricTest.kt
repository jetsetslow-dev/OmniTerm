package com.jetsetslow.omniterm

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.NetworkShareEntity
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.data.ssh.JschSftp
import com.jetsetslow.omniterm.data.ssh.SshCredentials
import com.jetsetslow.omniterm.text.ResourceTexts
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.ConfirmController
import com.jetsetslow.omniterm.ui.HostDisplay
import com.jetsetslow.omniterm.ui.hostDeleteMessage
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * An SFTP share that uses a saved host: it is saved without a login of its own, connects exactly as
 * the host does (jump host, key trust and all), follows the host's edits, needs a login once the host
 * is deleted, and is re-pointed at the restored host by a backup.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@OptIn(ExperimentalCoroutinesApi::class)
class ShareHostLinkWiringRobolectricTest {
    @get:Rule val keyStore = TestAndroidKeyStore()

    private val application: Application get() = ApplicationProvider.getApplicationContext()

    @Test
    fun linkingASavedShareClearsItsOwnLogin() = withAppModel { model, _, repo ->
        val host = repo.insertServer(nas()).toInt()
        val id = repo.insertNetworkShare(typed()).toInt()
        val saved = model.persistNetworkShare(typed().copy(id = id, hostId = host)) { error(it) }
        assertEquals("nas.invalid", saved?.address)

        val row = AppDatabase.getDatabase(application).networkShareDao().getById(id)!!
        assertEquals(listOf(host, "", 22, "", ""), listOf(row.hostId, row.address, row.port, row.username, row.password))
        assertNull(row.authProfileId)
        assertTrue("no credential profile is made for it", repo.getAllProfiles().isEmpty())

        var refusal = ""
        assertNull(model.persistNetworkShare(typed().copy(hostId = host + 100)) { refusal = it })
        assertTrue(refusal, "no longer exists" in refusal)
        val smb = model.persistNetworkShare(typed().copy(protocol = "SMB", hostId = host)) { error(it) }
        assertNull("another protocol cannot use the host", smb!!.hostId)
    }

    @Test
    fun aLinkedShareConnectsAsItsHostDoesAndFollowsItsEdits() = withAppModel { model, main, repo ->
        val jump = repo.insertServer(ServerEntity(name = "bastion", host = "bastion.invalid", port = 2203, username = "j", authType = "password", authPassword = "fixture-jump-secret")).toInt()
        val host = repo.insertServer(
            nas().copy(proxyType = "ssh", proxyHost = "bastion.invalid", proxyPort = 2203, proxyUser = "j", jumpHostId = jump),
        ).toInt()
        repo.insertNetworkShare(typed().copy(hostId = host))

        val before = credentialsOf(model, share(repo))
        assertEquals(
            listOf("nas.invalid", 2222, "admin", "fixture-host-secret", "bastion.invalid", "fixture-jump-secret"),
            listOf(before.host, before.port, before.username, before.password, before.proxyHost, before.proxyPassword),
        )

        val edited = CompletableDeferred<String?>()
        withContext(main) {
            model.updateServer(repo.getServerById(host)!!.copy(host = "moved.invalid", port = 2299, authPassword = "fixture-new-secret")) { edited.complete(it) }
        }
        assertNull(withTimeout(10_000) { edited.await() })
        assertEquals("moved.invalid" to 2299, share(repo).let { it.address to it.port })
        assertEquals("the list follows too", "moved.invalid", repo.networkSharesFlow.first().single().address)
        val after = credentialsOf(model, share(repo))
        assertEquals(listOf("moved.invalid", 2299, "fixture-new-secret"), listOf(after.host, after.port, after.password))
        assertNotNull(
            "the share is checked again after its host moved",
            withTimeoutOrNull(30_000) { while (share(repo).lastChecked == 0L) delay(20) },
        )
    }

    @Test
    fun deletingTheHostNamesTheShareAndLeavesItWithoutALogin() = withAppModel { model, main, repo ->
        val host = repo.insertServer(nas()).toInt()
        val id = repo.insertNetworkShare(typed().copy(hostId = host)).toInt()
        val confirm = ConfirmController().apply { texts = ResourceTexts(application.resources) }
        val message = hostDeleteMessage(confirm, "Lead.", model.hostDeletionCounts(setOf(host)))
        assertTrue(message, "media" in message && "need a login" in message)

        val linked = share(repo)
        withContext(main) { model.deleteServer(repo.getServerById(host)!!) }
        withTimeout(10_000) { while (repo.getServerById(host) != null) delay(20) }
        val left = share(repo)
        assertEquals(listOf(id, null, "nas.invalid", 2222, ""), listOf(left.id, left.hostId, left.address, left.port, left.username))
        assertTrue(failure(model, left), "has no login" in failure(model, left))
        // A copy read before the delete says so too, instead of dialling the address it had.
        assertTrue(failure(model, linked), "no longer exists" in failure(model, linked))
    }

    @Test
    fun testingALinkedShareHidesItsHostsAddress() = withAppModel { model, main, repo ->
        val host = repo.insertServer(nas().copy(host = "127.0.0.1", port = 9)).toInt()
        repo.insertNetworkShare(typed().copy(hostId = host))
        // Saved as Settings does: the model may still be loading its settings, which would switch a bare flag off again.
        withContext(main) { model.saveHideSensitiveInfo(true) }
        try {
            withContext(main) { model.testNetworkShare(share(repo)) }
            waitWhileOnMain(main, 30_000) { model.networkShareMessage == null }
            val said = withContext(main) { model.networkShareMessage }.orEmpty()
            assertTrue(said, "127.0.0.1" !in said && "media" in said)
        } finally {
            HostDisplay.hideSensitiveInfo = false
        }
    }

    @Test
    fun aRestoreRepointsTheShareAtTheRestoredHostWithNoSecretInTheShare() = withAppModel { model, main, repo ->
        repo.insertServer(nas().copy(id = 90))
        repo.insertNetworkShare(typed().copy(hostId = 90))
        val backup = exportBackup(model, main)

        withContext(Dispatchers.IO) { AppDatabase.getDatabase(application).clearAllTables() }
        // The host is already here under another id, and another host has the backup's id.
        val here = repo.insertServer(nas().copy(id = 7)).toInt()
        repo.insertServer(nas().copy(id = 90, name = "unrelated", host = "unrelated.invalid"))
        restoreBackup(model, main, backup)
        assertEquals(here to "nas.invalid", share(repo).let { it.hostId to it.address })
        // Again: the same share, not a second one.
        restoreBackup(model, main, backup)
        assertEquals(here, share(repo).hostId)
    }

    @Test
    fun aRestoreWithoutTheHostDropsTheLinkAndTheShareNeedsALogin() = withAppModel { model, main, repo ->
        repo.insertServer(nas().copy(id = 77, name = "unrelated", host = "unrelated.invalid"))
        val shares = JSONArray().put(
            JSONObject().put("id", 4).put("name", "media").put("protocol", "SFTP").put("address", "nas.invalid").put("port", 2222)
                .put("sharePath", "srv/media").put("username", "admin").put("anonymous", false).put("hostId", 77),
        )
        val said = restoreBackup(model, main, JSONObject().put("format", "omniterm-backup").put("schema", 1).put("networkShares", shares).toString())
        assertTrue(said, "media" in said && "login" in said)
        val restored = share(repo)
        assertNull("the backup's id is not this phone's", restored.hostId)
        assertEquals("nas.invalid", restored.address)
        assertTrue(failure(model, restored), "has no login" in failure(model, restored))
    }

    private fun nas() = ServerEntity(
        name = "nas", host = "nas.invalid", port = 2222, username = "admin", authType = "password", authPassword = "fixture-host-secret",
    )

    private fun typed() = NetworkShareEntity(
        name = "media", protocol = "SFTP", address = "old.invalid", port = 2022, sharePath = "srv/media",
        username = "typed", password = "fixture-typed-secret", anonymous = false,
    )

    private suspend fun share(repo: AppRepository) = repo.getAllNetworkShares().single()

    /** The SSH login the share's own client would connect with. */
    private suspend fun credentialsOf(model: AppViewModel, share: NetworkShareEntity): SshCredentials =
        JschSftp::class.java.getDeclaredField("creds").apply { isAccessible = true }.get(model.routedShareClient(share).first) as SshCredentials

    private suspend fun failure(model: AppViewModel, share: NetworkShareEntity): String {
        val error = runCatching { model.routedShareClient(share) }.exceptionOrNull()
        assertNotNull("the share must not get a connection", error)
        return error!!.message.orEmpty()
    }
}
