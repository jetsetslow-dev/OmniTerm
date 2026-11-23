package com.jetsetslow.omniterm

import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test
import java.io.File

/**
 * SNMP, Proxmox and ping reach their libraries through one thin adapter each, so a later engine
 * (the Go core on iOS, say) replaces that file alone: SNMP4J only in `Snmp4jEngine.kt`, Proxmox's
 * HTTP and TLS only in `ProxmoxOkHttp.kt`, and the phone's `ping` only in `SystemPingEngine.kt`.
 * The rest of each feature talks to a plain Kotlin interface with plain data classes. A source
 * scan of imports and fully qualified names, so a new use anywhere fails here.
 */
class EngineAdaptersStayThinTest {
    private val sources = generateSequence(File("").absoluteFile) { it.parentFile }
        .map { File(it, "app/src/main/java").takeIf(File::isDirectory) ?: File(it, "src/main/java") }
        .first { it.isDirectory }

    private val texts = sources.walkTopDown().filter { it.extension == "kt" }.associate { it.name to it.readText() }

    private fun naming(pkg: String) = texts.filterValues { Regex("""\b${Regex.escape(pkg)}\.""").containsMatchIn(it) }.keys

    @Test
    fun snmp4jStaysInItsAdapter() {
        assertWithMessage("files that use SNMP4J").that(naming("org.snmp4j")).containsExactly("Snmp4jEngine.kt")
    }

    @Test
    fun theFeaturesOwnFilesUseNoNetworkLibrary() {
        val libraries = listOf("org.snmp4j", "okhttp3", "okio", "com.squareup.moshi", "javax.net", "java.net", "java.security", "javax.crypto")
        for (file in listOf("SnmpDevices.kt", "SnmpScreen.kt", "ProxmoxApi.kt", "ProxmoxScreen.kt", "DeviceFormFields.kt", "JsonTree.kt")) {
            val used = libraries.filter { file in naming(it) }
            assertWithMessage("$file uses a network library").that(used).isEmpty()
        }
        assertWithMessage("Proxmox files that use OkHttp").that(naming("okhttp3").filter { "Proxmox" in it })
            .containsExactly("ProxmoxOkHttp.kt")
    }

    /**
     * Every ping (Tools, a host's Ping, ping checks, traceroute's hops, Wake-on-LAN and Host Scan)
     * goes through [com.jetsetslow.omniterm.data.PingEngine]: only its adapter runs `ping`, reads
     * its output, probes reachability or is named, so the Go core's engine replaces that file alone.
     */
    @Test
    fun pingStaysInItsAdapter() {
        fun using(pattern: String) = texts.filterValues { Regex(pattern).containsMatchIn(it) }.keys
        assertWithMessage("files that run the platform's ping").that(using("""/system/bin/ping\b|ANDROID_PING_BINARY"""))
            .containsExactly("SystemPingEngine.kt")
        assertWithMessage("files that read ping's output").that(using("""packets transmitted|no answer yet|icmp_seq=\(|bytes from \("""))
            .containsExactly("SystemPingEngine.kt")
        assertWithMessage("files that probe reachability").that(using("""\.isReachable\("""))
            .containsExactly("SystemPingEngine.kt")
        assertWithMessage("files that make or import the engine itself").that(using("""\bSystemPingEngine\s*\(|\.SystemPingEngine\b"""))
            .containsExactly("SystemPingEngine.kt")
    }
}
