package com.jetsetslow.omniterm

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.data.AnsiblePlaybookEntity
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.data.ssh.SshCredentials
import com.jetsetslow.omniterm.data.ssh.SshTransport
import com.jetsetslow.omniterm.data.ssh.TerminalSession
import com.jetsetslow.omniterm.ui.AnsiblePlaybooksView
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.theme.MyApplicationTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import org.junit.Assume.assumeFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.concurrent.Executors

/**
 * A playbook run's confirm says which run it is: check mode (what it reports, "Run check"),
 * or a normal run, which must not claim to be a dry run.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w320dp-h800dp")
class AnsibleCheckModeConfirmRobolectricTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun checkModeSaysItOnlyReportsAndANormalRunDoesNot() = runBlocking<Unit> {
        assumeFalse(
            "Robolectric native runtime is not available on Linux aarch64 hosts.",
            System.getProperty("os.name").equals("Linux", ignoreCase = true) &&
                System.getProperty("os.arch").equals("aarch64", ignoreCase = true),
        )
        val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        Dispatchers.setMain(main)
        val store = ViewModelStore()
        var hostId = 0
        var playbookId = 0
        try {
            val application = ApplicationProvider.getApplicationContext<Application>()
            val repository = AppRepository(AppDatabase.getDatabase(application))
            hostId = repository.insertServer(
                ServerEntity(name = "Control", host = "control.invalid", username = "fixture"),
            ).toInt()
            playbookId = repository.insertAnsiblePlaybook(
                AnsiblePlaybookEntity(
                    name = "Fixture playbook",
                    controlHostId = hostId,
                    rawYaml = "- hosts: all\n  tasks: []\n",
                ),
            ).toInt()
            val model = withContext(main) { AppViewModel(application, QuietTransport()) }
            store.put("test", model)
            waitWhileOnMain(main, 10_000) { model.servers.value.none { it.id == hostId } }
            val playbook = checkNotNull(repository.getAnsiblePlaybook(playbookId))
            val host = model.servers.value.single { it.id == hostId }

            compose.setContent {
                MyApplicationTheme {
                    CompositionLocalProvider(LocalLifecycleOwner provides AnyThreadLifecycle) {
                        AnsiblePlaybooksView(model, host)
                    }
                }
            }

            withContext(main) { model.beginAnsibleRunConfirm(playbook, checkMode = true) }
            compose.waitForIdle()
            compose.onNodeWithText("Ansible reports what it would change", substring = true).assertExists()
            compose.onNodeWithTag("automation.playbook.run.confirm").assertTextEquals("Run check")

            compose.onNodeWithText("Cancel").performClick()
            compose.waitForIdle()
            withContext(main) { model.beginAnsibleRunConfirm(playbook, checkMode = false) }
            compose.waitForIdle()
            compose.onNodeWithText("Ansible reports what it would change", substring = true).assertDoesNotExist()
            compose.onNodeWithTag("automation.playbook.run.confirm").assertTextEquals("Run")
        } finally {
            clearViewModelsAndAwaitTerminalJobs(store, main)
            val repository = AppRepository(AppDatabase.getDatabase(ApplicationProvider.getApplicationContext<Application>()))
            if (playbookId != 0) repository.getAnsiblePlaybook(playbookId)?.let { repository.deleteAnsiblePlaybook(it) }
            if (hostId != 0) repository.getServerById(hostId)?.let { repository.deleteServer(it) }
            Dispatchers.resetMain()
            main.close()
        }
    }

    private class QuietTransport : SshTransport {
        override suspend fun exec(creds: SshCredentials, command: String, stdin: String?): String = ""

        override suspend fun execStream(
            creds: SshCredentials,
            command: String,
            stdin: String?,
            onChunk: suspend (String) -> Unit,
        ): String = ""

        override suspend fun testConnection(creds: SshCredentials): String? = null

        override suspend fun openShell(
            creds: SshCredentials,
            cols: Int,
            rows: Int,
            onPhaseChange: ((String) -> Unit)?,
        ): TerminalSession = IdleShell()
    }
}
