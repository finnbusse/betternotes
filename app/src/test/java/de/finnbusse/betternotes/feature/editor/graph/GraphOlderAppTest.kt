package de.finnbusse.betternotes.feature.editor.graph

import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.feature.editor.canvas.CanvasHarness
import de.finnbusse.betternotes.feature.editor.canvas.newNotebook
import de.finnbusse.betternotes.testing.Devices
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.time.Duration
import kotlin.math.abs
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowChoreographer

/**
 * A page with a graph, its sliders and a word for a cross whose place is gone, written by this app, and what
 * version 1.2.3 has made of it, which knows no graphs: the outlines it draws (`outlines-by-1.2.3.bin`), the page after
 * somebody has written another line there (`written-by-1.2.3.bnp`), and after he has moved all of it by 20 and 40 pt
 * (`moved-by-1.2.3.bnp`). How the files were made is in `docs/golden/graph`.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = Devices.TABLET)
internal class GraphOlderAppTest : KnobPage() {
    private fun file(name: String): ByteArray = javaClass.classLoader!!.getResourceAsStream("graph/$name")!!.use { it.readBytes() }

    /** The app opens a notebook with the page [name]. */
    private fun openPage(name: String) {
        val doc = newNotebook(app)
        docId = doc.id
        val page = runBlocking { app.pages.getFirstPage(docId)!! }
        app.files.pageFile(docId, page.id).apply { parentFile!!.mkdirs() }.writeBytes(file(name))
        harness = CanvasHarness(app, docId)
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        h.controller.input.classifier.touchSlop = 8 * dp
        rest()
    }

    /** All numbers of the outlines of the ink. */
    private fun numbers(bytes: ByteArray) = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).let { buf ->
        val out = ArrayList<Float>()
        repeat(buf.int) {
            out += buf.int.toFloat()
            repeat(buf.int) { repeat(buf.int * 2) { out += buf.float } }
        }
        out
    }

    @Test
    fun version123DrawsTheSameLines() {
        openPage("page.bnp")
        val now = numbers(NativeEngine.exportOutlines(h.handle, NativeEngine.LAYER_INK))
        val then = numbers(file("outlines-by-1.2.3.bin"))
        assertTrue(now.size > 5_000)
        assertEquals(now.size, then.size)
        assertTrue("not a hundredth of a point off", now.indices.all { abs(now[it] - then[it]) < 0.01f })
    }

    @Test
    fun whatVersion123HasWrittenAgainIsStillAGraphThatCanBePulled() {
        openPage("page.bnp")
        val before = text()
        ShadowChoreographer.setPaused(false)
        h.close()
        harness = null
        for ((name, x, y) in listOf(Triple("written-by-1.2.3.bnp", 0f, 0f), Triple("moved-by-1.2.3.bnp", 20f, 40f))) {
            openPage(name)
            val here = text()
            assertEquals(name, before.lines().filter { l -> PLACED.none(l::startsWith) }, here.lines().filter { l -> PLACED.none(l::startsWith) })
            fun origin(t: String) = t.lines().single { it.startsWith("origin") }.split(' ').drop(1).map { it.toFloat() }
            assertEquals(name, origin(before)[0] + x, origin(here)[0], 0.01f)
            assertEquals(name, origin(before)[1] + y, origin(here)[1], 0.01f)
            assertTrue(name, "keep " in here)
            // its knob is pulled as on the day it was drawn
            assertEquals(name, -1f, value(), 0.01f)
            take(ticks = 2f)
            h.lift()
            rest()
            assertEquals(name, 1f, value(), 0.051f)
            assertTrue("$name: the cross is there again", text().lines().count { it.startsWith("mark") } > before.lines().count { it.startsWith("mark") })
            undo()
            assertEquals("$name: undone", here, text())
            ShadowChoreographer.setPaused(false)
            h.close()
            harness = null
        }
    }

    private companion object {
        /** Lines that say where something is. */
        val PLACED = listOf("origin", "area", "slider")
    }
}
