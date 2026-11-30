package com.jetsetslow.omniterm

import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test
import java.io.File

/**
 * Guest power actions and snapshot changes are for the person holding the phone: they run only from
 * the Proxmox screen, never from schedules, alert runbooks, Tasker intents, the MCP server or the AI
 * assistants. A source scan on purpose, so a new caller anywhere in the app fails here, not in review.
 */
class ProxmoxActionsStayOnScreenTest {
    private val sources = generateSequence(File("").absoluteFile) { it.parentFile }
        .map { File(it, "app/src/main/java").takeIf(File::isDirectory) ?: File(it, "src/main/java") }
        .first { it.isDirectory }

    private val files = sources.walkTopDown().filter { it.extension == "kt" }.associate { it.name to it.readText() }

    @Test
    fun onlyTheProxmoxScreenAndItsModelUseTheClient() {
        val users = files.filterValues { "ProxmoxApi" in it }.keys
        assertWithMessage("files that use the Proxmox client").that(users)
            .containsExactly("ProxmoxApi.kt", "ProxmoxScreen.kt", "AppViewModel.kt")
        // The transport under it could send a guest action too, so it is only built for the client.
        val transports = files.filterValues { "ProxmoxTransport" in it }.keys
        assertWithMessage("files that use the Proxmox transport").that(transports)
            .containsExactly("ProxmoxApi.kt", "ProxmoxOkHttp.kt", "AppViewModel.kt")
        assertWithMessage("the model builds a transport only to hand it to the client")
            .that(Regex("""\w*ProxmoxTransport\(""").findAll(files.getValue("AppViewModel.kt")).map { it.value }.toList())
            .containsExactly("OkHttpProxmoxTransport(")
        assertWithMessage("and only inside ProxmoxApi(…)").that(files.getValue("AppViewModel.kt"))
            .contains("ProxmoxApi(OkHttpProxmoxTransport(server, tunnelNow))")
    }

    @Test
    fun guestActionsAreStartedOnlyFromTheScreen() {
        val callers = files.filterValues { "proxmoxAction(" in it }.keys
        assertWithMessage("files that start a guest action").that(callers).containsExactly("ProxmoxScreen.kt", "AppViewModel.kt")
        val model = files.getValue("AppViewModel.kt")
        assertWithMessage("the model only defines it").that(Regex("""proxmoxAction\(""").findAll(model).count()).isEqualTo(1)
        val used = Regex("""proxmoxApi\([\w, ]+\)\.(\w+)""").findAll(model).map { it.groupValues[1] }.toList()
        assertWithMessage("what the model itself does with the client").that(used.toSet()).containsExactly("overview", "snapshots", "action")
        // A client kept in a variable would be used where the line above cannot see it
        // (2026-11-23: the tunnel badge's overview read went that way). The one-argument form
        // hands its client straight back, to the tests.
        val made = Regex("""(?<!fun )proxmoxApi\(""").findAll(model).count()
        assertWithMessage("every client the model makes is used where it is made").that(made).isEqualTo(used.size + 1)
    }
}
