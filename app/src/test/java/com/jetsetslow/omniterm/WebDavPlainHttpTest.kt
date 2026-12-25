package com.jetsetslow.omniterm

import com.jetsetslow.omniterm.data.shares.MAX_PROPFIND_BYTES
import com.jetsetslow.omniterm.data.shares.WebDavFsClient
import com.jetsetslow.omniterm.data.shares.readCappedBytes
import java.io.ByteArrayInputStream
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.ServerSocket
import java.util.Base64
import kotlin.concurrent.thread

/**
 * A WebDAV share with "Use HTTPS" off talks plain HTTP (the share form warns that the password then
 * travels in clear text). The client used to refuse to exist with `https = false`, so a share the
 * user had deliberately set to HTTP could not be opened at all.
 */
class WebDavPlainHttpTest {

    @Test
    fun `a share with HTTPS off reaches the server over plain HTTP with its credentials`() {
        ServerSocket(0).use { server ->
            val request = StringBuilder()
            val responder = thread {
                server.accept().use { socket ->
                    val reader = socket.getInputStream().bufferedReader()
                    while (true) {
                        val line = reader.readLine() ?: break
                        if (line.isEmpty()) break
                        request.appendLine(line)
                    }
                    socket.getOutputStream().write(
                        "HTTP/1.1 201 Created\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray(),
                    )
                }
            }

            val client = WebDavFsClient(
                host = "127.0.0.1",
                port = server.localPort,
                https = false,
                username = "alice",
                password = "pw",
                anonymous = false,
            )
            runBlocking { client.mkdir("/new") }
            responder.join(5_000)

            val lines = request.lines()
            // A plain-text request line could only have been read by a plain socket: TLS would
            // have opened with a binary ClientHello.
            assertEquals("MKCOL /new/ HTTP/1.1", lines.first())
            val basic = Base64.getEncoder().encodeToString("alice:pw".toByteArray())
            assertTrue(lines.any { it.equals("Authorization: Basic $basic", ignoreCase = true) })
        }
    }

    /**
     * A PROPFIND body is buffered whole for parsing, so its size is capped: a body at the cap
     * reads fine, one byte past it is refused as too large instead of being buffered unboundedly.
     */
    @Test
    fun `a propfind body past the cap is refused`() {
        val atCap = ByteArray(16) { 'x'.code.toByte() }
        assertEquals(16, readCappedBytes(ByteArrayInputStream(atCap), maxBytes = 16).size)

        val over = runCatching {
            readCappedBytes(ByteArrayInputStream(ByteArray(17)), maxBytes = 16)
        }.exceptionOrNull()
        assertTrue("expected a too-large refusal, got $over", over is java.io.IOException)
        assertTrue("failure: ${over?.message}", over?.message.orEmpty().contains("too large"))
    }

    /**
     * The cap is also enforced from Content-Length before the body is read: a server declaring
     * an over-cap multistatus gets a "too large" listing error, not an OOM.
     */
    @Test
    fun `an over-cap propfind content-length is refused before reading`() {
        ServerSocket(0).use { server ->
            val responder = thread {
                runCatching {
                    server.accept().use { socket ->
                        val reader = socket.getInputStream().bufferedReader()
                        var contentLength = 0
                        while (true) {
                            val line = reader.readLine() ?: break
                            if (line.isEmpty()) break
                            if (line.startsWith("Content-Length:", ignoreCase = true)) {
                                contentLength = line.substringAfter(':').trim().toIntOrNull() ?: 0
                            }
                        }
                        val body = CharArray(contentLength)
                        var read = 0
                        while (read < contentLength) {
                            val chunk = reader.read(body, read, contentLength - read)
                            if (chunk < 0) break
                            read += chunk
                        }
                        val head = "HTTP/1.1 207 Multi-Status\r\nContent-Type: application/xml; charset=utf-8\r\n" +
                            "Content-Length: ${MAX_PROPFIND_BYTES + 1}\r\nConnection: close\r\n\r\n"
                        socket.getOutputStream().write(head.toByteArray(Charsets.UTF_8))
                        socket.getOutputStream().flush()
                    }
                }
            }

            val client = WebDavFsClient(
                host = "127.0.0.1",
                port = server.localPort,
                https = false,
                username = "",
                password = "",
                anonymous = true,
            )
            val failure = runCatching { runBlocking { client.list("/dav") } }.exceptionOrNull()
            responder.join(5_000)
            assertTrue("expected a too-large refusal, got $failure", failure is java.io.IOException)
            assertTrue("failure: ${failure?.message}", failure?.message.orEmpty().contains("too large"))
        }
    }
}

/**
 * Cleartext is now permitted app-wide so a WebDAV share can be set to plain HTTP. The speed test
 * used to rely on the network policy to refuse an http:// URL; it must refuse it itself.
 */
class SpeedTestUrlTest {

    @Test
    fun `only an https URL with a host is accepted`() {
        assertEquals(null, com.jetsetslow.omniterm.ui.speedTestUrlError("https://speed.cloudflare.com/__down?bytes=1"))
        for (url in listOf("http://example.com/test.bin", "not a url", "ftp://example.com/x", "https:///nohost")) {
            assertEquals(url, "Enter a valid HTTPS download URL.", com.jetsetslow.omniterm.ui.speedTestUrlError(url))
        }
    }

    @Test
    fun `an https host with an underscore is accepted and the rest stay refused`() {
        assertEquals(null, com.jetsetslow.omniterm.ui.speedTestUrlError("https://my_server.example.com/__down?bytes=1"))
        assertEquals(null, com.jetsetslow.omniterm.ui.speedTestUrlError("https://user@my_server.example.com/__down?bytes=1"))
        for (url in listOf(
            "http://my_server.example.com/test.bin",
            "ftp://my_server.example.com/x",
            "https://my_server.example.com:abc/x",
            "https://my_server.example.com/x y",
            "https:///nohost",
        )) {
            assertEquals(url, "Enter a valid HTTPS download URL.", com.jetsetslow.omniterm.ui.speedTestUrlError(url))
        }
    }
}
