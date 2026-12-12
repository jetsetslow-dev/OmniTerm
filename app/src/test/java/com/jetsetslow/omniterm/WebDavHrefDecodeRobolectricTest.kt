package com.jetsetslow.omniterm

import com.jetsetslow.omniterm.data.shares.WebDavFsClient
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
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
}
