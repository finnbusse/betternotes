package de.finnbusse.betternotes.feature.settings.backup

import android.util.Xml
import de.finnbusse.betternotes.core.Count
import de.finnbusse.betternotes.core.Meter
import okhttp3.Credentials
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.BufferedSink
import okio.source
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException

/** What went wrong talking to a WebDAV server, in terms the settings can explain. */
enum class WebDavFailure {
    /** The address is not `https://` (passwords never travel unencrypted). */
    INSECURE,

    /** The address is not a valid URL. */
    BAD_ADDRESS,

    /** The host name does not resolve. */
    HOST_NOT_FOUND,

    /** No connection, timeout, connection dropped. */
    NETWORK,

    /** The server's certificate is not trusted (or the TLS handshake failed). */
    CERTIFICATE,

    /** 401: user name or password wrong. */
    UNAUTHORIZED,

    /** 403: no permission. */
    FORBIDDEN,

    /** 404 (or 409 for a missing parent). */
    NOT_FOUND,

    /** 423: the resource is locked. */
    LOCKED,

    /** 507: storage quota exceeded. */
    QUOTA,

    /** The server does not speak WebDAV at that address (no multistatus answer to PROPFIND). */
    NOT_WEBDAV,

    /** A redirect to another host, which is never followed (credentials would go along). */
    REDIRECT,

    /** Any other unexpected answer. */
    SERVER,
}

/** What was to be uploaded cannot be read; the server is not to blame. */
class UnreadableException(cause: IOException? = null) : IOException("cannot be read", cause)

/** A failed WebDAV request. Never carries credentials in its message. */
class WebDavException(val failure: WebDavFailure, val status: Int = 0) : IOException("WebDAV ${failure.name}${if (status > 0) " ($status)" else ""}")

/** One entry of a PROPFIND answer. [name] is the decoded last path segment. */
data class DavEntry(
    val name: String,
    val isCollection: Boolean,
    /** Size of a file in bytes; -1 when the server does not tell. */
    val size: Long,
    val lastModified: Long?,
    val etag: String?,
)

/**
 * A small WebDAV client: PROPFIND (depth 0/1), MKCOL (recursive), streamed PUT and GET, MOVE and
 * DELETE. Paths are lists of plain segments below [baseUrl]; each segment is percent-encoded.
 *
 * Only `https://` is accepted, credentials are sent preemptively (Basic), redirects are followed
 * only within the same host and scheme, and the platform's certificate checks are never relaxed.
 */
class WebDavClient(
    baseUrl: String,
    user: String,
    password: String,
    client: OkHttpClient = defaultHttpClient,
) {
    val base: HttpUrl = parseBase(baseUrl)
    private val authorization = Credentials.basic(user, password, Charsets.UTF_8)
    private val http = client.newBuilder().followRedirects(false).followSslRedirects(false).build()

    /** Absolute URL of [path] below the base. A trailing slash marks a collection. */
    fun url(path: List<String>, collection: Boolean = false): HttpUrl {
        val builder = base.newBuilder()
        // The base ends with "/" (an empty last segment) – drop it before adding ours.
        if (base.pathSegments.lastOrNull() == "") builder.removePathSegment(base.pathSegments.size - 1)
        path.forEach { builder.addPathSegment(it) }
        if (collection || path.isEmpty()) builder.addPathSegment("")
        return builder.build()
    }

    /** Properties of [path] itself; null when it does not exist. */
    fun stat(path: List<String>): DavEntry? = try {
        propfind(path, depth = 0).firstOrNull()
    } catch (e: WebDavException) {
        if (e.failure == WebDavFailure.NOT_FOUND) null else throw e
    }

    /** Children of the collection [path] (without the collection itself); null when it does not exist. */
    fun list(path: List<String>): List<DavEntry>? = try {
        propfind(path, depth = 1, collection = true).drop(1)
    } catch (e: WebDavException) {
        if (e.failure == WebDavFailure.NOT_FOUND) null else throw e
    }

    /** PROPFIND; the first entry describes [path] itself. */
    fun propfind(path: List<String>, depth: Int, collection: Boolean = depth > 0): List<DavEntry> {
        val body = PROPFIND_BODY.toRequestBody(XML)
        execute("PROPFIND", url(path, collection), body, mapOf("Depth" to depth.toString())) { response ->
            if (response.code != 207) throw WebDavException(WebDavFailure.NOT_WEBDAV, response.code)
            val stream = response.body.byteStream()
            val entries = try {
                parseMultistatus(stream)
            } catch (e: Exception) {
                throw WebDavException(WebDavFailure.NOT_WEBDAV, response.code)
            }
            if (entries.isEmpty()) throw WebDavException(WebDavFailure.NOT_WEBDAV, response.code)
            return entries
        }
    }

    /** Creates the collection [path] and every missing parent. Existing collections are fine. */
    fun mkcolRecursive(path: List<String>) {
        for (i in 1..path.size) {
            val prefix = path.subList(0, i)
            execute("MKCOL", url(prefix, collection = true), null, emptyMap(), accept = { it in 200..299 || it == 405 }) { }
        }
    }

    /** Uploads [file] to [path] (streamed, with its length). */
    fun put(path: List<String>, file: File, onProgress: (Long) -> Unit = {}) = put(path, file.length(), file::inputStream, onProgress)

    /**
     * Uploads the [size] bytes that [open] gives to [path]; it may be opened more than once. Throws
     * [UnreadableException] when it gives something else, or nothing.
     */
    fun put(path: List<String>, size: Long, open: () -> InputStream, onProgress: (Long) -> Unit = {}) {
        val body = object : RequestBody() {
            override fun contentType() = OCTET
            override fun contentLength() = size
            override fun writeTo(sink: BufferedSink) {
                readable(open).use { input ->
                    val source = input.source()
                    var total = 0L
                    while (true) {
                        val read = readable { source.read(sink.buffer, 64 * 1024) }
                        if (read < 0) break
                        total += read
                        if (total > size) throw UnreadableException()
                        sink.emitCompleteSegments()
                        onProgress(total)
                    }
                    if (total < size) throw UnreadableException()
                }
            }
        }
        execute("PUT", url(path), body, emptyMap()) { }
    }

    private inline fun <T> readable(read: () -> T): T = try {
        read()
    } catch (e: IOException) {
        throw UnreadableException(e)
    }

    /** Uploads a small in-memory document. */
    fun put(path: List<String>, bytes: ByteArray) {
        execute("PUT", url(path), bytes.toRequestBody(OCTET), emptyMap()) { }
    }

    /** Streams [path] into [target]; returns the number of bytes. */
    fun get(path: List<String>, target: File): Long =
        execute("GET", url(path), null, emptyMap()) { response ->
            target.outputStream().use { out -> response.body.byteStream().copyTo(out) }
        }

    /** Hands the content of [path] to [read] as a stream that need not be read to its end. */
    fun <T> stream(path: List<String>, read: (InputStream) -> T): T =
        execute("GET", url(path), null, emptyMap()) { response -> read(response.body.byteStream()) }

    /** Reads a small document; null when it does not exist. */
    fun getBytes(path: List<String>): ByteArray? = try {
        execute("GET", url(path), null, emptyMap()) { it.body.bytes() }
    } catch (e: WebDavException) {
        if (e.failure == WebDavFailure.NOT_FOUND) null else throw e
    }

    /** Renames [from] to [to] (same server), replacing [to] when [overwrite]. */
    fun move(from: List<String>, to: List<String>, overwrite: Boolean = true) {
        val headers = mapOf("Destination" to url(to).toString(), "Overwrite" to if (overwrite) "T" else "F")
        execute("MOVE", url(from), null, headers) { }
    }

    /** Deletes [path]; a missing resource counts as deleted. */
    fun delete(path: List<String>, collection: Boolean = false) {
        execute("DELETE", url(path, collection), null, emptyMap(), accept = { it in 200..299 || it == 404 }) { }
    }

    /** The server's clock (the Date header of its last answer), or null when it sent none. */
    @Volatile
    var serverTime: Long? = null
        private set

    private inline fun <T> execute(
        method: String,
        url: HttpUrl,
        body: RequestBody?,
        headers: Map<String, String>,
        accept: (Int) -> Boolean = { it in 200..299 },
        onSuccess: (Response) -> T,
    ): T {
        var target = url
        repeat(MAX_REDIRECTS + 1) {
            val request = Request.Builder().url(target).method(method, body).header("Authorization", authorization).apply {
                headers.forEach { (name, value) -> header(name, value) }
            }.build()
            Meter.sink?.let {
                it.add(Count.REQUEST)
                it.add(Count.SENT_BYTES, body?.contentLength() ?: 0)
            }
            val response = try {
                http.newCall(request).execute()
            } catch (e: UnknownHostException) {
                throw WebDavException(WebDavFailure.HOST_NOT_FOUND)
            } catch (e: SSLException) {
                throw WebDavException(WebDavFailure.CERTIFICATE)
            } catch (e: UnreadableException) {
                throw e
            } catch (e: WebDavException) {
                throw e
            } catch (e: IOException) {
                throw WebDavException(WebDavFailure.NETWORK)
            }
            response.use {
                val code = response.code
                response.header("Date")?.let(::parseHttpDate)?.let { serverTime = it }
                if (code in REDIRECTS) {
                    val location = response.header("Location")?.let { target.resolve(it) }
                    if (location == null || location.host != base.host || location.scheme != "https" || location.port != base.port) {
                        throw WebDavException(WebDavFailure.REDIRECT, code)
                    }
                    target = location
                    return@repeat
                }
                if (!accept(code)) throw WebDavException(failureFor(code), code)
                return try {
                    onSuccess(response)
                } catch (e: WebDavException) {
                    throw e
                } catch (e: IOException) {
                    throw WebDavException(WebDavFailure.NETWORK)
                }
            }
        }
        throw WebDavException(WebDavFailure.REDIRECT)
    }

    companion object {
        private const val MAX_REDIRECTS = 5
        private val REDIRECTS = setOf(301, 302, 303, 307, 308)
        private val XML = "application/xml; charset=utf-8".toMediaType()
        private val OCTET = "application/octet-stream".toMediaType()
        private const val PROPFIND_BODY = """<?xml version="1.0" encoding="utf-8"?>
<d:propfind xmlns:d="DAV:"><d:prop><d:resourcetype/><d:getcontentlength/><d:getlastmodified/><d:getetag/></d:prop></d:propfind>"""

        /** Shared connection pool; timeouts suit slow school servers. */
        val defaultHttpClient: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .connectTimeout(20, TimeUnit.SECONDS)
                .readTimeout(60, TimeUnit.SECONDS)
                .writeTimeout(60, TimeUnit.SECONDS)
                .callTimeout(0, TimeUnit.SECONDS)
                .build()
        }

        fun failureFor(code: Int): WebDavFailure = when (code) {
            401 -> WebDavFailure.UNAUTHORIZED
            403 -> WebDavFailure.FORBIDDEN
            404, 409, 410 -> WebDavFailure.NOT_FOUND
            423 -> WebDavFailure.LOCKED
            507 -> WebDavFailure.QUOTA
            405, 501 -> WebDavFailure.NOT_WEBDAV
            else -> WebDavFailure.SERVER
        }

        /** Validates [address]: https only, ends with "/". */
        fun parseBase(address: String): HttpUrl {
            val trimmed = address.trim()
            if (trimmed.startsWith("http://", ignoreCase = true)) throw WebDavException(WebDavFailure.INSECURE)
            val url = trimmed.toHttpUrlOrNull() ?: throw WebDavException(WebDavFailure.BAD_ADDRESS)
            if (url.scheme != "https") throw WebDavException(WebDavFailure.INSECURE)
            return if (url.encodedPath.endsWith("/")) url else url.newBuilder().addPathSegment("").build()
        }

        /** Parses a `DAV:multistatus` document. */
        internal fun parseMultistatus(input: InputStream): List<DavEntry> {
            val parser = Xml.newPullParser()
            parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
            parser.setInput(input, null)
            val entries = ArrayList<DavEntry>()
            var href: String? = null
            var collection = false
            var size = -1L
            var modified: Long? = null
            var etag: String? = null
            var okStatus = true
            var inPropstat = false
            var event = parser.eventType
            while (event != XmlPullParser.END_DOCUMENT) {
                if (event == XmlPullParser.START_TAG && parser.namespace == "DAV:") {
                    when (parser.name) {
                        "response" -> {
                            href = null; collection = false; size = -1L; modified = null; etag = null
                        }
                        "propstat" -> {
                            inPropstat = true; okStatus = true
                        }
                        "href" -> if (!inPropstat) href = parser.nextText().trim()
                        "collection" -> if (okStatus) collection = true
                        "getcontentlength" -> parser.nextText().trim().toLongOrNull()?.let { size = it }
                        "getlastmodified" -> modified = parseHttpDate(parser.nextText().trim())
                        "getetag" -> etag = parser.nextText().trim().takeIf { it.isNotEmpty() }
                        "status" -> if (inPropstat) okStatus = parser.nextText().contains(" 200")
                    }
                } else if (event == XmlPullParser.END_TAG && parser.namespace == "DAV:") {
                    when (parser.name) {
                        "propstat" -> inPropstat = false
                        "response" -> href?.let { raw ->
                            val path = raw.toHttpUrlOrNull()?.pathSegments ?: raw.substringBefore('?').split('/').map(::percentDecode)
                            val name = path.lastOrNull { it.isNotEmpty() }.orEmpty()
                            entries += DavEntry(name, collection, size, modified, etag)
                        }
                    }
                }
                event = parser.next()
            }
            return entries
        }

        private fun percentDecode(segment: String): String =
            runCatching { java.net.URLDecoder.decode(segment.replace("+", "%2B"), "UTF-8") }.getOrDefault(segment)

        private fun parseHttpDate(text: String): Long? = runCatching {
            java.time.ZonedDateTime.parse(text, java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli()
        }.getOrNull()
    }
}
