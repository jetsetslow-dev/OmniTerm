package com.jetsetslow.omniterm

import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.printToString
import androidx.lifecycle.ViewModelProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.jetsetslow.omniterm.data.RemoteCommands
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.Screen
import com.jetsetslow.omniterm.ui.parseDockerComposeYaml
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

/**
 * Physical UI deploy/rollback coverage against the repository's disposable runtime fixtures: the
 * provisioned Docker lab host (`E2E Foreground Demo`) and the Podman fixture host, which this
 * suite saves itself beside it. Run with
 * `./scripts/test-hosts.sh suite E2eComposeDeployStressTest omniterm_e2e_compose_deploy=yes
 * host port user pass` (add `podman_port=<port>` when the Podman fixture is not on 2206).
 */
class E2eComposeDeployStressTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Test
    fun dockerCustomBuildPodmanAndMalformedRollbackRunThroughBuilderUi() = runBlocking {
        assumeTrue(
            InstrumentationRegistry.getArguments().getString("omniterm_e2e_compose_deploy") == "yes",
        )
        val vm = ViewModelProvider(composeRule.activity)[AppViewModel::class.java]
        composeRule.waitUntil(15_000) { vm.servers.value.any { it.name == HOST } }
        val host = requireNotNull(vm.servers.value.find { it.name == HOST })
        val podmanHost = podmanHost(vm)
        composeRule.runOnUiThread { vm.selectedServerId = host.id }

        // The runtime fixtures copy scripts/test-hosts/fixtures/runtime-stack into
        // ~/omniterm-e2e/runtime on both hosts (runtime-host/start.sh). The old paths under
        // ~/omniterm-e2e/corpus/02-*, 03-* and 05-* existed only on the physical Pi lab: here
        // they read back as the empty missing-file text, the builder offered "Deploy Stack"
        // instead of "Validate & Deploy", and the suite failed at that button.
        val dockerHome = "/home/${host.username}/omniterm-e2e/runtime"
        val podmanHome = "/home/${podmanHost.username}/omniterm-e2e/runtime"
        val docker = Fixture(host, "$dockerHome/compose-build.yml", "omniterm-custom-build", "docker")
        val podman = Fixture(podmanHost, "$podmanHome/compose.yml", "omniterm-podman", "podman")
        val malformed = Fixture(host, "$dockerHome/compose-malformed.yml", "omniterm-malformed", "docker")

        try {
            // Written here, with the same content every run, so the rollback leg needs no seeded
            // corpus file the fleet does not provide.
            vm.executeSshCommand(host, "cat > '${malformed.path}' && printf 'OT-WRITTEN\\n'", stdin = MALFORMED_COMPOSE).also {
                assertTrue("malformed fixture written: ${it.take(200)}", "OT-WRITTEN" in it)
            }
            // The custom-build fixture's build section is intentionally outside the simplified
            // visual model; the builder must preserve and deploy it through Raw YAML.
            deployThroughUi(vm, docker, rawMode = true, expectSuccess = true)
            // The Podman fixture stays in visual mode so both builder modes execute a real deploy.
            deployThroughUi(vm, podman, expectSuccess = true)
            deployThroughUi(vm, malformed, rawMode = true, expectSuccess = false)
        } finally {
            // Successful fixtures intentionally start real containers; leave the disposable lab as
            // it was so repeated runs do not accumulate ports, networks, or background workloads.
            for (fixture in listOf(docker, podman)) {
                runCatching {
                    vm.executeSshCommand(
                        fixture.host,
                        RemoteCommands.dockerComposeAction(
                            fixture.project,
                            fixture.path.substringBeforeLast('/'),
                            fixture.path,
                            "down",
                            runtime = fixture.runtime,
                        ),
                    )
                }
            }
            composeRule.runOnUiThread { vm.clearActiveComposeDraft() }
            // The saved Podman host shares 127.0.0.1:2206 with other suites' own Podman hosts in
            // the same sweep install; leaving it saved makes their E2eLabHosts.add refuse.
            runCatching { E2eLabHosts.remove(vm, PODMAN_HOST) }
        }
    }

    private suspend fun podmanHost(vm: AppViewModel): ServerEntity {
        // The fleet's Podman runtime is a separate fixture host on its own port; the sweep
        // provisions only the Docker lab host, so this suite saves (once) and trusts its own.
        val port = InstrumentationRegistry.getArguments().getString("podman_port")?.toIntOrNull() ?: 2206
        return E2eLabHosts.add(
            vm,
            PODMAN_HOST,
            E2eArgs.require("host"),
            port,
            E2eArgs.require("user"),
            E2eArgs.require("pass"),
            keepExisting = true,
        ).also { E2eLabHosts.connectOnce(vm, it) }
    }

    private suspend fun deployThroughUi(
        vm: AppViewModel,
        fixture: Fixture,
        rawMode: Boolean = false,
        expectSuccess: Boolean,
    ) {
        val host = fixture.host
        composeRule.runOnUiThread { vm.selectedServerId = host.id }
        val original = requireNotNull(vm.readComposeFile(fixture.path)) {
            "Could not read ${fixture.path}: ${vm.composeFileReadError}"
        }
        // readComposeFile returns "" for a missing file rather than null, which used to turn a
        // missing fixture into an empty-draft deploy attempt several screens later.
        assertTrue(
            "compose fixture missing or empty at ${fixture.path} on ${host.name}",
            original.isNotBlank(),
        )
        val draft = parseDockerComposeYaml(
            yaml = original,
            projectName = fixture.project,
            workingDir = fixture.path.substringBeforeLast('/'),
            fileName = fixture.path.substringAfterLast('/'),
            composeFilePath = fixture.path,
            composeConfigFiles = fixture.path,
            runtime = fixture.runtime,
        )
        composeRule.runOnUiThread {
            vm.beginComposeDraft(draft)
            vm.activeInfraTab = 1
            vm.navigateTo(Screen.Infra)
        }
        composeRule.waitUntil(30_000) {
            composeRule.onAllNodes(hasText("Compose Builder", substring = false))
                .fetchSemanticsNodes().isNotEmpty()
        }
        if (rawMode) {
            composeRule.onNodeWithText("Raw YAML").performScrollTo().performClick()
        }

        // Deploy is pinned in the footer above the form, so it needs no scrolling to reach.
        composeRule.onNodeWithText("Validate & Deploy").performClick()
        composeRule.waitUntil(10_000) {
            composeRule.onAllNodes(hasText("Deploy changes?", substring = false))
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("Deploy changes?").fetchSemanticsNode()
        composeRule.onNodeWithText("Deploy").performClick()

        val successOutcome = "Stack deployed"
        val failureOutcome = "Deploy failed — stack left unchanged"
        composeRule.waitUntil(180_000) {
            composeRule.onAllNodes(hasText(successOutcome, substring = false)).fetchSemanticsNodes().isNotEmpty() ||
                composeRule.onAllNodes(hasText(failureOutcome, substring = false)).fetchSemanticsNodes().isNotEmpty()
        }
        val actualSuccess = composeRule.onAllNodes(hasText(successOutcome, substring = false))
            .fetchSemanticsNodes().isNotEmpty()
        assertEquals(
            "unexpected deploy outcome for ${fixture.project}:\n${composeRule.onRoot().printToString(maxDepth = 8)}",
            expectSuccess,
            actualSuccess,
        )

        // A no-edit deploy must never rewrite formatting, and failed validation must restore the
        // previous file byte-for-byte rather than leaving the invalid staging input live.
        assertEquals("compose file changed after ${fixture.project}", original, vm.readComposeFile(fixture.path))
        composeRule.onNodeWithText("Dismiss").performClick()
    }

    private data class Fixture(
        val host: ServerEntity,
        val path: String,
        val project: String,
        val runtime: String,
    )

    private companion object {
        const val HOST = "E2E Foreground Demo"
        const val PODMAN_HOST = "E2E Podman Runtime"
        // An alpine service publishing a port outside 1..65535: the app's parser carries the
        // string through Raw YAML, and `docker compose config` validation rejects the file, so
        // the deploy must fail and leave this file byte-for-byte unchanged.
        const val MALFORMED_COMPOSE = """
            services:
              broken:
                image: alpine:3.22
                ports:
                  - "99999:80"
        """
    }
}
