package com.jetsetslow.omniterm

import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.lifecycle.ViewModelProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.jetsetslow.omniterm.data.AppDatabase
import com.jetsetslow.omniterm.data.AppRepository
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.data.SshKeyEntity
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.INFRA_SECTION_CONTAINERS
import com.jetsetslow.omniterm.ui.INFRA_SECTION_KUBERNETES
import com.jetsetslow.omniterm.ui.Screen
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import java.io.File

/**
 * The Kubernetes tab through the kubectl ON a host (not a saved cluster): the os-lab k3s VM
 * (`scripts/os-lab/os-lab.sh up k3s`), reached from an emulator at 10.0.2.2:2225 as `omnik8s`,
 * whose `~/.kube/config` the app reads over SSH. The VM seeds namespace `shop` with a `web`
 * deployment (2 replicas, NodePort), a crashing pod, a finished job and the two-container `duo`
 * pod — the names asserted below. There is no repository fixture for this host: it is lab-gated
 * (see `scripts/device-suites.toml`), its SSH key is copied in by `test-hosts.sh suite` as the
 * `kube_lab_key` file fixture and never travels as an argument, and the suite skips cleanly when
 * that file was not copied. Run with `./scripts/test-hosts.sh suite E2eKubernetesViaHostTest
 * omniterm_e2e_kube_via_host=yes kube_lab_key host=10.0.2.2 port=2225 user=omnik8s`.
 */
class E2eKubernetesViaHostTest {
    @get:Rule val composeRule = createAndroidComposeRule<MainActivity>()

    @Test
    fun podsDeploymentsServicesAndNodesLoadThroughTheHostsKubectl() = runBlocking {
        assumeTrue(E2eArgs.on("omniterm_e2e_kube_via_host"))
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val keyFile = File(context.filesDir, E2eArgs.require("kube_lab_key"))
        assumeTrue("no os-lab key copied in (kube_lab_key); the k3s VM is not set up here", keyFile.isFile)
        val repository = AppRepository(AppDatabase.getDatabase(context))
        val vm = ViewModelProvider(composeRule.activity)[AppViewModel::class.java]
        composeRule.runOnUiThread { vm.isAppLocked = false }
        val alias = "E2E os-lab k3s"
        // A key a host still uses is never deleted: a leftover host from an earlier run goes first.
        repository.getAllServers().filter { it.name == HOST }.forEach { repository.deleteServer(it) }
        repository.getKeyByAlias(alias)?.let { repository.deleteKey(it) }
        repository.insertKey(
            SshKeyEntity(
                alias = alias,
                keyType = "ED25519",
                privateKey = E2eArgs.privateFile("kube_lab_key"),
                publicKey = "",
                fingerprint = "",
            ),
        )
        val host = E2eLabHosts.save(
            vm,
            ServerEntity(
                name = HOST,
                host = E2eArgs.require("host"),
                port = E2eArgs.get("port")?.toIntOrNull() ?: 2225,
                username = E2eArgs.require("user"),
                authType = "key",
                authKeyAlias = alias,
            ),
        ).also { E2eLabHosts.connectOnce(vm, it) }
        try {
            composeRule.runOnUiThread {
                vm.selectedServerId = host.id
                vm.infraSection = INFRA_SECTION_KUBERNETES
                vm.navigateTo(Screen.Infra)
            }
            // The source is the host's own kubectl, by name, with no saved cluster picked.
            composeRule.onNodeWithTag("kube.source", useUnmergedTree = true)
                .assert(hasAnyDescendant(hasText("kubectl on", substring = true)))

            // Pods across namespaces, through SSH execs on the VM (the seeded two-container pod).
            card("kube.pod.shop.duo", "Running", "Ready 2/2")
            card("kube.pod.shop.crasher")

            composeRule.onNodeWithTag("kube.view.Deployments").performClick()
            card("kube.deployment.shop.web", "nginx:alpine")

            composeRule.onNodeWithTag("kube.view.Services").performClick()
            card("kube.service.shop.web", "NodePort")

            // The single-node VM's node, fetched when its view first opens.
            composeRule.onNodeWithTag("kube.view.Nodes").performClick()
            composeRule.waitUntil(60_000) {
                composeRule.onAllNodes(hasText("Nodes 1", substring = true), useUnmergedTree = true)
                    .fetchSemanticsNodes().isNotEmpty()
            }

            // One namespace: the shop pods remain, now read through the namespaced path.
            composeRule.onNodeWithTag("kube.view.Pods").performClick()
            composeRule.onNodeWithTag("kube.namespace").performClick()
            composeRule.onNodeWithTag("kube.namespace.option.shop").performClick()
            card("kube.pod.shop.duo", "Running")
            composeRule.onNodeWithTag("kube.namespace", useUnmergedTree = true)
                .assert(hasAnyDescendant(hasText("shop")))
        } finally {
            composeRule.runOnUiThread {
                vm.activeInfraTab = 0
                vm.infraSection = INFRA_SECTION_CONTAINERS
            }
            E2eLabHosts.remove(vm, HOST)
            repository.getKeyByAlias(alias)?.let { repository.deleteKey(it) }
        }
        Unit
    }

    private fun has(matcher: SemanticsMatcher) =
        composeRule.onAllNodes(matcher, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    /** Scrolls whichever lazy list holds [matcher] to it (the E2eLevelColoursTest pattern). */
    private fun scrollTo(matcher: SemanticsMatcher) {
        val lists = composeRule.onAllNodes(hasScrollToNodeAction())
        for (i in lists.fetchSemanticsNodes().indices) {
            if (runCatching { lists[i].performScrollToNode(matcher) }.isSuccess && has(matcher)) return
        }
    }

    /** Waits for the card tagged [tag] and checks it shows each of [texts]. */
    private fun card(tag: String, vararg texts: String) {
        // The all-namespaces list is lazy and the shop pods sit below the kube-system ones:
        // scroll the tagged card into composition inside the wait (its node only exists
        // once composed), rather than waiting for it to appear in the semantics tree.
        composeRule.waitUntil(60_000) {
            scrollTo(hasTestTag(tag))
            has(hasTestTag(tag))
        }
        texts.forEach { text ->
            composeRule.onNodeWithTag(tag, useUnmergedTree = true).assert(hasAnyDescendant(hasText(text, substring = true)))
        }
    }

    private companion object {
        const val HOST = "E2E os-lab k3s host"
    }
}
