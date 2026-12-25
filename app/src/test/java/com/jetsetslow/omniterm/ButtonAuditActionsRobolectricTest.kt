package com.jetsetslow.omniterm

import android.app.Application
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.KubeDeployment
import com.jetsetslow.omniterm.data.KubePod
import com.jetsetslow.omniterm.data.KubeSetup
import com.jetsetslow.omniterm.data.KubeSnapshot
import com.jetsetslow.omniterm.data.KubeView
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.KubernetesTab
import com.jetsetslow.omniterm.ui.theme.MyApplicationTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Pod and deployment cards show every action their state allows as a button while there is room, keep
 * only the rest in the ⋮, and ask before a destructive one.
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

    private fun withModel(block: suspend (AppViewModel) -> Unit) = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val database = AppDatabase.getDatabase(app)
        withContext(Dispatchers.IO) { database.clearAllTables() }
        val model = AppViewModel(app, QuietHosts())
        val store = ViewModelStore().also { it.put("button-audit", model) }
        try {
            block(model)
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

    private fun pod(name: String, restarts: Int) = KubePod(
        namespace = "shop", name = name, status = "Running", ready = 1, total = 1, restarts = restarts,
        node = "lab-node-1", ip = "10.42.0.9", startedAt = null, containers = listOf("web"),
    )

    private fun deployment(name: String) = KubeDeployment(
        namespace = "shop", name = name, desired = 2, ready = 2, upToDate = 2, available = 2,
        images = listOf("nginx:1.27"), createdAt = null,
    )

    private fun shown(tag: String) = compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()

    /** Every one of [actions] is a button when [allFit]; else the first is, and the ⋮ holds what did not fit. */
    private fun assertReachable(tag: String, actions: List<String>, allFit: Boolean) {
        val buttons = actions.filter { shown("$tag.$it") }
        assertEquals("the ⋮ is there only for what does not fit", !allFit, shown("$tag.more"))
        if (allFit) {
            assertEquals(actions, buttons)
        } else {
            // In order of use, so what is missing is the end of the list.
            assertEquals(actions.take(buttons.size), buttons)
            assertTrue("only $buttons are buttons", buttons.size >= 3)
            compose.onNodeWithTag("$tag.more").performClick()
            assertEquals(actions, actions.filter { shown("$tag.$it") })
        }
    }

    private fun podActions(restarts: Int, allFit: Boolean) = withModel { model ->
        showKubernetes(model, pods = listOf(pod("web-0", restarts = restarts)), view = KubeView.Pods)
        val actions = listOf("logs", "follow", "shell", "describe") + (if (restarts > 0) listOf("previous") else emptyList()) + "delete"
        assertReachable("kube.pod.shop.web-0", actions, allFit)
        if (restarts == 0) assertFalse("no earlier run to read", shown("kube.pod.shop.web-0.previous"))
        compose.onNodeWithTag("kube.pod.shop.web-0.delete").performClick()
        compose.onNodeWithText("Delete pod?").assertExists()
        compose.onNodeWithTag("confirm.cancel").performClick()
        compose.onNodeWithText("Delete pod?").assertDoesNotExist()
    }

    private fun deploymentActions() = withModel { model ->
        showKubernetes(model, deployments = listOf(deployment("web")), view = KubeView.Deployments)
        val tag = "kube.deployment.shop.web"
        assertReachable(tag, listOf("logs", "scale", "describe", "restart"), allFit = true)
        compose.onNodeWithTag("$tag.restart").performClick()
        compose.onNodeWithText("Restart deployment?").assertExists()
        compose.onNodeWithTag("confirm.cancel").performClick()
        compose.onNodeWithText("Restart deployment?").assertDoesNotExist()
    }

    @Test
    @Config(sdk = [35], qualifiers = "w411dp-h914dp")
    fun aPodShowsEveryActionOnAUsualPhone() = podActions(restarts = 0, allFit = true)

    @Test
    fun aPodKeepsOnlyWhatDoesNotFitInItsMenuOnASmallPhone() = podActions(restarts = 0, allFit = false)

    @Test
    fun aPodWithRestartsAlsoOffersPreviousLogs() = podActions(restarts = 3, allFit = false)

    @Test
    @Config(sdk = [35], qualifiers = "w411dp-h914dp")
    fun aDeploymentShowsEveryActionOnAUsualPhone() = deploymentActions()

    @Test
    fun aDeploymentShowsEveryActionOnASmallPhone() = deploymentActions()

    @Test
    @Config(sdk = [35], qualifiers = "w411dp-h914dp")
    fun aPodWithSeveralContainersAsksWhichOneTheShellOpensIn() = withModel { model ->
        showKubernetes(model, pods = listOf(pod("web-0", restarts = 0).copy(containers = listOf("web", "sidecar"))), view = KubeView.Pods)
        compose.onNodeWithTag("kube.pod.shop.web-0.shell").performClick()
        compose.onNodeWithText("sidecar").assertExists()
    }

    /** A button may be short of room only with very large text, and then no word on it is cut. */
    @Test
    @Config(sdk = [35], qualifiers = "w320dp-h800dp", fontScale = 2f)
    fun podButtonsKeepTheirWordsWholeWithLargeText() = withModel { model ->
        showKubernetes(model, pods = listOf(pod("web-0", restarts = 0)), view = KubeView.Pods)
        val shown = listOf("logs", "follow", "shell", "describe", "delete").filter { shown("kube.pod.shop.web-0.$it") }
        assertTrue("nothing is shown", shown.isNotEmpty())
        val cut = shown.filter { name ->
            compose.onNodeWithTag("kube.pod.shop.web-0.$name").fetchSemanticsNode().textLayouts().let { all -> all.isEmpty() || all.any { it.isCut() } }
        }
        assertEquals("cut buttons", emptyList<String>(), cut)
    }
}
