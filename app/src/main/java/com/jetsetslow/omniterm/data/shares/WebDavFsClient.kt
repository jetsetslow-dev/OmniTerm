package com.jetsetslow.omniterm.data.shares

import com.jetsetslow.omniterm.data.SftpFile
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.StringReader
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Credentials
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.BufferedSink
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory

/**
 * WebDAV client over the app's existing OkHttp stack: PROPFIND (Depth: 1) for listings, GET/PUT
 * for transfers, MKCOL/DELETE/MOVE for management. Auth is preemptive Basic (the common case for
 * NAS/webdav servers); anonymous shares send no Authorization header. Paths are absolute from the
 * server root — the share's configured path is just the starting directory.
 *
 * [route] is the way to the share now ([ShareRoute.now]): through its tunnel, every request goes
 * through it and the phone looks no name up ([ShareTunnelSockets.http]).
 */
class WebDavFsClient(
    host: String,
    port: Int,
    https: Boolean,
    private val username: String,
    private val password: String,
    private val anonymous: Boolean,
    route: ShareRoute = ShareRoute.DIRECT,
    /** Overall listing deadline: a server trickling one byte at a time resets the 30 s read
     * timeout on every chunk, so the call itself is cancelled when this passes. */
    private val listingTimeoutMs: Long = LISTING_TIMEOUT_MS,
) : RemoteFsClient {

    /** Paths here carry encoded listing segments (see [urlFor]); display names are decoded. */
    override val pathSegmentsAreEncoded: Boolean = true

    // Plain HTTP is the user's explicit choice per share (the share form warns that the password
    // then travels in clear text); it is never inferred from the port.
    private val base: HttpUrl = HttpUrl.Builder()
        .scheme(if (https) "https" else "http")
        .host(host)
        .port(if (port > 0) port else if (https) 443 else 80)
        .build()

    private val http = ShareTunnelSockets.http(
        OkHttpClient.Builder()
            .connectTimeout(route.connectTimeoutMs.toLong(), TimeUnit.MILLISECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS),
        host,
        route,
    ).build()

    /**
     * Provenance contract for [path] segments (the sniff below is only sound under it): paths
     * reaching this client are OPERATION paths built by the ViewModel, where a segment that
     * came from a listing rides in its encoded form (a flat entry's encodedName, e.g.
     * `a%2Fb.txt`) and a segment from any plain source — a typed or device-picked name — has
     * its literal `%` escaped to `%25` by the builder before joining. Under that contract a
     * segment carrying a %XX escape IS an encoded segment and must be added encoded (wire
     * stays `a%2Fb.txt`); a plain segment is added decoded (OkHttp encodes it). Splitting
     * the decoded display path instead rebuilt a/b.txt as nested a/b.txt — the wrong object.
     * (Sniffing alone, without the builders' escaping, misread a plain `discount%20sale.txt`
     * as the encoded form of `discount sale.txt`.)
     */
    private fun urlFor(path: String, trailingSlash: Boolean = false): HttpUrl {
        val builder = base.newBuilder()
        path.split('/').filter { it.isNotEmpty() }.forEach { segment ->
            if (PERCENT_ESCAPE.containsMatchIn(segment)) {
                builder.addEncodedPathSegment(segment)
            } else {
                builder.addPathSegment(segment)
            }
        }
        if (trailingSlash) builder.addPathSegment("")
        return builder.build()
    }

    private fun request(url: HttpUrl): Request.Builder {
        val b = Request.Builder().url(url)
        if (!anonymous && username.isNotBlank()) b.header("Authorization", Credentials.basic(username, password))
        return b
    }

    private fun Response.failIfNotOk(action: String) {
        if (!isSuccessful) {
            close()
            throw IOException("WebDAV $action failed: HTTP $code ${message.ifBlank { "" }}".trim())
        }
    }

    override suspend fun home(): String = "/"

    override suspend fun list(path: String): List<SftpFile> = withContext(Dispatchers.IO) {
        val body = """
            <?xml version="1.0" encoding="utf-8"?>
            <d:propfind xmlns:d="DAV:">
              <d:prop><d:resourcetype/><d:getcontentlength/><d:getlastmodified/></d:prop>
            </d:propfind>
        """.trimIndent().toRequestBody("application/xml; charset=utf-8".toMediaType())
        val req = request(urlFor(path, trailingSlash = true))
            .method("PROPFIND", body)
            .header("Depth", "1")
            .build()
        val call = http.newCall(req)
        // Overall deadline watchdog: the per-read timeout restarts on every trickled chunk, so
        // only cancelling the call bounds the whole listing (~60 s in production).
        kotlinx.coroutines.coroutineScope {
            // Navigation-away (the browsing job is cancelled) must abandon the blocking execute
            // at once, not only at the 60 s watchdog: cancelling the call unblocks it.
            // Cancel-request hook: a child parked in awaitCancellation is cancelled the moment
            // this scope is cancelled (children cancel promptly even while execute() below is
            // blocked in a socket read), and its finally cancels the call to unblock that read.
            // (A Job completion handler would only fire after the blocked coroutine unwound —
            // i.e. never, which is exactly the deadlock this replaces.)
            val canceller = launch {
                try {
                    kotlinx.coroutines.awaitCancellation()
                } finally {
                    call.cancel()
                }
            }
            val watchdog = launch {
                kotlinx.coroutines.delay(listingTimeoutMs)
                call.cancel()
            }
            try {
                call.execute().use { resp ->
                    resp.failIfNotOk("list")
                    val respBody = resp.body ?: throw IOException("WebDAV list returned an empty body.")
                    // A listing is names and sizes, not content: cap it so a hostile or broken server
                    // cannot OOM the phone with an unbounded multistatus body.
                    if (respBody.contentLength() > MAX_PROPFIND_BYTES) {
                        throw IOException(
                            "WebDAV list response is too large (${respBody.contentLength()} bytes, over the ${MAX_PROPFIND_BYTES}-byte limit).",
                        )
                    }
                    val xml = String(readCappedBytes(respBody.byteStream(), MAX_PROPFIND_BYTES), Charsets.UTF_8)
                    val self = decodeWebDavPathForDisplay(path).trim('/')
                    parseMultistatus(xml)
                        .filter { it.path.trim('/') != self && it.name.isNotBlank() }
                        .map { e ->
                            SftpFile(
                                name = e.name,
                                isDirectory = e.isDirectory,
                                size = if (e.isDirectory) 0L else e.size,
                                modDate = formatFsDate(e.modifiedMillis),
                                modTimeSeconds = e.modifiedMillis / 1000,
                                encodedName = e.encodedName,
                            )
                        }
                }
            } finally {
                watchdog.cancel()
                canceller.cancel()
            }
        }
    }

    override suspend fun mkdir(path: String) = withContext(Dispatchers.IO) {
        val req = request(urlFor(path, trailingSlash = true)).method("MKCOL", null).build()
        http.newCall(req).execute().use { it.failIfNotOk("mkdir") }
    }

    override suspend fun rename(oldPath: String, newPath: String, isDirectory: Boolean) = withContext(Dispatchers.IO) {
        // Apache and several NAS implementations redirect a collection URL that omits its trailing
        // slash. OkHttp may follow that redirect as a successful GET, making a no-op MOVE look like
        // a completed rename. Emit canonical collection URLs on both sides instead.
        val req = request(urlFor(oldPath, trailingSlash = isDirectory))
            .method("MOVE", null)
            .header("Destination", urlFor(newPath, trailingSlash = isDirectory).toString())
            .header("Overwrite", "T")
            .build()
        http.newCall(req).execute().use { it.failIfNotOk("rename") }
    }

    // RFC 4918 §9.6: DELETE on a collection deletes the collection and every member, so a
    // folder delete needs no client-side walk — unlike SMB/FTP/SFTP, whose rmdir refuses
    // non-empty directories. WebDAV has no symlink concept in this client: listings never
    // report isSymbolicLink, so nothing here can descend through a link.
    override suspend fun delete(path: String, isDirectory: Boolean) = withContext(Dispatchers.IO) {
        val req = request(urlFor(path, trailingSlash = isDirectory)).delete().build()
        http.newCall(req).execute().use { it.failIfNotOk("delete") }
    }

    override suspend fun downloadTo(path: String, output: OutputStream, onProgress: ((Long, Long) -> Unit)?): Long =
        withContext(Dispatchers.IO) {
            val req = request(urlFor(path)).get().build()
            http.newCall(req).execute().use { resp ->
                resp.failIfNotOk("download")
                val respBody = resp.body ?: throw IOException("WebDAV download returned an empty body.")
                val total = respBody.contentLength().coerceAtLeast(0L)
                respBody.byteStream().use { input -> copyWithProgress(input, output, total, onProgress) }
            }
        }

    override suspend fun uploadStream(path: String, input: InputStream, totalBytes: Long, onProgress: ((Long, Long) -> Unit)?) {
        withContext(Dispatchers.IO) {
            val reqBody = object : RequestBody() {
                override fun contentType() = "application/octet-stream".toMediaType()
                override fun contentLength() = if (totalBytes > 0) totalBytes else -1
                // The source stream can't be rewound, so OkHttp must never silently retry the PUT.
                override fun isOneShot() = true
                override fun writeTo(sink: BufferedSink) {
                    copyWithProgress(input, sink.outputStream(), totalBytes, onProgress)
                }
            }
            val req = request(urlFor(path)).put(reqBody).build()
            http.newCall(req).execute().use { it.failIfNotOk("upload") }
        }
    }

    override fun cancelActiveTransfers() {
        http.dispatcher.cancelAll()
    }

    // ── PROPFIND multistatus parsing ──

    private data class DavEntry(
        val path: String,
        val name: String,
        /** The last segment as it arrived on the wire (percent-encoded), for path rebuilding. */
        val encodedName: String?,
        val isDirectory: Boolean,
        val size: Long,
        val modifiedMillis: Long,
    )

    private fun parseMultistatus(xml: String): List<DavEntry> {
        val parser = XmlPullParserFactory.newInstance().apply { isNamespaceAware = true }.newPullParser()
        parser.setInput(StringReader(xml))
        val entries = mutableListOf<DavEntry>()
        var href = ""
        var isDir = false
        var size = 0L
        var modified = 0L
        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            val tag = parser.name?.lowercase(Locale.ROOT)
            when (event) {
                XmlPullParser.START_TAG -> when (tag) {
                    "response" -> { href = ""; isDir = false; size = 0L; modified = 0L }
                    "href" -> href = parser.nextText().trim()
                    "collection" -> isDir = true
                    "getcontentlength" -> size = parser.nextText().trim().toLongOrNull() ?: 0L
                    "getlastmodified" -> modified = parseHttpDate(parser.nextText().trim())
                }
                XmlPullParser.END_TAG -> if (tag == "response" && href.isNotBlank()) {
                    val segments = hrefSegments(href)
                    val path = "/" + segments.map { it.second }.joinToString("/")
                    // The name is the last *segment*, not the text after the last '/': a segment
                    // that contained %2F decodes to a '/' inside the name, and that slash must
                    // not make the entry look like a nested child of a folder. The raw segment
                    // rides along (encodedName) so operations rebuild the flat wire name.
                    entries.add(
                        DavEntry(
                            path,
                            segments.lastOrNull()?.second.orEmpty(),
                            segments.lastOrNull()?.first,
                            isDir,
                            size,
                            modified,
                        ),
                    )
                }
            }
            event = parser.next()
        }
        return entries
    }

    /**
     * The decoded segments of [href]'s path: hrefs may be absolute URLs or server-relative, and
     * are URL-encoded either way. Decoding is per segment, never over the whole path at once —
     * a `%2F` inside a segment is data (a '/' *in that name*), not a separator, so whole-path
     * decoding turned one flat entry `a%2Fb.txt` into the nested path `a/b.txt` and the listing
     * then showed (and acted on) the wrong name — indistinguishable from a real folder `a`
     * holding `b.txt`.
     */
    /** The href's segments as (raw wire segment, decoded segment) pairs. */
    private fun hrefSegments(href: String): List<Pair<String, String>> {
        val raw = if (href.startsWith("http://", true) || href.startsWith("https://", true)) {
            href.substringAfter("://").let { hostAndPath ->
                val slash = hostAndPath.indexOf('/')
                if (slash >= 0) hostAndPath.substring(slash) else "/"
            }
        } else href
        return raw.split('/').filter { it.isNotEmpty() }.map { segment -> segment to percentDecodeSegment(segment) }
    }

    /**
     * Percent-decode one path segment (%XX bytes, read as strict UTF-8) without form decoding:
     * in a segment '+' is a literal plus, not a space — `URLDecoder.decode` would turn a file
     * named `a+b.txt` into `a b.txt`, and the share would then open, rename and delete the wrong
     * name. An invalid %XX escape is kept literally. Bytes that are not valid UTF-8 (a Latin-1
     * href from a non-conforming server) fall back to the raw encoded segment instead of the
     * U+FFFD replacement characters a lossy decode would show and then act on.
     */
    private fun percentDecodeSegment(segment: String): String = decodeWebDavSegment(segment)

    private fun parseHttpDate(value: String): Long =
        runCatching {
            SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz", Locale.US).parse(value)?.time ?: 0L
        }.getOrDefault(0L)
}

/** A `%XX` escape inside one segment: the mark of an encoded (listing-derived) segment. */
private val PERCENT_ESCAPE = Regex("%[0-9a-fA-F]{2}")

/** Overall deadline of one WebDAV listing (see the watchdog in [WebDavFsClient.list]). */
internal const val LISTING_TIMEOUT_MS = 60_000L

/**
 * Percent-decode one WebDAV path segment without form decoding ('+' stays a plus), keeping an
 * invalid escape or non-UTF-8 bytes literally — the single decoder listing names are judged by.
 */
internal fun decodeWebDavSegment(segment: String): String {
    val bytes = ByteArrayOutputStream(segment.length)
    var i = 0
    while (i < segment.length) {
        val hex = if (segment[i] == '%' && i + 2 < segment.length) segment.substring(i + 1, i + 3) else null
        val escaped = hex?.takeIf { it.all { c -> c in "0123456789abcdefABCDEF" } }?.toIntOrNull(16)
        if (escaped != null) {
            bytes.write(escaped)
            i += 3
        } else {
            val codePoint = Character.codePointAt(segment, i)
            bytes.write(String(Character.toChars(codePoint)).toByteArray(Charsets.UTF_8))
            i += Character.charCount(codePoint)
        }
    }
    val decoder = Charsets.UTF_8.newDecoder()
        .onMalformedInput(CodingErrorAction.REPORT)
        .onUnmappableCharacter(CodingErrorAction.REPORT)
    return try {
        decoder.decode(ByteBuffer.wrap(bytes.toByteArray())).toString()
    } catch (e: CharacterCodingException) {
        segment
    }
}

/**
 * [path]'s display form: each segment percent-decoded for the eye, while the path itself (used
 * for navigation and operations) keeps its encoded segments — a flat `a%2Fb.txt` shows as
 * `a/b.txt` but still opens the flat object.
 */
internal fun decodeWebDavPathForDisplay(path: String): String =
    path.split('/').joinToString("/") { segment -> decodeWebDavSegment(segment) }

/** The most a PROPFIND multistatus body may occupy before the listing is refused as too large. */
internal const val MAX_PROPFIND_BYTES: Long = 8L * 1024 * 1024

/**
 * Reads [input] fully — the caller closes it — but refuses more than [maxBytes]: one byte past
 * the cap throws instead of buffering unboundedly. A body of exactly [maxBytes] is accepted.
 */
internal fun readCappedBytes(input: InputStream, maxBytes: Long): ByteArray {
    val out = ByteArrayOutputStream()
    val buffer = ByteArray(64 * 1024)
    var total = 0L
    while (true) {
        val read = input.read(buffer)
        if (read < 0) break
        total += read
        if (total > maxBytes) {
            throw IOException("WebDAV list response is too large (over the $maxBytes-byte limit).")
        }
        out.write(buffer, 0, read)
    }
    return out.toByteArray()
}
