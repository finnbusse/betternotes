package de.finnbusse.betternotes.feature.settings

import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.feature.settings.backup.SyncOutcome
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A graph with a slider that was pulled on two tablets while neither knew of the other. Pages come together as
 * whole files, so a slider is never without its graph, and neither value is lost.
 */
@RunWith(AndroidJUnit4::class)
class GraphOnTwoDevicesTest : ServerBackupTestBase() {
    private val spec = """
        origin 200 300
        ticks 28.3465 28.3465
        units 1 1
        area 109.96 200.96 299.04 390.04
        let a 1.5
        axes ff1f1f1f 0.95
        graph ff1b4fd8 1.9 solid a*x^(2)-2
        name ff1b4fd8 f a*x^(2)-2
        slider ff1f1f1f 1.9 a -3 3 1 420 240
    """.trimIndent() + "\n"

    private fun <T> onPage(docId: String, block: (Long) -> T): T = runBlocking {
        app.pageStore.withPage(docId, page(docId)) { p -> block(p.handle).also { app.pageStore.markChanged(p) } }.also { assertTrue(app.pageStore.flushAll()) }
    }

    /** What the page says about its one slider and the graph of it: the value on the knob, and that of the curve. */
    private fun values(handle: Long): Pair<Float, String> {
        val knob = NativeEngine.plotKnobs(handle)
        assertEquals("one slider, whole", 11, knob.size)
        assertEquals(1f, knob[10])
        val text = NativeEngine.plotAt(handle, knob[2], knob[3], 0f, FloatArray(11))
        assertNotNull("the graph of the slider", text)
        assertTrue(text!!, "graph ff1b4fd8 1.9 solid a*x^(2)-2" in text)
        return knob[1] to text.lines().single { it.startsWith("let a ") }.drop(6)
    }

    private fun pullTo(docId: String, value: String) = onPage(docId) { handle ->
        val knob = NativeEngine.plotKnobs(handle)
        val text = NativeEngine.plotAt(handle, knob[2], knob[3], 0f, FloatArray(11))!!
        val dirty = FloatArray(4)
        assertTrue(NativeEngine.plotLift(handle, knob[2], knob[3], 0f, dirty))
        assertTrue(NativeEngine.plotReplace(handle, text.lines().joinToString("\n") { if (it.startsWith("let a ")) "let a $value" else it }, 2L, dirty) > 0)
    }

    private fun valuesIn(bytes: ByteArray): Pair<Float, String> {
        val file = File(context.cacheDir, "look-${System.nanoTime()}.bnp").apply { writeBytes(bytes) }
        val handle = NativeEngine.pageOpen(file.path)
        return try {
            values(handle)
        } finally {
            NativeEngine.pageClose(handle)
            file.delete()
        }
    }

    @Test
    fun pulledOnBothWhileOfflineNeitherValueIsLost() {
        val old = device
        val doc = notebook("Parabeln")
        onPage(doc) { assertTrue(NativeEngine.plotCommit(it, spec, 1L, FloatArray(4)) > 0) }
        assertEquals(SyncOutcome.Done, sync())
        val new = switchToRestoredDevice("new")
        assertEquals("the other tablet has the whole graph", 1.5f to "1.5", onPage(doc, ::values))

        // neither of them is in a network
        pullTo(doc, "-0.5")
        val theirs = pageFile(doc).readBytes()
        device = old
        pullTo(doc, "2.4")
        val mine = pageFile(doc).readBytes()

        // together again: first the new one, then the old one
        device = new
        assertEquals(SyncOutcome.Done, sync())
        val newArchive = entry(doc).archive
        device = old
        takeOverAndSync()
        val page = pageEntry(doc)
        val kept = server.list("$root/docs").filter { it.startsWith(doc) }.mapNotNull { inArchive(it, page) }
        assertEquals("both are on the server, each with its curve", setOf(-0.5f to "-0.5", 2.4f to "2.4"), kept.map(::valuesIn).toSet() - (1.5f to "1.5"))
        assertArrayEquals(theirs, inArchive(newArchive, page))
        assertArrayEquals("what is in his hands stays as it is", mine, pageFile(doc).readBytes())

        switchToRestoredDevice("third")
        val (knob, curve) = onPage(doc, ::values)
        assertEquals("knob and curve say the same", knob, curve.toFloat(), 0f)
        assertTrue(knob == 2.4f || knob == -0.5f)
        // and it can be pulled on
        pullTo(doc, "1")
        assertEquals(1f to "1", onPage(doc, ::values))
    }
}
