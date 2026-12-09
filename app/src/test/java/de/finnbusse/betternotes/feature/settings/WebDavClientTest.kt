package de.finnbusse.betternotes.feature.settings

import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.feature.settings.backup.IServ
import de.finnbusse.betternotes.feature.settings.backup.WebDavClient
import de.finnbusse.betternotes.feature.settings.backup.WebDavException
import de.finnbusse.betternotes.feature.settings.backup.WebDavFailure
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class WebDavClientTest {
    private val server = FakeWebDav()
    private val client get() = WebDavClient(server.url, "anna", server.password, server.client)

    @After
    fun tearDown() = server.close()

    private fun failure(block: () -> Unit): WebDavFailure {
        try {
            block()
        } catch (e: WebDavException) {
            return e.failure
        }
        fail("expected a WebDAV failure")
        throw AssertionError()
    }

    @Test
    fun everyOperationRoundTrips() {
        val c = client
        val dir = listOf("Files", "Mein Ordner #1", "ä ö")
        c.mkcolRecursive(dir)
        c.mkcolRecursive(dir) // existing collections are fine
        assertTrue("/dav/Files/Mein Ordner #1/ä ö" in server.dirs)

        val source = File.createTempFile("dav", ".bin").apply { writeBytes(ByteArray(300_000) { (it % 253).toByte() }) }
        var sent = 0L
        c.put(dir + "a b+c.zip", source) { sent = it }
        assertEquals(source.length(), sent)
        assertArrayEquals(source.readBytes(), server.files["/dav/Files/Mein Ordner #1/ä ö/a b+c.zip"])

        val entry = c.stat(dir + "a b+c.zip")!!
        assertEquals("a b+c.zip", entry.name)
        assertEquals(source.length(), entry.size)
        assertFalse(entry.isCollection)
        assertTrue(c.stat(dir)!!.isCollection)
        assertNull(c.stat(dir + "missing"))

        val children = c.list(dir)!!
        assertEquals(listOf("a b+c.zip"), children.map { it.name })
        assertNull(c.list(listOf("nothing")))

        val target = File.createTempFile("dav", ".out")
        assertEquals(source.length(), c.get(dir + "a b+c.zip", target))
        assertArrayEquals(source.readBytes(), target.readBytes())

        c.move(dir + "a b+c.zip", dir + "moved.zip")
        assertNull(c.stat(dir + "a b+c.zip"))
        assertEquals(source.length(), c.stat(dir + "moved.zip")!!.size)
        c.put(dir + "small", "x".toByteArray())
        assertEquals(WebDavFailure.SERVER, failure { c.move(dir + "small", dir + "moved.zip", overwrite = false) })
        c.move(dir + "small", dir + "moved.zip", overwrite = true)
        assertArrayEquals("x".toByteArray(), c.getBytes(dir + "moved.zip"))

        c.delete(dir + "moved.zip")
        c.delete(dir + "moved.zip") // gone already: fine
        assertNull(c.getBytes(dir + "moved.zip"))
        c.delete(listOf("Files"), collection = true)
        assertTrue(server.files.isEmpty())
    }

    @Test
    fun failuresAreTyped() {
        assertEquals(WebDavFailure.UNAUTHORIZED, failure { WebDavClient(server.url, "anna", "wrong", server.client).propfind(emptyList(), 0) })
        assertEquals(WebDavFailure.NOT_FOUND, failure { client.get(listOf("none"), File.createTempFile("dav", null)) })
        server.quota = 10
        assertEquals(WebDavFailure.QUOTA, failure { client.put(listOf("big"), ByteArray(100)) })
        server.quota = null
        server.locked = true
        assertEquals(WebDavFailure.LOCKED, failure { client.put(listOf("x"), ByteArray(1)) })
        server.locked = false
        server.forbidWrites = true
        assertEquals(WebDavFailure.FORBIDDEN, failure { client.mkcolRecursive(listOf("new")) })
        server.forbidWrites = false
        server.plainPages += "/dav"
        assertEquals(WebDavFailure.NOT_WEBDAV, failure { client.propfind(emptyList(), 0) })
        server.plainPages.clear()
        server.unknownHosts += "localhost"
        val fresh = server.client.newBuilder().connectionPool(okhttp3.ConnectionPool()).build()
        assertEquals(WebDavFailure.HOST_NOT_FOUND, failure { WebDavClient(server.url, "anna", server.password, fresh).propfind(emptyList(), 0) })
    }

    @Test
    fun onlyHttpsIsAccepted() {
        assertEquals(WebDavFailure.INSECURE, failure { WebDavClient("http://localhost/dav/", "anna", "pw") })
        assertEquals(WebDavFailure.BAD_ADDRESS, failure { WebDavClient("not an address", "anna", "pw") })
        assertEquals("https://example.org/dav/", WebDavClient.parseBase("https://example.org/dav").toString())
    }

    @Test
    fun pathsArePercentEncoded() {
        val url = WebDavClient("https://example.org/remote.php/dav/files/anna/", "a", "b").url(listOf("Mein Ordner", "a#b?.zip"))
        assertEquals("https://example.org/remote.php/dav/files/anna/Mein%20Ordner/a%23b%3F.zip", url.toString())
    }

    @Test
    fun iservAddressesAreDerivedFromTheDomain() {
        assertEquals(listOf("https://webdav.schule.de/", "https://schule.de/webdav/"), IServ.candidates("schule.de"))
        assertEquals(listOf("https://webdav.schule.de/", "https://schule.de/webdav/"), IServ.candidates("https://Schule.de/iserv/"))
        assertEquals(listOf("https://webdav.schule.de/", "https://schule.de/webdav/"), IServ.candidates("webdav.schule.de"))
        assertTrue(IServ.candidates("  ").isEmpty())
    }
}
