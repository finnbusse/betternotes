package de.finnbusse.betternotes.feature.settings

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpsConfigurator
import com.sun.net.httpserver.HttpsServer
import de.finnbusse.betternotes.feature.settings.backup.SecretCipher
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.net.UnknownHostException
import java.util.Base64
import java.util.TreeMap
import java.util.TreeSet
import java.util.concurrent.TimeUnit

/**
 * An in-process WebDAV server over real HTTPS (JDK `HttpsServer`, a throwaway certificate the
 * test client trusts). Keeps files in memory, checks Basic auth, and can fail after a number of
 * requests, run out of quota, forbid writing or lock the folder.
 */
class FakeWebDav(private val user: String = "anna", var password: String = "S3cret!pw") : AutoCloseable {
    /** Decoded absolute paths ("/dav/a/b.zip") of files and collections. */
    val files = TreeMap<String, ByteArray>()
    val dirs = TreeSet(listOf("/", "/dav", "/webdav"))

    /** Every request as "METHOD /decoded/path". */
    val log = ArrayList<String>()

    /** Requests answered so far. */
    var requests = 0
        private set

    /** Requests after this many fail with 503 (a PUT leaves half its body behind). */
    var failAfter: Int? = null
    var quota: Long? = null
    var forbidWrites = false
    var locked = false

    /** Called with every request ("METHOD /decoded/path") before it is answered. */
    @Volatile
    var onRequest: ((String) -> Unit)? = null

    /** Added to the server's clock (its Date header): lets tests move server time forward. */
    var clockOffset = 0L

    /** Paths that answer PROPFIND with a plain web page (no WebDAV there). */
    val plainPages = HashSet<String>()

    private val certificate = HeldCertificate.Builder()
        .addSubjectAlternativeName("localhost")
        .addSubjectAlternativeName("webdav.localhost")
        .build()
    private val server: HttpsServer = HttpsServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0).apply {
        val certs = HandshakeCertificates.Builder().heldCertificate(certificate).build()
        httpsConfigurator = HttpsConfigurator(certs.sslContext())
        createContext("/") { exchange -> exchange.use { handle(it) } }
        start()
    }
    val port: Int get() = server.address.port
    val url: String get() = "https://localhost:$port/dav/"

    /** Hosts that do not resolve (to test "address not found"). */
    val unknownHosts = HashSet<String>()

    /** Trusts the test certificate, resolves *.localhost to the loopback address. */
    val client: OkHttpClient by lazy {
        val trust = HandshakeCertificates.Builder().addTrustedCertificate(certificate.certificate).build()
        OkHttpClient.Builder()
            .proxy(java.net.Proxy.NO_PROXY)
            .sslSocketFactory(trust.sslSocketFactory(), trust.trustManager)
            .dns(
                object : Dns {
                    override fun lookup(hostname: String): List<InetAddress> {
                        if (hostname in unknownHosts || !hostname.endsWith("localhost")) throw UnknownHostException(hostname)
                        return listOf(InetAddress.getLoopbackAddress())
                    }
                },
            )
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            // The JDK server always sends its own Date; the server's clock is moved here instead.
            .addNetworkInterceptor { chain ->
                val response = chain.proceed(chain.request())
                val date = java.time.Instant.ofEpochMilli(System.currentTimeMillis() + clockOffset).atZone(java.time.ZoneOffset.UTC)
                response.newBuilder().header("Date", java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME.format(date)).build()
            }
            .build()
    }

    override fun close() = server.stop(0)

    /** Deep copy of the stored files and collections. */
    fun snapshot(): Pair<Map<String, ByteArray>, Set<String>> = TreeMap(files.mapValues { it.value.copyOf() }) to TreeSet(dirs)

    fun restore(snapshot: Pair<Map<String, ByteArray>, Set<String>>) {
        files.clear(); files.putAll(snapshot.first.mapValues { it.value.copyOf() })
        dirs.clear(); dirs.addAll(snapshot.second)
    }

    /** Names of files directly in [dir] ("/dav/BetterNotes-Backup/docs"). */
    fun list(dir: String): List<String> = files.keys.filter { it.startsWith("$dir/") && '/' !in it.removePrefix("$dir/") }.map { it.substringAfterLast('/') }

    private fun handle(exchange: HttpExchange) {
        val path = decode(exchange.requestURI.rawPath)
        val method = exchange.requestMethod
        val body = exchange.requestBody.readBytes()
        synchronized(this) { log += "$method $path"; requests++ }
        onRequest?.invoke("$method $path")
        val auth = exchange.requestHeaders.getFirst("Authorization")
        val expected = "Basic " + Base64.getEncoder().encodeToString("$user:$password".toByteArray())
        if (auth != expected) return reply(exchange, 401)
        val limit = failAfter
        if (limit != null && requests > limit) {
            // The connection broke mid-request: a PUT may leave a partial file behind.
            if (method == "PUT" && body.isNotEmpty() && parentExists(path)) files[path] = body.copyOf(body.size / 2)
            return reply(exchange, 503)
        }
        when (method) {
            "PROPFIND" -> propfind(exchange, path)
            "MKCOL" -> when {
                forbidWrites -> reply(exchange, 403)
                path.trimEnd('/') in dirs || path in files -> reply(exchange, 405)
                !parentExists(path.trimEnd('/')) -> reply(exchange, 409)
                else -> { dirs += path.trimEnd('/'); reply(exchange, 201) }
            }
            "PUT" -> when {
                forbidWrites -> reply(exchange, 403)
                locked -> reply(exchange, 423)
                !parentExists(path) -> reply(exchange, 409)
                quota != null && files.values.sumOf { it.size.toLong() } + body.size > quota!! -> reply(exchange, 507)
                else -> { files[path] = body; reply(exchange, 201) }
            }
            "GET" -> {
                val content = files[path] ?: return reply(exchange, 404)
                exchange.sendResponseHeaders(200, content.size.toLong())
                exchange.responseBody.write(content)
            }
            "MOVE" -> {
                if (locked) return reply(exchange, 423)
                val destination = decode(URI(exchange.requestHeaders.getFirst("Destination")).rawPath)
                val overwrite = exchange.requestHeaders.getFirst("Overwrite") != "F"
                val content = files[path] ?: return reply(exchange, 404)
                if (!overwrite && destination in files) return reply(exchange, 412)
                val existed = destination in files
                files.remove(path)
                files[destination] = content
                reply(exchange, if (existed) 204 else 201)
            }
            "DELETE" -> {
                if (forbidWrites) return reply(exchange, 403)
                val clean = path.trimEnd('/')
                if (clean !in files && clean !in dirs) return reply(exchange, 404)
                files.remove(clean)
                files.keys.removeAll { it.startsWith("$clean/") }
                dirs.removeAll { it == clean || it.startsWith("$clean/") }
                reply(exchange, 204)
            }
            else -> reply(exchange, 405)
        }
    }

    private fun parentExists(path: String) = path.trimEnd('/').substringBeforeLast('/').ifEmpty { "/" } in dirs

    private fun propfind(exchange: HttpExchange, rawPath: String) {
        val path = rawPath.trimEnd('/').ifEmpty { "/" }
        if (plainPages.any { path.startsWith(it.trimEnd('/')) }) {
            val page = "<html><body>Welcome</body></html>".toByteArray()
            exchange.responseHeaders.add("Content-Type", "text/html")
            exchange.sendResponseHeaders(200, page.size.toLong())
            exchange.responseBody.write(page)
            return
        }
        val isDir = path in dirs
        if (!isDir && path !in files) return reply(exchange, 404)
        val depth = exchange.requestHeaders.getFirst("Depth") ?: "1"
        val entries = ArrayList<String>()
        entries += entry(path, isDir)
        if (isDir && depth == "1") {
            val prefix = if (path == "/") "/" else "$path/"
            dirs.filter { it != path && it.startsWith(prefix) && '/' !in it.removePrefix(prefix) }.forEach { entries += entry(it, true) }
            files.keys.filter { it.startsWith(prefix) && '/' !in it.removePrefix(prefix) }.forEach { entries += entry(it, false) }
        }
        val xml = """<?xml version="1.0" encoding="utf-8"?><d:multistatus xmlns:d="DAV:">${entries.joinToString("")}</d:multistatus>""".toByteArray()
        exchange.responseHeaders.add("Content-Type", "application/xml; charset=utf-8")
        exchange.sendResponseHeaders(207, xml.size.toLong())
        exchange.responseBody.write(xml)
    }

    private fun entry(path: String, dir: Boolean): String {
        val href = path.split('/').joinToString("/") { URLEncoder.encode(it, "UTF-8").replace("+", "%20") } + if (dir && path != "/") "/" else ""
        val props = if (dir) {
            "<d:resourcetype><d:collection/></d:resourcetype>"
        } else {
            "<d:resourcetype/><d:getcontentlength>${files[path]!!.size}</d:getcontentlength><d:getetag>\"${files[path]!!.contentHashCode()}\"</d:getetag>"
        }
        return "<d:response><d:href>$href</d:href><d:propstat><d:prop>$props<d:getlastmodified>Wed, 09 Dec 2026 10:00:00 GMT</d:getlastmodified></d:prop><d:status>HTTP/1.1 200 OK</d:status></d:propstat></d:response>"
    }

    private fun reply(exchange: HttpExchange, code: Int) {
        exchange.sendResponseHeaders(code, -1)
    }

    private fun decode(raw: String): String = raw.split('/').joinToString("/") { URLDecoder.decode(it.replace("+", "%2B"), "UTF-8") }
}

/** Reversible stand-in for the Keystore cipher (the Keystore does not exist on the JVM). */
class FakeCipher : SecretCipher {
    override fun encrypt(plain: ByteArray): ByteArray = MAGIC + plain.map { (it.toInt() xor 0x5A).toByte() }.toByteArray()

    override fun decrypt(data: ByteArray): ByteArray? {
        if (data.size < MAGIC.size || !data.copyOfRange(0, MAGIC.size).contentEquals(MAGIC)) return null
        return data.copyOfRange(MAGIC.size, data.size).map { (it.toInt() xor 0x5A).toByte() }.toByteArray()
    }

    private companion object {
        val MAGIC = "fake1".toByteArray()
    }
}
