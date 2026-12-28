package com.jetsetslow.omniterm.data.mcp

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.net.Socket
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** The MCP server's HTTP side over a real loopback socket: what gets in, and what is turned away. */
class McpHttpServerTest {
    private val token = "omt_good-token-0123456789ab"
    @Volatile private var hash: String? = sha256(token)
    private val bodies = mutableListOf<String>()
    private val refused = mutableListOf<Int>()
    private lateinit var server: McpHttpServer
    private var port = 0

    @Before
    fun start() {
        server = McpHttpServer(
            tokenHash = { hash },
            handler = { body, headers ->
                synchronized(bodies) { bodies += body }
                McpReply(200, """{"ok":true,"ua":"${headers["user-agent"].orEmpty()}"}""")
            },
            onRefused = { synchronized(refused) { refused += it } },
        )
        port = server.start(0)
    }

    @After
    fun stop() = server.close()

    @Test
    fun aPortHeldByAnotherServerBindsOnceFreedAndServes() {
        val other = McpHttpServer(tokenHash = { hash }, handler = { _, _ -> McpReply(200, """{"ok":true}""") })
        try {
            // The port is taken: binding fails, as McpService's listen retry sees it.
            val failure = runCatching { other.start(port) }.exceptionOrNull()
            assertThat(failure).isInstanceOf(java.net.BindException::class.java)
            // Freed: the same server instance binds the port and answers, no restart of the
            // process or a fresh server object needed (stop() closed only the old listener).
            server.stop()
            assertThat(other.start(port)).isEqualTo(port)
            val answer = request()
            assertThat(answer.status).isEqualTo(200)
        } finally {
            other.close()
        }
    }

    /**
     * A server whose handler waits on [approval] like a pending user approval, then counts the
     * execution. [started] fires as the handler enters, before it waits; [holdBeforeAwait], when
     * given, holds it there so a test can land the answer before the wait begins. [fire] sends
     * one authorised request on a thread (the reply blocks until the handler returns) and
     * returns that thread.
     */
    private class PendingApproval(
        tokenHash: suspend () -> String?,
        val approval: CompletableDeferred<Unit> = CompletableDeferred(),
        val started: CountDownLatch = CountDownLatch(1),
        val cancelled: AtomicBoolean = AtomicBoolean(false),
        val executed: AtomicInteger = AtomicInteger(0),
        val holdBeforeAwait: CountDownLatch? = null,
    ) {
        val server = McpHttpServer(tokenHash = tokenHash, handler = { _, _ ->
            started.countDown()
            holdBeforeAwait?.await()
            try {
                approval.await()
                // McpApprovals.ask's recheck: a deferred completed before this wait begins
                // returns at once without rechecking a cancelled job, so recheck before
                // anything executes on the back of the answer.
                currentCoroutineContext().ensureActive()
            } catch (e: CancellationException) {
                cancelled.set(true)
                throw e
            }
            executed.incrementAndGet()
            McpReply(200, """{"ok":true}""")
        })
        val port: Int = server.start(0)

        fun fire(token: String): Thread = Thread {
            runCatching {
                Socket("127.0.0.1", port).use { socket ->
                    socket.soTimeout = 10_000
                    val body = """{"jsonrpc":"2.0","id":1,"method":"tools/call"}"""
                    val head = "POST /mcp HTTP/1.1\r\nHost: 127.0.0.1:$port\r\nAuthorization: Bearer $token\r\n" +
                        "Content-Type: application/json\r\nContent-Length: ${body.length}\r\n\r\n"
                    socket.getOutputStream().write((head + body).toByteArray(Charsets.ISO_8859_1))
                    socket.getOutputStream().flush()
                    socket.getInputStream().readBytes()
                }
            }
        }.apply { isDaemon = true; start() }
    }

    @Test
    fun closeCancelsAPendingApprovalSoNothingExecutesWhenItIsAnsweredLater() {
        // What McpService.listen() now does on a rebind: close the previous server in full.
        // An approval answered afterwards must execute nothing (its handler is cancelled).
        val pending = PendingApproval({ hash })
        try {
            val caller = pending.fire(token)
            assertThat(pending.started.await(5, TimeUnit.SECONDS)).isTrue()
            pending.server.close()
            pending.approval.complete(Unit)
            caller.join(5_000)
            assertThat(pending.cancelled.get()).isTrue()
            assertThat(pending.executed.get()).isEqualTo(0)
        } finally {
            pending.server.close()
        }
    }

    @Test
    fun closeCancelsAnApprovalAnsweredBeforeTheHandlerWaits() {
        // The ordering the test above only meets when the scheduler cooperates, pinned: the
        // handler is held before its wait while close() cancels its job and the answer lands.
        // A bare await() of that completed deferred would return straight into execution.
        val hold = CountDownLatch(1)
        val pending = PendingApproval({ hash }, holdBeforeAwait = hold)
        try {
            val caller = pending.fire(token)
            assertThat(pending.started.await(5, TimeUnit.SECONDS)).isTrue()
            pending.server.close()
            pending.approval.complete(Unit)
            hold.countDown()
            caller.join(5_000)
            assertThat(pending.cancelled.get()).isTrue()
            assertThat(pending.executed.get()).isEqualTo(0)
        } finally {
            hold.countDown()
            pending.server.close()
        }
    }

    @Test
    fun stopAloneLeavesAnInFlightCallRunningToCompletion() {
        // stop() is listener-only by design (same-instance restart): a call already in flight
        // finishes when its approval arrives. Replacement is what must use close().
        val pending = PendingApproval({ hash })
        try {
            val caller = pending.fire(token)
            assertThat(pending.started.await(5, TimeUnit.SECONDS)).isTrue()
            pending.server.stop()
            pending.approval.complete(Unit)
            caller.join(5_000)
            assertThat(pending.executed.get()).isEqualTo(1)
            assertThat(pending.cancelled.get()).isFalse()
        } finally {
            pending.server.close()
        }
    }

    private data class Answer(val status: Int, val headers: Map<String, String>, val body: String)

    private fun request(
        method: String = "POST",
        path: String = "/mcp",
        headers: Map<String, String> = good(),
        body: String? = """{"jsonrpc":"2.0","id":1,"method":"ping"}""",
        raw: ByteArray? = null,
    ): Answer {
        Socket("127.0.0.1", port).use { socket ->
            socket.soTimeout = 10_000
            val out = socket.getOutputStream()
            if (raw != null) out.write(raw) else {
                val payload = body?.toByteArray(Charsets.UTF_8)
                val head = buildString {
                    append("$method $path HTTP/1.1\r\n")
                    headers.forEach { (k, v) -> append("$k: $v\r\n") }
                    if (payload != null && headers.keys.none { it.equals("transfer-encoding", true) || it.equals("content-length", true) }) {
                        append("Content-Length: ${payload.size}\r\n")
                    }
                    append("\r\n")
                }
                out.write(head.toByteArray(Charsets.ISO_8859_1))
                if (payload != null) out.write(payload)
            }
            out.flush()
            val text = socket.getInputStream().readBytes().toString(Charsets.UTF_8)
            val (head, rest) = text.split("\r\n\r\n", limit = 2).let { it[0] to it.getOrElse(1) { "" } }
            val lines = head.split("\r\n")
            val status = lines.first().split(' ')[1].toInt()
            val hs = lines.drop(1).associate { it.substringBefore(':').lowercase() to it.substringAfter(':').trim() }
            return Answer(status, hs, rest)
        }
    }

    private fun good() = mapOf(
        "Host" to "127.0.0.1:$port",
        "Authorization" to "Bearer $token",
        "Content-Type" to "application/json",
        "Accept" to "application/json, text/event-stream",
        "User-Agent" to "test-agent",
    )

    @Test
    fun itListensOnLoopbackOnly() {
        // The address it bound is the loopback one: nothing on the network can reach it.
        val field = McpHttpServer::class.java.getDeclaredField("socket").apply { isAccessible = true }
        val socket = field.get(server) as java.net.ServerSocket
        assertThat(socket.inetAddress.isLoopbackAddress).isTrue()
        assertWithMessage("127.0.0.1 itself, which the tunnel and clients name; never ::1 alone")
            .that(socket.inetAddress.hostAddress).isEqualTo("127.0.0.1")
    }

    @Test
    fun anAuthorisedPostReachesTheHandler() {
        val answer = request()
        assertThat(answer.status).isEqualTo(200)
        assertThat(answer.headers["content-type"]).isEqualTo("application/json")
        assertThat(answer.headers["cache-control"]).isEqualTo("no-store")
        assertThat(answer.body).isEqualTo("""{"ok":true,"ua":"test-agent"}""")
        assertThat(bodies).containsExactly("""{"jsonrpc":"2.0","id":1,"method":"ping"}""")
        assertThat(request(headers = good() + ("Host" to "localhost:9")).status).isEqualTo(200)
        assertThat(request(headers = good() + ("Host" to "[::1]:9")).status).isEqualTo(200)
        assertThat(request(headers = good() + ("Origin" to "http://127.0.0.1:3000")).status).isEqualTo(200)
        assertThat(request(headers = good() + ("Content-Type" to "application/json; charset=utf-8")).status).isEqualTo(200)
        assertThat(request(headers = good() + ("Authorization" to "bearer $token")).status).isEqualTo(200)
    }

    @Test
    fun silentConnectionsWithoutATokenDoNotKeepAnAuthorisedCallOut() {
        val silent = List(McpHttpServer.MAX_UNCHECKED * 2) { java.net.Socket("127.0.0.1", server.port!!) }
        try {
            assertThat(request().status).isEqualTo(200)
        } finally {
            silent.forEach { it.close() }
        }
    }

    @Test
    fun aMissingOrWrongTokenIsRefusedBeforeTheBodyIsRead() {
        listOf(
            good() - "Authorization",
            good() + ("Authorization" to "Bearer omt_wrong-token-0123456789"),
            good() + ("Authorization" to "Basic $token"),
            good() + ("Authorization" to "Bearer "),
        ).forEach { headers ->
            val answer = request(headers = headers)
            assertWithMessage(headers["Authorization"].orEmpty()).that(answer.status).isEqualTo(401)
            assertThat(answer.headers["www-authenticate"]).isEqualTo("Bearer")
        }
        assertThat(bodies).isEmpty()
        assertThat(refused.toSet()).containsExactly(401)
    }

    @Test
    fun aRevokedTokenLetsNothingIn() {
        hash = null
        assertThat(request().status).isEqualTo(401)
        assertThat(bodies).isEmpty()
    }

    @Test
    fun aWebPageOrARebindingNameIsRefused() {
        listOf(
            good() - "Host",
            good() + ("Host" to "evil.example:$port"),
            good() + ("Host" to "127.0.0.1.evil.example"),
            good() + ("Host" to "192.168.1.5:$port"),
        ).forEach { headers ->
            assertWithMessage(headers["Host"].orEmpty()).that(request(headers = headers).status).isEqualTo(403)
        }
        listOf("https://evil.example", "null", "http://localhost.evil.example", "http://user@127.0.0.1", "file://", "chrome-extension://abc").forEach { origin ->
            assertWithMessage(origin).that(request(headers = good() + ("Origin" to origin)).status).isEqualTo(403)
        }
        assertThat(bodies).isEmpty()
        assertThat(refused.toSet()).containsExactly(403)
    }

    @Test
    fun onlyPostToTheEndpointIsServed() {
        val get = request(method = "GET", body = null)
        assertWithMessage("a GET gets 405, not an empty stream (electerm#4431)").that(get.status).isEqualTo(405)
        assertThat(get.headers["allow"]).isEqualTo("POST")
        assertThat(get.body).contains("\"jsonrpc\"")
        assertThat(request(method = "DELETE", body = null).status).isEqualTo(405)
        assertThat(request(method = "OPTIONS", body = null).status).isEqualTo(405)
        assertThat(request(path = "/").status).isEqualTo(404)
        assertThat(request(path = "/mcp/../etc").status).isEqualTo(404)
        assertThat(bodies).isEmpty()
    }

    @Test
    fun badBodiesAreRefused() {
        assertThat(request(headers = good() + ("Content-Type" to "text/plain")).status).isEqualTo(415)
        assertThat(request(headers = good() - "Content-Type").status).isEqualTo(415)
        val big = "x".repeat(McpHttpServer.MAX_BODY_BYTES + 1)
        assertThat(request(body = big).status).isEqualTo(413)
        val noLength = buildString {
            append("POST /mcp HTTP/1.1\r\n")
            good().forEach { (k, v) -> append("$k: $v\r\n") }
            append("\r\n")
        }
        assertThat(request(raw = noLength.toByteArray()).status).isEqualTo(411)
        val twice = buildString {
            append("POST /mcp HTTP/1.1\r\n")
            (good() - "Host").forEach { (k, v) -> append("$k: $v\r\n") }
            append("Host: 127.0.0.1\r\nHost: evil.example\r\nContent-Length: 2\r\n\r\n{}")
        }
        assertWithMessage("two Host headers cannot smuggle a second name").that(request(raw = twice.toByteArray()).status).isEqualTo(400)
        assertThat(request(raw = "GARBAGE\r\n\r\n".toByteArray()).status).isEqualTo(400)
        val huge = "POST /mcp HTTP/1.1\r\nX: ${"y".repeat(McpHttpServer.MAX_HEAD_BYTES)}\r\n\r\n"
        assertThat(request(raw = huge.toByteArray()).status).isEqualTo(431)
        assertThat(request(headers = good() + ("Transfer-Encoding" to "gzip")).status).isEqualTo(501)
        assertThat(bodies).isEmpty()
    }

    @Test
    fun aChunkedBodyIsJoined() {
        val head = buildString {
            append("POST /mcp HTTP/1.1\r\n")
            good().forEach { (k, v) -> append("$k: $v\r\n") }
            append("Transfer-Encoding: chunked\r\n\r\n")
            append("5\r\n{\"a\":\r\n3;ext=1\r\n12}\r\n0\r\nTrailer: x\r\n\r\n")
        }
        assertThat(request(raw = head.toByteArray()).status).isEqualTo(200)
        assertThat(bodies).containsExactly("""{"a":12}""")
    }

    @Test
    fun aNotificationGetsAnEmptyAccepted() {
        server.stop()
        server = McpHttpServer(tokenHash = { hash }, handler = { _, _ -> McpReply(202, null) })
        port = server.start(0)
        val answer = request()
        assertThat(answer.status).isEqualTo(202)
        assertThat(answer.headers["content-length"]).isEqualTo("0")
        assertThat(answer.headers).doesNotContainKey("content-type")
    }

    @Test
    fun theBearerTokenHashIsTheHashOfThePresentedToken() {
        assertThat(McpHttpServer.bearerTokenHash("Bearer $token")).isEqualTo(hash)
        assertThat(McpHttpServer.bearerTokenHash("bearer $token")).isEqualTo(hash)
        assertThat(McpHttpServer.bearerTokenHash(null)).isNull()
        assertThat(McpHttpServer.bearerTokenHash("Basic $token")).isNull()
        assertThat(McpHttpServer.bearerTokenHash("Bearer ")).isNull()
    }

    @Test
    fun hostAndOriginParsing() {
        assertThat(McpHttpServer.hostName("[::1]:8080")).isEqualTo("::1")
        assertThat(McpHttpServer.hostName("LocalHost:1")).isEqualTo("localhost")
        assertThat(McpHttpServer.loopbackOrigin("http://localhost")).isTrue()
        assertThat(McpHttpServer.loopbackOrigin("https://[::1]:5")).isTrue()
        assertThat(McpHttpServer.loopbackOrigin("ws://127.0.0.1")).isFalse()
    }

    private companion object {
        fun sha256(text: String) = MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }
    }
}
