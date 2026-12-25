package com.jetsetslow.omniterm

import android.app.Application
import android.net.Uri
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.data.AnsiblePlaybookEntity
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.CredentialProfileEntity
import com.jetsetslow.omniterm.data.HostTool
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.data.SecretStore
import com.jetsetslow.omniterm.data.sudoPasswordOf
import com.jetsetslow.omniterm.data.ssh.SshCredentials
import com.jetsetslow.omniterm.data.ssh.SshTransport
import com.jetsetslow.omniterm.data.ssh.TerminalSession
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.BackupSelection
import com.jetsetslow.omniterm.ui.BulkHostEdit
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
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

/**
 * A credential profile's sudo password: stored only encrypted, used by every sudo action of the
 * hosts that sign in with the profile and have none of their own, never written into such a host,
 * asked about like any other, and carried by backups as the profile's login password is.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@OptIn(ExperimentalCoroutinesApi::class)
class ProfileSudoPasswordRobolectricTest {
    @get:Rule val keyStore = TestAndroidKeyStore()

    @Test
    fun itIsStoredEncryptedAndAnUnreadableOneIsKeptAndNamed() = withModel { _, _, _, _, repo, db ->
        val id = repo.insertProfile(PROFILE).toInt()
        val raw = db.credentialProfileDao().getProfileById(id)!!
        assertTrue("stored in the clear", SecretStore.isEncrypted(raw.sudoPassword))
        assertEquals(PROFILE_SUDO, repo.getCredentialProfileById(id)!!.sudoPassword)

        // A key this phone lost: reads blank, says so, and saving the profile again keeps it.
        db.credentialProfileDao().insertProfile(raw.copy(sudoPassword = UNREADABLE))
        val read = repo.getCredentialProfileById(id)!!
        assertEquals(null, read.sudoPassword)
        assertTrue("the unreadable state is flagged", read.sudoPasswordUnreadable)
        assertFalse("the login password still reads", read.passwordUnreadable)
        repo.insertProfile(read.copy(username = "renamed"))
        assertEquals(UNREADABLE, db.credentialProfileDao().getProfileById(id)!!.sudoPassword)
    }

    @Test
    fun theProfileEditorKeepsReplacesAndRemovesIt() = withModel { model, _, main, _, repo, _ ->
        withContext(main) { model.addCredentialProfile("Ops", "ops", "password", "login-pw", null, sudoPassword = "first") }
        waitWhileOnMain(main) { runBlocking { repo.getAllProfiles().none { it.profileName == "Ops" } } }
        suspend fun saved() = repo.getAllProfiles().single { it.profileName == "Ops" }
        assertEquals("first", saved().sudoPassword)
        for ((typed, expected) in listOf(null to "first", "second" to "second", "" to "")) {
            val original = saved()
            val done = CompletableDeferred<Boolean>()
            withContext(main) { model.updateCredentialProfile(original, "Ops", "ops", "", newSudoPassword = typed) { ok, _ -> done.complete(ok) } }
            assertTrue(withTimeout(10_000) { done.await() })
            assertEquals("typed $typed", expected, saved().sudoPassword.orEmpty())
            assertEquals("login-pw", saved().password)
        }
    }

    @Test
    fun everySudoActionUsesTheProfilesPasswordOnceConfirmed() = withModel { model, transport, main, id, repo, _ ->
        val actions = listOf<Pair<String, () -> Unit>>(
            "specs" to { model.readSystemSpecsWithSudo(model.selectedServer!!) },
            "tool install" to { model.installHostTool(model.selectedServer!!, HostTool.Dmidecode) {} },
            "reboot" to { model.rebootSelectedServer(model.selectedServer!!) },
            "service" to { model.runServiceCommand("nginx", "restart") },
            "k3s" to { model.kubeCopyK3sConfig(id) },
            "tmux" to {
                model.tmuxInstallPromptServer = model.selectedServer
                model.installTmuxAndConnect()
            },
            "fleet" to { model.runFleetBroadcast("id", listOf(id), sudo = true) },
        )
        for ((name, start) in actions) {
            transport.stdins.clear()
            withContext(main) { start() }
            waitWhileOnMain(main) { model.pendingSudoAction == null }
            assertTrue("$name ran before the user said so", transport.stdins.isEmpty())
            withContext(main) { model.confirmPendingSudoAction() }
            waitWhileOnMain(main) { transport.stdins.isEmpty() }
            assertEquals("$name's sudo password", listOf("$PROFILE_SUDO\n"), transport.stdins.distinct())
            waitWhileOnMain(main) { model.actionStreamRunning || model.isBroadcastExecuting }
        }
        // Files as root, which asked when it was switched on.
        for ((name, start) in listOf<Pair<String, () -> Unit>>(
            "search" to { model.sftpSearchQuery = "conf"; model.runSftpSearch() },
            "new folder" to { model.sftpMkdir("made") },
        )) {
            transport.stdins.clear()
            withContext(main) { model.sftpSudo = true; start() }
            waitWhileOnMain(main) { transport.stdins.isEmpty() }
            assertEquals("$name's sudo password", listOf("$PROFILE_SUDO\n"), transport.stdins.distinct())
        }
        assertTrue("a password on a command line", transport.commands.none { PROFILE_SUDO in it })
        assertEquals("the host itself still has none", "", repo.getServerById(id)!!.sudoPassword)
    }

    @Test
    fun aPlaybookBecomesRootWithTheProfilesPassword() = withModel { model, transport, main, id, repo, _ ->
        val playbook = repo.insertAnsiblePlaybook(AnsiblePlaybookEntity(name = "Fixture", controlHostId = id, rawYaml = "- hosts: all\n  tasks: []\n")).toInt()
        withContext(main) { model.runAnsiblePlaybook(playbook, checkMode = false) }
        assertTrue("no become password in:\n${transport.files.joinToString("\n---\n")}", transport.files.any { PROFILE_SUDO in it })
    }

    @Test
    fun theHostsOwnWinsAndIsNeverOverwritten() = withModel { model, transport, main, id, repo, _ ->
        repo.updateServer(repo.getServerById(id)!!.copy(sudoPassword = "own-sudo"))
        // selectedServer may still be the copy from before the password was added.
        withContext(main) {
            model.installHostTool(model.selectedServer!!, HostTool.Dmidecode) {}
            model.confirmPendingSudoAction()
        }
        waitWhileOnMain(main) { transport.stdins.isEmpty() }
        assertEquals(listOf("own-sudo\n"), transport.stdins.distinct())

        // An edit of several hosts at once, and moving a host onto the profile, leave it alone.
        val host = repo.getServerById(id)!!
        assertEquals("own-sudo", BulkHostEdit(groupName = "Work", credentialProfileId = host.authProfileId).applyTo(host).sudoPassword)
        val bare = host.copy(sudoPassword = "")
        assertEquals("", BulkHostEdit(credentialProfileId = host.authProfileId).applyTo(bare).sudoPassword)

        // A host whose address was changed since is not sent the new machine's password.
        assertEquals("", repo.sudoPasswordOf(ServerEntity(id = id, name = "old", host = "old.invalid", username = "u")))
    }

    @Test
    fun aBackupCarriesItAsItDoesTheLoginPassword() = withModel { model, _, main, _, repo, db ->
        val application = ApplicationProvider.getApplicationContext<Application>()
        val uri = Uri.parse("content://backup-fixture/profile-sudo.json")
        val bytes = ByteArrayOutputStream()
        shadowOf(application.contentResolver).registerOutputStream(uri, bytes)
        val exported = CompletableDeferred<Pair<Boolean, String>>()
        val selection = BackupSelection.NONE.copy(servers = true, credentialProfiles = true)
        withContext(main) { model.exportBackup(uri, PASSPHRASE, application, selection) { ok, m -> exported.complete(ok to m) } }
        withTimeout(10_000) { exported.await() }.let { (ok, m) -> assertTrue(m, ok) }
        waitWhileOnMain(main) { model.backupExportRunning }
        val backup = bytes.toString(Charsets.UTF_8)
        assertTrue("encrypted", JSONObject(backup).has("data"))
        assertFalse(PROFILE_SUDO in backup)

        suspend fun restore(): String {
            val done = CompletableDeferred<Pair<Boolean, String>>()
            withContext(main) { model.restoreEncryptedBackup(backup, PASSPHRASE, selection) { ok, m -> done.complete(ok to m) } }
            val (ok, message) = withTimeout(10_000) { done.await() }
            assertTrue(message, ok)
            waitWhileOnMain(main) { model.backupRestoreRunning }
            return message
        }

        withContext(Dispatchers.IO) { db.clearAllTables() }
        restore()
        val restored = repo.getAllProfiles().single()
        assertEquals(PROFILE_SUDO, restored.sudoPassword)
        assertTrue(SecretStore.isEncrypted(db.credentialProfileDao().getProfileById(restored.id)!!.sudoPassword))
        val host = repo.getAllServers().single()
        assertEquals("the profile's password was written into the host", "", host.sudoPassword)
        assertEquals(PROFILE_SUDO, repo.sudoPasswordOf(host))

        // Different here: the phone's profile stays, as with a different login password.
        repo.insertProfile(restored.copy(sudoPassword = "changed-here"))
        val message = restore()
        assertTrue(message, "Skipped credential profile \"${PROFILE.profileName}\"" in message)
        assertEquals("changed-here", repo.getAllProfiles().single().sudoPassword)
    }

    private fun withModel(
        body: suspend (AppViewModel, RecordingTransport, CoroutineDispatcher, Int, AppRepository, AppDatabase) -> Unit,
    ) = runBlocking {
        val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        Dispatchers.setMain(main)
        val store = ViewModelStore()
        val transport = RecordingTransport()
        val application = ApplicationProvider.getApplicationContext<Application>()
        val db = AppDatabase.getDatabase(application)
        try {
            withContext(Dispatchers.IO) { db.clearAllTables() }
            val repo = AppRepository(db)
            val profile = repo.insertProfile(PROFILE).toInt()
            val id = repo.insertServer(
                ServerEntity(name = "nas", host = "nas.invalid", username = "", authType = "profile", authProfileId = profile),
            ).toInt()
            val model = withContext(main) { AppViewModel(application, transport) }
            store.put("test", model)
            waitWhileOnMain(main, 10_000) { model.servers.value.none { it.id == id } }
            withContext(main) { model.selectedServerId = id }
            body(model, transport, main, id, repo, db)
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

    /** Records what is sent to a command's input: sudo's password, or a file being written. */
    private class RecordingTransport : SshTransport {
        val commands = CopyOnWriteArrayList<String>()
        val stdins = CopyOnWriteArrayList<String>()
        val files = CopyOnWriteArrayList<String>()

        override suspend fun exec(creds: SshCredentials, command: String, stdin: String?): String {
            commands += command
            if ("OT-WRITTEN" in command && stdin != null) {
                files += stdin
                return "OT-WRITTEN\n"
            }
            if ("sudo " in command) stdins += stdin.orEmpty()
            return if (command == "pwd") "/home/fixture\n" else ""
        }

        override suspend fun execStream(creds: SshCredentials, command: String, stdin: String?, onChunk: suspend (String) -> Unit): String {
            commands += command
            if ("sudo " in command) stdins += stdin.orEmpty()
            return ""
        }

        override suspend fun testConnection(creds: SshCredentials): String? = null

        override suspend fun openShell(creds: SshCredentials, cols: Int, rows: Int, onPhaseChange: ((String) -> Unit)?): TerminalSession = IdleShell()
    }

    private companion object {
        const val PASSPHRASE = "profile-sudo-passphrase"
        const val PROFILE_SUDO = "sudo-from-profile"
        const val UNREADABLE = "enc:v1:AAAAcorruptAAAA"
        val PROFILE = CredentialProfileEntity(profileName = "Admins", username = "ops", authType = "password", password = "login-pw", sudoPassword = PROFILE_SUDO)
    }
}
