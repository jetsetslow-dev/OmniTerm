package com.jetsetslow.omniterm.data

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.jetsetslow.omniterm.data.tunnel.GoTunnelEngine
import com.jetsetslow.omniterm.data.tunnel.RunningTunnel
import com.jetsetslow.omniterm.data.tunnel.SocketLink
import com.jetsetslow.omniterm.data.tunnel.TunnelEngine
import com.jetsetslow.omniterm.data.tunnel.TunnelLink
import com.jetsetslow.omniterm.data.tunnel.TunnelManager
import com.jetsetslow.omniterm.data.tunnel.TunnelNode
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpsConfigurator
import com.sun.net.httpserver.HttpsServer
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Test
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/**
 * The Proxmox client against an in-process HTTPS server with its own self-signed certificate, as a
 * Proxmox node has: the certificate is trusted only once its fingerprint is, the token goes only in
 * its header, actions wait for their task, and a server behind a tunnel is dialled only through it.
 */
class ProxmoxApiTest {
    private data class Seen(val method: String, val path: String, val query: String?, val auth: String?, val body: String)

    private val seen = Collections.synchronizedList(mutableListOf<Seen>())
    private var taskPolls = AtomicInteger()
    private var taskExit = "OK"
    private lateinit var https: HttpsServer

    @Before
    fun startServer() {
        synchronized(ProxmoxApi.logs) { ProxmoxApi.logs.clear() }
        https = HttpsServer.create(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0)
        https.httpsConfigurator = HttpsConfigurator(certificate.serverContext)
        https.createContext("/") { exchange -> exchange.use { answer(it) } }
        https.start()
    }

    @After
    fun stopServer() {
        https.stop(0)
        TunnelManager.stopAll()
        TunnelManager.engine = GoTunnelEngine
    }

    private fun answer(exchange: HttpExchange) {
        val body = exchange.requestBody.readBytes().decodeToString()
        val path = exchange.requestURI.rawPath
        seen += Seen(exchange.requestMethod, path, exchange.requestURI.rawQuery, exchange.requestHeaders.getFirst("Authorization"), body)
        val auth = exchange.requestHeaders.getFirst("Authorization")
        if (auth != "PVEAPIToken=$TOKEN_ID=$SECRET") return reply(exchange, 401, "{\"data\":null}")
        val data = when {
            path == "/api2/json/version" -> """{"version":"8.4.1"}"""
            path == "/api2/json/behind-a-login-page" -> return reply(exchange, 200, "<html>Sign in</html>")
            path == "/api2/json/nodes" -> """[{"node":"pve1","status":"online","cpu":0.25,"maxcpu":8,"mem":2147483648,"maxmem":8589934592,"uptime":7200},{"node":"pve2","status":"offline"}]"""
            path == "/api2/json/cluster/resources" -> """[{"id":"qemu/100","vmid":100,"type":"qemu","name":"web","node":"pve1","status":"running","cpu":0.5,"maxcpu":2,"mem":1073741824,"maxmem":4294967296,"uptime":60,"template":0},
                {"id":"lxc/200","vmid":200,"type":"lxc","name":"dns","node":"pve1","status":"stopped","template":0},
                {"id":"storage/pve1/local","type":"storage","node":"pve1"}]"""
            path == "/api2/json/nodes/pve1/tasks" -> """[{"upid":"UPID:pve1:1:2:3:vzdump:100:root@pam:","node":"pve1","type":"vzdump","id":"100","user":"root@pam","starttime":1762905600,"endtime":1762905900,"status":"OK"},
                {"upid":"UPID:pve1:1:2:4:vzdump:200:root@pam:","node":"pve1","type":"vzdump","id":"200","user":"root@pam","starttime":1762909200,"endtime":1762909230,"status":"ERROR: storage is not online"},
                {"upid":"$JOB","node":"pve1","type":"vzdump","id":"","user":"root@pam","starttime":1762912800,"endtime":1762913000,"status":"job errors"}]"""
            path == "/api2/json/nodes/pve1/tasks/$JOB/log" -> {
                val q = exchange.requestURI.rawQuery.orEmpty().split('&').associate { it.substringBefore('=') to it.substringAfter('=') }
                val start = q["start"]?.toIntOrNull() ?: 0
                val limit = q["limit"]?.toIntOrNull() ?: 50
                JOB_LOG.drop(start).take(limit).withIndex().joinToString(",", "[", "]") { (i, t) -> "{\"n\":${start + i + 1},\"t\":\"$t\"}" }
            }
            path.startsWith("/api2/json/nodes/pve1/tasks/UPID:") && path.endsWith("/status") ->
                if (taskPolls.incrementAndGet() < 2) """{"status":"running"}""" else """{"status":"stopped","exitstatus":"$taskExit"}"""
            path == "/api2/json/nodes/pve1/qemu/100/snapshot" && exchange.requestMethod == "GET" ->
                """[{"name":"older","snaptime":1000,"description":"first\n"},{"name":"newer","snaptime":2000,"description":""},{"name":"current","description":"You are here!"}]"""
            exchange.requestMethod != "GET" -> "\"UPID:pve1:00000001:00000002:00000003:qmstop:100:$TOKEN_ID:\""
            else -> return reply(exchange, 501, "{\"data\":null}")
        }
        reply(exchange, 200, "{\"data\":$data}")
    }

    private fun reply(exchange: HttpExchange, code: Int, body: String) {
        val bytes = body.toByteArray()
        exchange.sendResponseHeaders(code, bytes.size.toLong())
        exchange.responseBody.write(bytes)
    }

    private fun server(fingerprint: String = FINGERPRINT, host: String = "127.0.0.1", port: Int = https.address.port, tunnelHost: String = "") =
        ProxmoxServerEntity(name = "lab", host = host, port = port, tokenId = TOKEN_ID, tokenSecret = SECRET, fingerprint = fingerprint, tunnelHost = tunnelHost)

    private fun api(server: ProxmoxServerEntity, tunnelId: Int? = null) = ProxmoxApi(OkHttpProxmoxTransport(server, tunnelId))

    private val guest = Proxmox.Guest("pve1", 100, "qemu", "web", "running", null, null, null, null, null, false)

    @Test
    fun aCertificateNotTrustedYetIsRefusedWithItsFingerprintBeforeAnyRequest() = runBlocking {
        val refused = runCatching { api(server(fingerprint = "")).overview() }.exceptionOrNull()
        assertThat(refused).isInstanceOf(ProxmoxUntrusted::class.java)
        val untrusted = refused as ProxmoxUntrusted
        assertThat(untrusted.fingerprint).isEqualTo(FINGERPRINT)
        assertThat(untrusted.changed).isFalse()
        assertWithMessage("no request reached the server, so the token went nowhere").that(seen).isEmpty()

        val changed = runCatching { api(server(fingerprint = "AB:".repeat(31) + "AB")).overview() }.exceptionOrNull()
        assertThat((changed as ProxmoxUntrusted).changed).isTrue()
        assertThat(seen).isEmpty()
    }

    @Test
    fun theTrustedCertificateReadsTheServerWithTheTokenInItsHeaderOnly() = runBlocking {
        val overview = api(server(fingerprint = FINGERPRINT.lowercase().replace(":", ""))).overview()
        assertThat(overview.version).isEqualTo("8.4.1")
        assertThat(overview.nodes.map { it.name to it.online }).containsExactly("pve1" to true, "pve2" to false).inOrder()
        assertThat(overview.nodes[0].memTotal).isEqualTo(8589934592L)
        assertThat(overview.guests.map { it.label }).containsExactly("VM 100 (web)", "CT 200 (dns)").inOrder()
        assertThat(overview.guests[0].cpu).isWithin(0.001f).of(0.5f)
        assertThat(overview.backups.map { it.id to it.ok }).containsExactly("" to false, "200" to false, "100" to true).inOrder()
        assertWithMessage("backup tasks are read from online nodes only").that(seen.map { it.path }).doesNotContain("/api2/json/nodes/pve2/tasks")
        assertThat(seen.single { it.path == "/api2/json/nodes/pve1/tasks" }.query).isEqualTo("typefilter=vzdump&limit=50")

        // A scheduled job names no guest: its log says which it backed up, and how each went.
        assertThat(overview.runs.map { it.task.id to it.guests }).containsExactly(
            "" to mapOf(100 to null, 101 to "no space left on device"),
            "200" to mapOf(200 to "ERROR: storage is not online"),
            "100" to mapOf(100 to null),
        ).inOrder()
        assertWithMessage("the log is read a page at a time").that(seen.filter { it.path.endsWith("/log") }.map { it.query })
            .containsExactly("start=0&limit=500", "start=500&limit=500").inOrder()
        assertThat(Proxmox.newestBackup(overview, 100)?.upid).isEqualTo(JOB)
        assertWithMessage("only failed backups").that(Proxmox.newestBackup(overview, 200)).isNull()
        assertThat(Proxmox.newestBackup(overview, 101)).isNull()
        assertThat(Proxmox.newestBackup(overview, null)?.upid).isEqualTo(JOB)
        assertThat(Proxmox.failedBackups(overview)).containsExactly("VM 101: no space left on device", "CT 200 (dns): ERROR: storage is not online").inOrder()
        api(server()).overview()
        assertWithMessage("a finished job's log is read once").that(seen.count { it.path.endsWith("/log") }).isEqualTo(2)
        assertThat(seen.map { it.auth }.toSet()).containsExactly("PVEAPIToken=$TOKEN_ID=$SECRET")
        assertThat(seen.none { SECRET in it.path || SECRET in it.query.orEmpty() || SECRET in it.body }).isTrue()

        val snapshots = api(server()).snapshots(guest)
        assertThat(snapshots.map { it.name }).containsExactly("newer", "older").inOrder()
        assertThat(snapshots[1].description).isEqualTo("first")
    }

    /** One node that hangs used to lose the guests and the other nodes' backups as well. */
    @Test
    fun aNodeThatDoesNotGiveItsTasksIsNamedAndTheRestIsShown() = runBlocking {
        val transport = object : ProxmoxTransport {
            var refusal: Exception = ProxmoxException("timeout")
            override suspend fun call(method: ProxmoxTransport.Method, path: List<String>, query: Map<String, String>, form: Map<String, String>): Any? = when (path) {
                listOf("version") -> mapOf("version" to "8.4.1")
                listOf("nodes") -> listOf("pve1", "pve2").map { mapOf("node" to it, "status" to "online") }
                listOf("cluster", "resources") -> listOf(mapOf("node" to "pve1", "vmid" to 100, "type" to "qemu", "name" to "web", "status" to "running"))
                listOf("nodes", "pve1", "tasks") -> listOf(
                    mapOf("upid" to "UPID:pve1:1", "node" to "pve1", "type" to "vzdump", "id" to "100", "user" to "root@pam", "starttime" to 1, "endtime" to 61, "status" to "OK"),
                )
                listOf("nodes", "pve2", "tasks") -> throw refusal
                else -> emptyList<Any>()
            }
        }
        val overview = ProxmoxApi(transport).overview()
        assertThat(overview.partial).isEqualTo("pve2: timeout")
        assertThat(overview.guests.map { it.label }).containsExactly("VM 100 (web)")
        assertThat(overview.backups.map { it.node }).containsExactly("pve1")
        // A certificate that changed is never a detail of the list.
        transport.refusal = ProxmoxUntrusted(FINGERPRINT, true)
        assertThat(runCatching { ProxmoxApi(transport).overview() }.exceptionOrNull()).isInstanceOf(ProxmoxUntrusted::class.java)
    }

    @Test
    fun actionsGoToTheirEndpointsAndWaitForTheirTask() = runBlocking {
        val api = api(server())
        assertThat(api.power(guest, Proxmox.Power.STOP)).isEqualTo("OK")
        assertThat(seen.first().let { it.method to it.path }).isEqualTo("POST" to "/api2/json/nodes/pve1/qemu/100/status/stop")
        assertWithMessage("it waited for the task to end").that(taskPolls.get()).isEqualTo(2)

        seen.clear(); taskPolls.set(0)
        api.createSnapshot(guest, "before-upgrade", "  kernel 6.8 ")
        assertThat(seen.first().let { Triple(it.method, it.path, it.body) })
            .isEqualTo(Triple("POST", "/api2/json/nodes/pve1/qemu/100/snapshot", "snapname=before-upgrade&description=kernel%206.8"))

        seen.clear(); taskPolls.set(0)
        api.rollback(guest, "older")
        assertThat(seen.first().let { it.method to it.path }).isEqualTo("POST" to "/api2/json/nodes/pve1/qemu/100/snapshot/older/rollback")

        seen.clear(); taskPolls.set(0)
        api.deleteSnapshot(guest, "older")
        assertThat(seen.first().let { it.method to it.path }).isEqualTo("DELETE" to "/api2/json/nodes/pve1/qemu/100/snapshot/older")

        seen.clear(); taskPolls.set(0); taskExit = "can't lock file '/var/lock/qemu-server/lock-100.conf' - got timeout"
        val failed = assertThrows(ProxmoxException::class.java) { runBlocking { api.power(guest, Proxmox.Power.START) } }
        assertThat(failed.message).isEqualTo("The task failed: $taskExit")

        seen.clear()
        val badName = assertThrows(ProxmoxException::class.java) { runBlocking { api.createSnapshot(guest, "1st", "") } }
        assertThat(badName.message).contains("starting with a letter")
        assertWithMessage("a name Proxmox would refuse is not sent").that(seen).isEmpty()
    }

    @Test
    fun anActionStillRunningWhenTheWaitEndsIsNotReportedAsDone() = runBlocking {
        // The fake task never stops within this short wait, as a rollback or snapshot of a large
        // VM outlasts the real one. The caller must not be told it finished.
        val api = ProxmoxApi(OkHttpProxmoxTransport(server(), null), taskWaitMs = 200)
        val thrown = assertThrows(ProxmoxException::class.java) {
            runBlocking { api.power(guest, Proxmox.Power.STOP) }
        }
        assertThat(thrown.message).contains("still running")
    }

    @Test
    fun aWrongTokenAndTheServersRefusalsSayWhy() = runBlocking {
        val wrong = assertThrows(ProxmoxException::class.java) { runBlocking { api(server().copy(tokenSecret = "nope")).overview() } }
        assertThat(wrong.message).startsWith("Proxmox refused the token")
        val transport = OkHttpProxmoxTransport(server(), null)
        val notProxmox = assertThrows(ProxmoxException::class.java) { runBlocking { transport.call(ProxmoxTransport.Method.GET, listOf("behind-a-login-page")) } }
        assertThat(notProxmox.message).endsWith("did not answer as Proxmox VE does")
        val badHost = OkHttpProxmoxTransport(server(host = "a:b:c"), null)
        val unusable = assertThrows(ProxmoxException::class.java) { runBlocking { badHost.call(ProxmoxTransport.Method.GET, listOf("version")) } }
        assertThat(unusable.message).isEqualTo("a:b:c is not an address OmniTerm can connect to")
        assertThat(Proxmox.refusal(403, "Permission check failed (/vms/100, VM.PowerMgmt)", mapOf("data" to null)))
            .startsWith("The token may not do this: Permission check failed (/vms/100, VM.PowerMgmt).")
        assertThat(Proxmox.refusal(400, "Parameter verification failed.", mapOf("data" to null, "errors" to mapOf("snapname" to "invalid format\n"))))
            .isEqualTo("Proxmox answered 400 Parameter verification failed. (snapname: invalid format)")
        assertThat(Proxmox.problem(server().copy(tokenId = "root@pam"))).contains("user@pam!name")
        assertThat(Proxmox.problem(server().copy(tokenSecret = " "))).isNotNull()
        assertThat(Proxmox.problem(server())).isNull()
        for (host in listOf("192.168.1.10", "pve.lan", "pve-1.home.arpa.", "münchen.lan", "fd00::1", "[fd00::1]", "::ffff:192.0.2.1")) {
            assertWithMessage(host).that(Proxmox.problem(server(host = host))).isNull()
        }
        for (host in listOf("pve lan", "https://pve.lan", "pve.lan/api", "pve..lan", "-pve.lan", "pve.lan:8006", "user@pve")) {
            assertWithMessage(host).that(Proxmox.problem(server(host = host))).startsWith("Enter the server's address")
        }
        assertThat(Proxmox.snapshotNameProblem("current")).isNotNull()
        assertThat(Proxmox.snapshotNameProblem("pre_v2-1")).isNull()
    }

    /** Tunnel 7, named [name], of [kind]: every connection through it reaches this test's server. */
    private fun tunnelToServer(name: String, kind: String): MutableList<String> {
        val dials = Collections.synchronizedList(mutableListOf<String>())
        TunnelManager.stopAll()
        TunnelManager.engine = object : TunnelEngine {
            override fun check(kind: String, config: String): String? = null
            override fun start(kind: String, config: String, resolve: (String) -> List<String>, node: TunnelNode) = object : RunningTunnel {
                override fun dial(host: String, port: Int, timeoutMs: Int): TunnelLink {
                    dials += "$host:$port"
                    return SocketLink(Socket("127.0.0.1", https.address.port))
                }
                override val connections = 0
                override val lastHandshake = 1L
                override val bytesIn = 0L
                override val bytesOut = 0L
                override fun close() {}
            }
        }
        TunnelManager.attachSource({ TunnelEntity(id = 7, name = name, kind = kind, config = "conf") })
        return dials
    }

    @Test
    fun aServerBehindACloudflareAccessTunnelIsRefusedNotDialled() = runBlocking {
        // Access reaches one published SSH service, so the API is never asked through it.
        val dials = tunnelToServer("Edge", TunnelKinds.CLOUDFLARE_ACCESS)
        val e = assertThrows(ProxmoxException::class.java) { runBlocking { api(server(host = "pve.home.invalid"), 7).overview() } }
        assertThat(e.message).contains("\"Edge\" is a Cloudflare Access tunnel: it carries SSH only")
        assertThat(dials).isEmpty()
    }

    @Test
    fun aServerBehindATunnelIsDialledOnlyThroughItAtItsTunnelAddress() = runBlocking {
        val dials = tunnelToServer("Home", TunnelKinds.WIREGUARD)
        ServerSocket(0, 5, InetAddress.getByName("127.0.0.1")).use { direct ->
            val accepted = AtomicInteger()
            thread(isDaemon = true) { while (!direct.isClosed) runCatching { direct.accept().close(); accepted.incrementAndGet() } }
            // Its own name never resolves on the phone; through the tunnel it is dialled at 100.64.0.7.
            val behind = server(host = "pve.home.invalid", port = direct.localPort, tunnelHost = "100.64.0.7")
            assertThat(api(behind, 7).overview().version).isEqualTo("8.4.1")
            assertThat(dials.toSet()).containsExactly("100.64.0.7:${direct.localPort}")
            val viaOwnName = api(server(host = "127.0.0.1", port = direct.localPort), 7).overview()
            assertThat(viaOwnName.guests).hasSize(2)
            assertThat(dials.last()).isEqualTo("127.0.0.1:${direct.localPort}")
            Thread.sleep(200)
            assertWithMessage("nothing went to the server's address directly").that(accepted.get()).isEqualTo(0)
        }
    }

    @Test
    fun aBackupJobsLogSaysHowEachGuestWentEvenWhenTheJobWasStopped() {
        val lines = listOf(
            "INFO: starting new backup job: vzdump 100 101 102",
            "INFO: Starting Backup of VM 100 (qemu)",
            "INFO: Finished Backup of VM 100 (00:00:58)",
            "INFO: Starting Backup of VM 101 (lxc)",
            "ERROR: Backup of VM 101 failed - unable to create temporary directory",
            "INFO: Starting Backup of VM 102 (qemu)",
        )
        assertThat(Proxmox.backupLog(lines, "interrupted by signal"))
            .containsExactly(100, null, 101, "unable to create temporary directory", 102, "interrupted by signal").inOrder()
        assertThat(Proxmox.backupLog(lines, "OK")[102]).isEqualTo("did not finish")
        val running = Proxmox.Task("UPID:pve1:9", "pve1", "vzdump", "", "root@pam", 1L, null, "")
        assertWithMessage("a job still running has no result yet").that(Proxmox.run(running, emptyMap())).isNull()
        val guest = Proxmox.Task("UPID:pve1:8", "pve1", "vzdump", "300", "root@pam", 1L, 2L, "WARNINGS: 1")
        assertThat(Proxmox.run(guest, null)?.guests).containsExactly(300, null)
        assertThat(Proxmox.sameHost("[fd00::1]", "FD00::1")).isTrue()
        assertThat(Proxmox.sameHost("pve.lan.", "PVE.lan")).isTrue()
        assertThat(Proxmox.sameHost("", "")).isFalse()
    }

    companion object {
        private const val TOKEN_ID = "monitor@pve!phone"
        private const val SECRET = "5f1c0d1e-test-only-secret"
        private const val JOB = "UPID:pve1:1:2:5:vzdump::root@pam:"
        /** A job of two guests, long enough to take two pages. */
        private val JOB_LOG = listOf("INFO: starting new backup job: vzdump 100 101 --mode snapshot", "INFO: Starting Backup of VM 100 (qemu)") +
            List(520) { "INFO: progress ${it / 5}% (read 1 GiB of 100 GiB)" } +
            listOf("INFO: Finished Backup of VM 100 (00:10:00)", "INFO: Starting Backup of VM 101 (qemu)", "ERROR: Backup of VM 101 failed - no space left on device", "INFO: Backup job finished with errors", "TASK ERROR: job errors")
        private lateinit var certificate: SelfSignedCertificate
        private val FINGERPRINT get() = certificate.fingerprint

        @BeforeClass @JvmStatic
        fun makeCertificate() {
            certificate = SelfSignedCertificate()
        }
    }
}
