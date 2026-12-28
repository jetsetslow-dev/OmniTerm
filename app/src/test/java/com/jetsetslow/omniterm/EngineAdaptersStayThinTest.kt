package com.jetsetslow.omniterm

import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test
import java.io.File

/**
 * SNMP, Proxmox, ping and the shares' tunnels reach their libraries through one thin adapter each,
 * so a later engine (the Go core on iOS, say) replaces that file alone: SNMP4J only in
 * `Snmp4jEngine.kt`, Proxmox's HTTP and TLS only in `ProxmoxOkHttp.kt`, the phone's `ping` only in
 * `SystemPingEngine.kt`, and a share's way into its VPN tunnel only in `ShareTunnelSockets.kt`.
 * The rest of each feature talks to a plain Kotlin interface with plain data classes. A source
 * scan of imports and fully qualified names, so a new use anywhere fails here.
 */
class EngineAdaptersStayThinTest {
    private val sources = generateSequence(File("").absoluteFile) { it.parentFile }
        .map { File(it, "app/src/main/java").takeIf(File::isDirectory) ?: File(it, "src/main/java") }
        .first { it.isDirectory }
    private val sharedSources = generateSequence(File("").absoluteFile) { it.parentFile }
        .map { File(it, "shared/src/commonMain/kotlin").takeIf(File::isDirectory) ?: File(it, "shared/src/commonMain/kotlin") }
        .first { it.isDirectory }

    private val texts = (sources.walkTopDown() + sharedSources.walkTopDown())
        .filter { it.extension == "kt" }.associate { it.name to it.readText() }

    private fun naming(pkg: String) = texts.filterValues { Regex("""\b${Regex.escape(pkg)}\.""").containsMatchIn(it) }.keys

    @Test
    fun snmp4jStaysInItsAdapter() {
        assertWithMessage("files that use SNMP4J").that(naming("org.snmp4j")).containsExactly("Snmp4jEngine.kt")
    }

    @Test
    fun theFeaturesOwnFilesUseNoNetworkLibrary() {
        val libraries = listOf("org.snmp4j", "okhttp3", "okio", "com.squareup.moshi", "javax.net", "java.net", "java.security", "javax.crypto")
        val features = listOf(
            "SnmpDevices.kt", "SnmpScreen.kt", "ProxmoxApi.kt", "ProxmoxScreen.kt", "DeviceFormFields.kt", "JsonTree.kt",
            // Host Scan's discovery: the subnet, the sweep and its SNMP and TCP probes.
            "LanNetwork.kt", "LanScan.kt", "SnmpDiscovery.kt", "PortProbe.kt",
        )
        for (file in features) {
            val used = libraries.filter { file in naming(it) }
            assertWithMessage("$file uses a network library").that(used).isEmpty()
        }
        assertWithMessage("Proxmox files that use OkHttp").that(naming("okhttp3").filter { "Proxmox" in it })
            .containsExactly("ProxmoxOkHttp.kt")
    }

    /**
     * Host Scan's SNMP discovery is SNMP4J's only through [com.jetsetslow.omniterm.data.SnmpDiscoveryEngine]
     * (in `Snmp4jEngine.kt`), and the one community it sends is "public": nothing else names SNMP4J,
     * and no community is passed in from elsewhere.
     */
    @Test
    fun hostScansDiscoveryStaysBehindItsSeams() {
        assertWithMessage("files that implement the discovery engine").that(
            texts.filterValues { Regex("""object\s+\w+\s*:[^{]*\bSnmpDiscoveryEngine\b""").containsMatchIn(it) }.keys,
        ).containsExactly("Snmp4jEngine.kt")
        val adapter = texts.getValue("Snmp4jEngine.kt")
        assertWithMessage("the scan's community").that(Regex("""community = OctetString\(SnmpDiscovery\.COMMUNITY\)""").containsMatchIn(adapter)).isTrue()
        assertWithMessage("SNMP4J's discovery").that(adapter).contains("discoverAuthoritativeEngineID")
    }

    /**
     * Network shares reach a VPN tunnel through one thin adapter: only `ShareTunnelSockets.kt` hands
     * smbj, commons-net and OkHttp the tunnel's sockets, so the Go core's engine replaces that file
     * alone, and the clients themselves name no part of the tunnel. Which way a share goes
     * (`ShareRoute.kt`) is plain data that uses no network library.
     */
    @Test
    fun sharesReachTheirTunnelThroughOneAdapter() {
        val shareFiles = texts.filterValues { it.contains("package com.jetsetslow.omniterm.data.shares\n") }.keys
        assertWithMessage("the share files").that(shareFiles).containsAtLeast("SmbFsClient.kt", "FtpFsClient.kt", "WebDavFsClient.kt", "ShareRoute.kt")
        val dialers = Regex("""\b(TunnelHttpSocketFactory|TunnelSocketFactory|TunnelSocket|TunnelDns)\b|TunnelManager\.dial\(""")
        assertWithMessage("share files that hand a library the tunnel")
            .that(shareFiles.filter { dialers.containsMatchIn(texts.getValue(it)) })
            .containsExactly("ShareTunnelSockets.kt")
        // Each library only in its client and the adapter. Host Scan also lists a LAN host's SMB
        // shares with smbj (AppViewModel), directly on the local network and never through a tunnel.
        assertWithMessage("files that use smbj").that(naming("com.hierynomus"))
            .containsExactly("SmbFsClient.kt", "ShareTunnelSockets.kt", "AppViewModel.kt")
        assertWithMessage("files that use commons-net").that(naming("org.apache.commons.net"))
            .containsExactly("FtpFsClient.kt", "ShareTunnelSockets.kt")
        assertWithMessage("share files that use OkHttp").that(shareFiles.filter { it in naming("okhttp3") })
            .containsExactly("WebDavFsClient.kt", "ShareTunnelSockets.kt")
        val route = texts.getValue("ShareRoute.kt")
        for (library in listOf("com.hierynomus", "org.apache.commons.net", "okhttp3", "javax.net", "java.net", "com.jcraft")) {
            assertWithMessage("ShareRoute.kt uses $library").that(Regex("""\b${Regex.escape(library)}\.""").containsMatchIn(route)).isFalse()
        }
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
