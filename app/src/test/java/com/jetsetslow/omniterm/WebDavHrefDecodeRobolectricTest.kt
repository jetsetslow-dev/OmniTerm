package com.jetsetslow.omniterm

import com.jetsetslow.omniterm.data.shares.WebDavFsClient
import com.jetsetslow.omniterm.data.shares.decodeWebDavPathForDisplay
import com.jetsetslow.omniterm.data.shares.decodeWebDavSegment
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.ServerSocket
import kotlin.concurrent.thread

/**
 * PROPFIND href decoding, exercised over a local socket exactly as WebDavPlainHttpTest does for
 * MKCOL — under Robolectric because the plain JVM android.jar stubs XmlPullParserFactory, which
 * the listing parser needs. See the test for the cases.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class WebDavHrefDecodeRobolectricTest {

    /**
     * PROPFIND hrefs are path-encoded, not form-encoded: '+' is a literal plus in a file name,
     * %20 is the space, %25 a literal percent, and %C3%A9 the two UTF-8 bytes of é. Decoding
     * with URLDecoder (form decoding) turned `a+b.txt` into `a b.txt`, so the listing showed —
     * and rename/delete/open acted on — the wrong name. The collection's own entry is filtered.
     * Decoding is per segment: `%2F` stays inside its segment's name (`a%2Fb.txt` beside a
     * plain `b.txt`), and a segment that is not valid UTF-8 (a Latin-1 href) keeps its raw
     * encoded form instead of replacement characters.
     */
    @Test
    fun `propfind hrefs decode percent escapes only and keep plus literal`() {
        fun response(href: String, collection: Boolean, size: Int): String =
            "<D:response><D:href>$href</D:href><D:propstat><D:prop>" +
                (if (collection) "<D:resourcetype><D:collection/></D:resourcetype>" else "<D:resourcetype/>") +
                "<D:getcontentlength>$size</D:getcontentlength></D:prop>" +
                "<D:propstat><D:status>HTTP/1.1 200 OK</D:status></D:propstat></D:propstat></D:response>"

        val xml = "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n" +
            "<D:multistatus xmlns:D=\"DAV:\">" +
            response("/dav/", collection = true, size = 0) +
            response("/dav/a+b.txt", collection = false, size = 1) +
            response("/dav/a%20b.txt", collection = false, size = 2) +
            response("/dav/100%25.txt", collection = false, size = 3) +
            response("http://127.0.0.1/dav/caf%C3%A9", collection = false, size = 4) +
            // %2F inside one segment is data, not a separator: whole-path decoding used to
            // turn this entry into the nested path a/b.txt. Decoded per segment it is one
            // entry named "a/b.txt", distinct from the plain b.txt beside it.
            response("/dav/a%2Fb.txt", collection = false, size = 5) +
            response("/dav/b.txt", collection = false, size = 6) +
            // A Latin-1 href byte (0xE9 alone): strict UTF-8 refuses it, so the raw encoded
            // segment is kept instead of U+FFFD replacement characters.
            response("/dav/caf%E9.txt", collection = false, size = 7) +
            "</D:multistatus>"
        val xmlBytes = xml.toByteArray(Charsets.UTF_8)

        ServerSocket(0).use { server ->
            val responder = thread {
                server.accept().use { socket ->
                    val input = socket.getInputStream()
                    val reader = input.bufferedReader()
                    var contentLength = 0
                    while (true) {
                        val line = reader.readLine() ?: break
                        if (line.isEmpty()) break
                        if (line.startsWith("Content-Length:", ignoreCase = true)) {
                            contentLength = line.substringAfter(':').trim().toIntOrNull() ?: 0
                        }
                    }
                    // Consume the PROPFIND body before answering, or the close can RST the reply.
                    val body = CharArray(contentLength)
                    var read = 0
                    while (read < contentLength) {
                        val chunk = reader.read(body, read, contentLength - read)
                        if (chunk < 0) break
                        read += chunk
                    }
                    val head = "HTTP/1.1 207 Multi-Status\r\nContent-Type: application/xml; charset=utf-8\r\n" +
                        "Content-Length: ${xmlBytes.size}\r\nConnection: close\r\n\r\n"
                    socket.getOutputStream().write(head.toByteArray(Charsets.UTF_8) + xmlBytes)
                    socket.getOutputStream().flush()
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
            val names = runBlocking { client.list("/dav") }.map { it.name }
            responder.join(5_000)

            assertEquals(listOf("a+b.txt", "a b.txt", "100%.txt", "café", "a/b.txt", "b.txt", "caf%E9.txt"), names)
        }
    }

    /**
     * U2-4: listing an encoded-name folder (`/Photos%202024`) must filter the collection's own
     * entry, whose href path decodes to `Photos 2024` — comparing the decoded entry path
     * against the still-encoded request path kept the folder listed as its own child. A real
     * child that merely shares the folder's name is NOT the self entry and stays listed.
     */
    @Test
    fun `listing an encoded folder filters its own entry but keeps a same-named child`() {
        fun response(href: String, collection: Boolean, size: Int): String =
            "<D:response><D:href>$href</D:href><D:propstat><D:prop>" +
                (if (collection) "<D:resourcetype><D:collection/></D:resourcetype>" else "<D:resourcetype/>") +
                "<D:getcontentlength>$size</D:getcontentlength></D:prop>" +
                "<D:propstat><D:status>HTTP/1.1 200 OK</D:status></D:propstat></D:propstat></D:response>"

        val xml = "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n" +
            "<D:multistatus xmlns:D=\"DAV:\">" +
            response("/Photos%202024/", collection = true, size = 0) +
            response("/Photos%202024/pic%20one.jpg", collection = false, size = 1) +
            response("/Photos%202024/Photos%202024/", collection = true, size = 0) +
            "</D:multistatus>"
        val xmlBytes = xml.toByteArray(Charsets.UTF_8)
        val requestLines = mutableListOf<String>()

        ServerSocket(0).use { server ->
            val responder = thread {
                server.accept().use { socket ->
                    val reader = socket.getInputStream().bufferedReader()
                    var contentLength = 0
                    var requestLine = ""
                    while (true) {
                        val line = reader.readLine() ?: break
                        if (line.isEmpty()) break
                        if (requestLine.isEmpty()) requestLine = line
                        if (line.startsWith("Content-Length:", ignoreCase = true)) {
                            contentLength = line.substringAfter(':').trim().toIntOrNull() ?: 0
                        }
                    }
                    synchronized(requestLines) { requestLines += requestLine }
                    val body = CharArray(contentLength)
                    var read = 0
                    while (read < contentLength) {
                        val chunk = reader.read(body, read, contentLength - read)
                        if (chunk < 0) break
                        read += chunk
                    }
                    val head = "HTTP/1.1 207 Multi-Status\r\nContent-Type: application/xml; charset=utf-8\r\n" +
                        "Content-Length: ${xmlBytes.size}\r\nConnection: close\r\n\r\n"
                    socket.getOutputStream().write(head.toByteArray(Charsets.UTF_8) + xmlBytes)
                    socket.getOutputStream().flush()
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
            val names = runBlocking { client.list("/Photos%202024") }.map { it.name }
            responder.join(5_000)

            assertEquals(listOf("pic one.jpg", "Photos 2024"), names)
            assertEquals(listOf("PROPFIND /Photos%202024/ HTTP/1.1"), synchronized(requestLines) { requestLines.toList() })
        }
    }

    /**
     * The round trip: a flat entry whose wire segment is `a%2Fb.txt` lists with decoded name
     * `a/b.txt` but carries the encoded segment, and an operation built from that segment
     * (the share browser's path form) reaches the server as the flat object — while the
     * nested path a/b.txt stays a different, nested object. Rebuilding from the decoded
     * display name used to delete/open the nested file instead.
     */
    @Test
    fun `operations on a percent-encoded flat entry target the flat object`() {
        fun response(href: String, collection: Boolean, size: Int): String =
            "<D:response><D:href>$href</D:href><D:propstat><D:prop>" +
                (if (collection) "<D:resourcetype><D:collection/></D:resourcetype>" else "<D:resourcetype/>") +
                "<D:getcontentlength>$size</D:getcontentlength></D:prop>" +
                "<D:propstat><D:status>HTTP/1.1 200 OK</D:status></D:propstat></D:propstat></D:response>"

        val xml = "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n" +
            "<D:multistatus xmlns:D=\"DAV:\">" +
            response("/dav/", collection = true, size = 0) +
            response("/dav/a%2Fb.txt", collection = false, size = 5) +
            response("/dav/a/", collection = true, size = 0) +
            "</D:multistatus>"
        val xmlBytes = xml.toByteArray(Charsets.UTF_8)
        val requestLines = mutableListOf<String>()

        ServerSocket(0).use { server ->
            val responder = thread {
                repeat(3) {
                    runCatching {
                        server.accept().use { socket ->
                            val reader = socket.getInputStream().bufferedReader()
                            var contentLength = 0
                            var requestLine = ""
                            while (true) {
                                val line = reader.readLine() ?: break
                                if (line.isEmpty()) break
                                if (requestLine.isEmpty()) requestLine = line
                                if (line.startsWith("Content-Length:", ignoreCase = true)) {
                                    contentLength = line.substringAfter(':').trim().toIntOrNull() ?: 0
                                }
                            }
                            synchronized(requestLines) { requestLines += requestLine }
                            val body = CharArray(contentLength)
                            var read = 0
                            while (read < contentLength) {
                                val chunk = reader.read(body, read, contentLength - read)
                                if (chunk < 0) break
                                read += chunk
                            }
                            val reply = if (requestLine.startsWith("PROPFIND")) {
                                ("HTTP/1.1 207 Multi-Status\r\nContent-Type: application/xml; charset=utf-8\r\n" +
                                    "Content-Length: ${xmlBytes.size}\r\nConnection: close\r\n\r\n").toByteArray(Charsets.UTF_8) + xmlBytes
                            } else {
                                "HTTP/1.1 204 No Content\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray(Charsets.UTF_8)
                            }
                            socket.getOutputStream().write(reply)
                            socket.getOutputStream().flush()
                        }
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
            val flat = runBlocking { client.list("/dav") }.first { it.name == "a/b.txt" }
            assertEquals("a%2Fb.txt", flat.encodedName)

            // Delete via the encoded segment (the share browser's operation path): the flat object.
            runBlocking { client.delete("/dav/${flat.encodedName}", false) }
            // The nested path is a different object and stays distinct on the wire.
            runBlocking { client.delete("/dav/a/b.txt", false) }
            responder.join(5_000)

            assertEquals(
                listOf(
                    "PROPFIND /dav/ HTTP/1.1",
                    "DELETE /dav/a%2Fb.txt HTTP/1.1",
                    "DELETE /dav/a/b.txt HTTP/1.1",
                ),
                requestLines,
            )
        }
    }

    /**
     * Round-2 N9: a listing overall deadline. A server trickling one byte every 100 ms resets
     * OkHttp's 30 s READ timeout on every chunk, so without the call-level watchdog the listing
     * would hang for the whole promised body; with an 800 ms deadline seam it must fail fast.
     */
    @Test
    fun `a trickling propfind body is abandoned at the listing deadline`() {
        ServerSocket(0).use { server ->
            val responder = thread(isDaemon = true) {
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
                        val head = "HTTP/1.1 207 Multi-Status\r\nContent-Type: application/xml\r\n" +
                            "Content-Length: 1000000\r\nConnection: close\r\n\r\n"
                        val out = socket.getOutputStream()
                        out.write(head.toByteArray(Charsets.UTF_8))
                        out.flush()
                        // Trickle forever (until the client goes away): a byte every 100 ms.
                        while (true) {
                            out.write('x'.code)
                            out.flush()
                            Thread.sleep(100)
                        }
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
                listingTimeoutMs = 800L,
            )
            val started = System.nanoTime()
            val failure = runCatching { runBlocking { client.list("/dav") } }.exceptionOrNull()
            val elapsedMs = (System.nanoTime() - started) / 1_000_000
            assertTrue("listing failed: $failure", failure != null)
            assertTrue("failed at the deadline, not the trickle (${elapsedMs}ms)", elapsedMs in 500..6_000)
            responder.join(2_000)
        }
    }

    /**
     * Round-3 N27 + N30 at the wire: a plain name whose literal `%20` was escaped by the
     * operation-path builders (`discount%2520sale.txt`) hits the literal object, a listing
     * entry's encoded segment (`a%2Fb.txt`) hits the flat object, nested a/b stays nested —
     * and cancelling the listing coroutine abandons the blocked execute at once instead of
     * waiting out the 60 s watchdog.
     */
    @Test
    fun `plain percent names hit the literal object and cancellation abandons a listing`() {
        val requestLines = mutableListOf<String>()
        ServerSocket(0).use { server ->
            val responder = thread(isDaemon = true) {
                // Three quick management calls, then one trickling PROPFIND.
                repeat(3) {
                    runCatching {
                        server.accept().use { socket ->
                            val reader = socket.getInputStream().bufferedReader()
                            var contentLength = 0
                            var requestLine = ""
                            while (true) {
                                val line = reader.readLine() ?: break
                                if (line.isEmpty()) break
                                if (requestLine.isEmpty()) requestLine = line
                                if (line.startsWith("Content-Length:", ignoreCase = true)) {
                                    contentLength = line.substringAfter(':').trim().toIntOrNull() ?: 0
                                }
                            }
                            synchronized(requestLines) { requestLines += requestLine }
                            val body = CharArray(contentLength)
                            var read = 0
                            while (read < contentLength) {
                                val chunk = reader.read(body, read, contentLength - read)
                                if (chunk < 0) break
                                read += chunk
                            }
                            socket.getOutputStream().write(
                                "HTTP/1.1 204 No Content\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                                    .toByteArray(Charsets.UTF_8),
                            )
                            socket.getOutputStream().flush()
                        }
                    }
                }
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
                        val out = socket.getOutputStream()
                        out.write(
                            ("HTTP/1.1 207 Multi-Status\r\nContent-Type: application/xml\r\n" +
                                "Content-Length: 1000000\r\nConnection: close\r\n\r\n").toByteArray(Charsets.UTF_8),
                        )
                        out.flush()
                        while (true) {
                            out.write('x'.code)
                            out.flush()
                            Thread.sleep(100)
                        }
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
            runBlocking {
                // Plain provenance: builders escaped the literal % -> wire keeps %2520.
                client.mkdir("/dav/discount%2520sale.txt")
                // Listing provenance: encoded segment rides as-is -> the flat object.
                client.delete("/dav/a%2Fb.txt", false)
                // Nested plain path stays nested.
                client.delete("/dav/a/b.txt", false)
                // Cancellation: abandon a trickling listing long before the 60 s watchdog.
                // The listing runs on its own threaded scope (not a child of this runBlocking):
                // cancelling it must cancel the blocked OkHttp call via the client's
                // invokeOnCancellation hook, and the join below is bounded in real time.
                val listingScope = kotlinx.coroutines.CoroutineScope(
                    kotlinx.coroutines.Dispatchers.IO + kotlinx.coroutines.Job(),
                )
                val job = listingScope.launch { runCatching { client.list("/dav") } }
                Thread.sleep(500)
                val cancelStart = System.nanoTime()
                job.cancel()
                val joined = kotlinx.coroutines.withTimeoutOrNull(4_000) { job.join() }
                val abandonMs = (System.nanoTime() - cancelStart) / 1_000_000
                listingScope.cancel()
                assertTrue(
                    "listing abandoned promptly (${abandonMs}ms, joined=$joined)",
                    joined != null && abandonMs < 4_000,
                )
            }
            responder.join(4_000)
            assertEquals(
                listOf(
                    "MKCOL /dav/discount%2520sale.txt/ HTTP/1.1",
                    "DELETE /dav/a%2Fb.txt HTTP/1.1",
                    "DELETE /dav/a/b.txt HTTP/1.1",
                ),
                synchronized(requestLines) { requestLines.toList() },
            )
        }
    }
}

class WebDavDecodeTest {
    @Test
    fun `segments decode percent escapes once without form decoding`() {
        val cases = listOf(
            "" to "",
            "plain.txt" to "plain.txt",
            "a%20b.txt" to "a b.txt",
            "a%2Fb.txt" to "a/b.txt",
            "a+b.txt" to "a+b.txt",
            "100%25.txt" to "100%.txt",
            "caf%C3%A9" to "café",
            "double%2520encoded" to "double%20encoded",
            "bad%2G.txt" to "bad%2G.txt",
            "bad%+1.txt" to "bad%+1.txt",
            "bad%-1.txt" to "bad%-1.txt",
            "truncated%" to "truncated%",
            "truncated%2" to "truncated%2",
            "caf%E9" to "caf%E9",
        )

        for ((encoded, expected) in cases) {
            assertEquals("segment <$encoded>", expected, decodeWebDavSegment(encoded))
        }
    }

    @Test
    fun `display paths decode each segment and preserve separators`() {
        val cases = listOf(
            "" to "",
            "/" to "/",
            "/dav/a%20b.txt" to "/dav/a b.txt",
            "/dav/a%2Fb.txt" to "/dav/a/b.txt",
            "/dav/a+b/caf%C3%A9" to "/dav/a+b/café",
            "/dav/caf%C3%A9/caf%E9" to "/dav/café/caf%E9",
            "/dav/double%2520encoded" to "/dav/double%20encoded",
            "/dav/bad%2G/truncated%2" to "/dav/bad%2G/truncated%2",
            "//a%20b//" to "//a b//",
        )

        for ((encoded, expected) in cases) {
            assertEquals("path <$encoded>", expected, decodeWebDavPathForDisplay(encoded))
        }
    }
}
