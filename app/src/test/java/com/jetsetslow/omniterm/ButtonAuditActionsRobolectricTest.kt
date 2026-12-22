package com.jetsetslow.omniterm

import android.app.Application
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.KubeDeployment
import com.jetsetslow.omniterm.data.KubePod
import com.jetsetslow.omniterm.data.KubeSetup
import com.jetsetslow.omniterm.data.KubeSnapshot
import com.jetsetslow.omniterm.data.KubeView
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.data.TelnetHostEntity
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.KubernetesTab
import com.jetsetslow.omniterm.ui.TelnetConnectDialog
import com.jetsetslow.omniterm.ui.theme.MyApplicationTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeFalse
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The button-audit rows BT-18, BT-41 and BT-42: each card shows only the actions that fit its
 * state, every other action is still reachable in its menu, and a destructive one asks first.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w320dp-h800dp")
class ButtonAuditActionsRobolectricTest {
    @get:Rule val compose = createComposeRule()

    @Before
    fun skipOnAarch64() {
        assumeFalse(
            "Robolectric native runtime is not available on Linux aarch64 hosts.",
            System.getProperty("os.name").equals("Linux", ignoreCase = true) &&
                System.getProperty("os.arch").equals("aarch64", ignoreCase = true),
        )
    }

    private fun withModel(block: suspend (AppViewModel, AppRepository) -> Unit) = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val database = AppDatabase.getDatabase(app)
        withContext(Dispatchers.IO) { database.clearAllTables() }
        val model = AppViewModel(app, QuietHosts())
        val store = ViewModelStore().also { it.put("button-audit", model) }
        try {
            block(model, AppRepository(database))
        } finally {
            store.clear()
        }
    }

    private val server = ServerEntity(id = 7, name = "kube-host", host = "127.0.0.1", username = "tester")

    private fun showKubernetes(
        model: AppViewModel,
        pods: List<KubePod> = emptyList(),
        deployments: List<KubeDeployment> = emptyList(),
        view: KubeView,
    ) {
        val key = model.kubeKey(server.id)
        model.kubeSnapshots[key] = KubeSnapshot(
            setup = KubeSetup(kubectl = "kubectl", kubeconfig = null, contexts = emptyList(), currentContext = null, defaultNamespace = null),
            context = null,
            pods = pods,
            deployments = deployments,
            loadedViews = setOf(KubeView.Pods, KubeView.Deployments),
        )
        model.kubeScopes[key] = AppViewModel.KubeScope(view = view)
        compose.setContent { MyApplicationTheme { KubernetesTab(model, server) } }
        compose.waitForIdle()
    }

    /** Waits for [condition], letting the main loop run between checks (a saved row arrives from Room's thread). */
    private suspend fun await(timeoutMillis: Long = 5_000, condition: () -> Boolean) = withTimeout(timeoutMillis) {
        while (!condition()) {
            compose.waitForIdle()
            delay(10)
        }
    }

    private fun pod(name: String, restarts: Int) = KubePod(
        namespace = "shop", name = name, status = "Running", ready = 1, total = 1, restarts = restarts,
        node = "lab-node-1", ip = "10.42.0.9", startedAt = null, containers = listOf("web"),
    )

    private fun deployment(name: String) = KubeDeployment(
        namespace = "shop", name = name, desired = 2, ready = 2, upToDate = 2, available = 2,
        images = listOf("nginx:1.27"), createdAt = null,
    )

    @Test
    fun aPodShowsLogsShellAndDescribeAndKeepsFollowAndDeleteInItsMenu() = withModel { model, _ ->
        showKubernetes(model, pods = listOf(pod("web-0", restarts = 0)), view = KubeView.Pods)
        val tag = "kube.pod.shop.web-0"
        for (hidden in listOf("Follow", "Previous", "Delete")) compose.onNodeWithText(hidden).assertDoesNotExist()
        for (visible in listOf("logs", "shell", "describe")) compose.onNodeWithTag("$tag.$visible").assertExists()
        compose.onNodeWithTag("$tag.more").performClick()
        compose.onNodeWithTag("$tag.follow").assertExists()
        compose.onNodeWithTag("$tag.previous").assertDoesNotExist()
        compose.onNodeWithTag("$tag.delete").performClick()
        compose.onNodeWithText("Delete pod?").assertExists()
        compose.onNodeWithTag("confirm.cancel").performClick()
        compose.onNodeWithText("Delete pod?").assertDoesNotExist()
    }

    @Test
    fun aPodWithRestartsAlsoOffersPreviousLogsInItsMenu() = withModel { model, _ ->
        showKubernetes(model, pods = listOf(pod("web-1", restarts = 3)), view = KubeView.Pods)
        val tag = "kube.pod.shop.web-1"
        compose.onNodeWithText("Previous").assertDoesNotExist()
        compose.onNodeWithTag("$tag.more").performClick()
        compose.onNodeWithTag("$tag.previous").assertExists()
    }

    @Test
    fun aDeploymentShowsLogsAndScaleAndKeepsRestartAndDescribeInItsMenu() = withModel { model, _ ->
        showKubernetes(model, deployments = listOf(deployment("web")), view = KubeView.Deployments)
        val tag = "kube.deployment.shop.web"
        for (hidden in listOf("Restart", "Describe")) compose.onNodeWithText(hidden).assertDoesNotExist()
        compose.onNodeWithTag("$tag.logs").assertExists()
        compose.onNodeWithTag("$tag.scale").assertExists()
        compose.onNodeWithTag("$tag.more").performClick()
        compose.onNodeWithTag("$tag.restart").assertExists()
        compose.onNodeWithTag("$tag.describe").assertExists()
        compose.onNodeWithTag("$tag.restart").performClick()
        compose.onNodeWithText("Restart deployment?").assertExists()
        compose.onNodeWithTag("confirm.cancel").performClick()
        compose.onNodeWithText("Restart deployment?").assertDoesNotExist()
    }

    @Test
    fun aSavedTelnetRowStillConnectsOnTapAndItsRemoveAsksFromTheMenu() = withModel { model, repository ->
        val entry = withContext(Dispatchers.IO) {
            repository.insertTelnetHost(TelnetHostEntity(name = "gear", host = "192.0.2.10", port = 23))
            repository.getAllTelnetHosts().single()
        }
        compose.setContent { MyApplicationTheme { TelnetConnectDialog(model) } }
        val row = "telnet.saved.${entry.id}"
        await { compose.onAllNodesWithTag(row).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag(row).assertHasClickAction()
        compose.onNodeWithContentDescription("Remove gear").assertDoesNotExist()
        compose.onNodeWithTag("$row.more").performClick()
        compose.onNodeWithText("Remove gear").performClick()
        compose.onNodeWithText("Remove gear?").assertExists()
        compose.onNodeWithTag("confirm.cancel").performClick()
        compose.onNodeWithTag(row).assertExists()
        compose.onNodeWithTag("$row.more").performClick()
        compose.onNodeWithText("Remove gear").performClick()
        compose.onNodeWithTag("confirm.ok").performClick()
        await { model.telnetHosts.value.isEmpty() }
        compose.onNodeWithTag(row).assertDoesNotExist()
        assertEquals("removed once, after the answer", emptyList<TelnetHostEntity>(), repository.getAllTelnetHosts())
    }
}
