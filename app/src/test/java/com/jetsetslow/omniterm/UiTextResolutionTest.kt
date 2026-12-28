package com.jetsetslow.omniterm

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.jetsetslow.omniterm.ui.ComposeServiceDraft
import com.jetsetslow.omniterm.ui.ComposeServiceRef
import com.jetsetslow.omniterm.ui.ComposeStackDraft
import com.jetsetslow.omniterm.ui.TopLevelNetworkDraft
import com.jetsetslow.omniterm.ui.TopLevelVolumeDraft
import com.jetsetslow.omniterm.ui.UiText
import com.jetsetslow.omniterm.ui.resolve
import com.jetsetslow.omniterm.ui.validateComposeDraft
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Every UiText a validator can produce must resolve against the real resources. The plain JVM
 * tests pin the ids and args; this one pins that the resources they name exist and that each
 * resource's format arguments match what the message carries (a missing one throws here, not on
 * a phone).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class UiTextResolutionTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    private fun assertResolves(text: Any?, expected: String? = null) {
        val resolved = checkNotNull(text as? UiText) { "expected a UiText" }.resolve(context)
        assertFalse("unfilled format placeholder in \"$resolved\"", resolved.contains("%"))
        expected?.let { assertEquals(it, resolved) }
    }

    private fun service(name: String) = ComposeServiceDraft(serviceName = name, image = "busybox")

    private fun stack(vararg services: ComposeServiceDraft) =
        ComposeStackDraft(services = services.toMutableList())

    private fun assertDraftResolves(draft: ComposeStackDraft, expected: String? = null) {
        val issues = validateComposeDraft(draft)
        assertTrue("expected validation issues", issues.isNotEmpty())
        if (expected == null) issues.forEach { assertResolves(it) }
        else assertResolves(issues.single(), expected)
    }

    @Test
    fun composeDraftMessagesResolve() {
        assertDraftResolves(
            ComposeStackDraft(hasServicesSection = false, services = mutableListOf()),
            "No services: section. This looks like the Compose v1 format, which current Docker/Podman Compose cannot run — convert it in Raw YAML.",
        )
        assertDraftResolves(
            stack(service("app")).copy(hasMultipleDocuments = true),
            "This file has more than one YAML document. The visual editor cannot edit across documents — use Raw YAML.",
        )
        assertDraftResolves(
            stack(service("app")).copy(flowStyleServices = mutableListOf("flowy")),
            "flowy uses flow-style YAML, which the visual editor cannot show. Edit it in Raw YAML.",
        )
        listOf(
            stack(service("old").copy(isCommentedOut = true)),
            stack(
                ComposeServiceDraft(
                    serviceName = "",
                    image = "",
                    ports = mutableListOf("99999:80", ""),
                ),
            ),
            stack(service("bad name")),
            stack(
                service("web").copy(
                    ports = mutableListOf("8080:80"),
                    environment = mutableListOf("A=1", "A=2"),
                    networks = mutableListOf("front", "front"),
                    dependsOn = mutableListOf("db", "db"),
                    environmentIsMap = true,
                    networkMode = "host",
                    unmodeledArrayKeys = mutableSetOf("ports"),
                ),
            ),
            stack(service("web"), service("web")),
            stack(service("").copy(dependsOn = mutableListOf("missing"))),
            stack(
                service("app").copy(
                    volumes = mutableListOf("data:/data"),
                    networks = mutableListOf("back"),
                ),
            ),
            stack(
                service("app").copy(
                    aliasRefs = mutableListOf("base"),
                    dependsOn = mutableListOf("base"),
                    serviceRefs = mutableListOf(
                        ComposeServiceRef("base", 0, "links"),
                        ComposeServiceRef("base", 0, "volumes_from"),
                        ComposeServiceRef("base", 0, "network_mode"),
                        ComposeServiceRef("base", 0, "ipc"),
                        ComposeServiceRef("base", 0, "pid"),
                        ComposeServiceRef("base", 0, "extends"),
                    ),
                ),
                service("base").copy(isCommentedOut = true, anchorName = "base"),
            ),
            stack(
                service("app").copy(
                    serviceRefs = mutableListOf(
                        ComposeServiceRef("vpn", 0, "network_mode"),
                        ComposeServiceRef("base", 0, "extends"),
                    ),
                ),
            ),
            stack(
                service("base").copy(containerName = "shared"),
                service("child").copy(
                    serviceRefs = mutableListOf(ComposeServiceRef("base", 0, "extends")),
                ),
            ),
            stack(service("app")).copy(
                topVolumes = mutableListOf(
                    TopLevelVolumeDraft(name = ""),
                    TopLevelVolumeDraft(name = "bad name"),
                    TopLevelVolumeDraft(name = "data"),
                    TopLevelVolumeDraft(name = "data"),
                ),
                topNetworks = mutableListOf(
                    TopLevelNetworkDraft(name = ""),
                    TopLevelNetworkDraft(name = "", driver = "bridge", external = true),
                    TopLevelNetworkDraft(name = "bad name"),
                    TopLevelNetworkDraft(name = "front", driver = "bridge", external = true),
                    TopLevelNetworkDraft(name = "front"),
                ),
            ),
            stack(service("app")).copy(
                projectName = "",
                stackName = "MyStack",
                runtime = "podman",
                podmanPodEnabled = true,
                podmanPodName = "bad pod",
            ),
        ).forEach { assertDraftResolves(it) }
        assertDraftResolves(
            stack(
                service("api").copy(dependsOn = mutableListOf("debug")),
                service("debug").copy(profiles = mutableListOf("debug", "tools")),
            ),
            "api depends on debug, which starts only with the profile debug or tools.",
        )
        assertDraftResolves(
            stack(service("worker").copy(containerName = "worker", replicas = 3)),
            "worker sets container_name, so it cannot run 3 replicas. Container names must be unique.",
        )
        assertDraftResolves(
            stack(
                service("web").copy(dependsOn = mutableListOf("api")),
                service("api").copy(dependsOn = mutableListOf("web")),
            ),
            "Dependency cycle: web → api → web. Compose cannot start any of these services.",
        )
        assertDraftResolves(
            stack(service("app")).copy(projectName = "My Stack"),
            "Project name My Stack is invalid. Use lowercase letters, numbers, dashes, or underscores, starting with a letter or number.",
        )
    }
}
