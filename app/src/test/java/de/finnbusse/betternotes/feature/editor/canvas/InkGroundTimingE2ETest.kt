package de.finnbusse.betternotes.feature.editor.canvas

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.data.paper
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.ElementJson
import de.finnbusse.betternotes.core.model.ImagePayload
import de.finnbusse.betternotes.core.model.PaperColors
import de.finnbusse.betternotes.core.model.Tool
import de.finnbusse.betternotes.feature.editor.render.BackdropSource
import de.finnbusse.betternotes.feature.editor.render.InkContrast
import de.finnbusse.betternotes.testing.Backdrops
import de.finnbusse.betternotes.testing.Devices
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.concurrent.ConcurrentLinkedQueue

/**
 * What is seen while pictures under the ink are still being looked at: everything that does not
 * depend on them, and never a colour that is corrected afterwards. The looks are held back here.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = Devices.TABLET)
internal class InkGroundTimingE2ETest : BackdropCanvas() {
    private val light = InkContrast.ON_DARK
    private val sheet by lazy { Backdrops.worksheet() }
    private val looked = ConcurrentLinkedQueue<String>()
    private var gate = CompletableDeferred(Unit)

    @After
    fun letGo() { gate.complete(Unit) }

    private fun open(paper: Int) {
        openNotebook(paper)
        h.resize(790, 1110) // the whole page
    }

    /** From now on no picture is looked at before [gate] opens. */
    private fun hold() {
        gate = CompletableDeferred()
        looked.clear()
        app.backdrops.beforeLook = { asset -> looked += asset ?: "pdf"; gate.await() }
    }

    /** The notebook is closed, everything about its pictures forgotten (as after a start of the app) and opened again. */
    private fun reopen(held: Boolean) {
        runBlocking { assertTrue(app.pageStore.flushAll()) }
        harness!!.close()
        val field = app.javaClass.getDeclaredField("backdrops\$delegate").apply { isAccessible = true }
        field.set(app, lazyOf(BackdropSource(app)))
        if (held) hold()
        harness = CanvasHarness(app, docId)
        h.resize(790, 1110)
    }

    /** The next frame, whatever is still missing. */
    private fun frame(): Bitmap {
        h.idle()
        return Bitmap.createBitmap(h.view.width, h.view.height, Bitmap.Config.ARGB_8888).also { h.controller.renderer.drawPages(Canvas(it)) }
    }

    private fun waitForFrame(what: String, condition: (Bitmap) -> Boolean) {
        var last: Bitmap? = null
        waitUntil(message = what) { last?.recycle(); frame().also { last = it }.let(condition) }
    }

    /** Every colour seen at (x, y) from now until everything is drawn, without repetitions. */
    private fun coloursUntilDone(x: Float, y: Float, meanwhile: () -> Unit = {}): List<String> {
        val seen = ArrayList<String>()
        fun look() {
            val now = frame().let { b -> hex(at(b, x, y)).also { b.recycle() } }
            if (seen.lastOrNull() != now) seen += now
        }
        repeat(20) { look(); Thread.sleep(4) }
        meanwhile()
        waitUntil(message = "done") { look(); h.controller.isRenderIdle }
        look()
        return seen
    }

    @Test
    fun aPageOpensWithAllItsInkExceptOnPicturesNobodyLookedAt() {
        open(PaperColors.INK)
        pen(black)
        image("white.png", Bitmap.createBitmap(330, 230, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE) }, 60f, 250f, 330f, 230f)
        image("sheet.png", sheet, 60f, 520f, 330f, 230f)
        line(40f, 100f, 540f, 100f)
        line(20f, 462f, 540f, 462f)
        text("HHHHHHHHHHHH", 60f, 150f, 300f, 40f, size = 20f)
        text("HHHHHHHHHHHH", 70f, 400f, 300f, 40f, size = 20f)
        tools { it.copy(active = Tool.HIGHLIGHTER) }
        h.stroke(trace(40f, 220f, 540f, 220f))
        val done = screen()
        reopen(held = true)
        val lit = { b: Bitmap -> h.countPixels(b, 62f, 152f, 330f, 185f) { Color.red(it) > 200 } }
        waitForFrame("ink, highlighter and text beside the pictures") { b ->
            at(b, 300f, 100f) == light && at(b, 480f, 462f) == light && at(b, 300f, 220f) == at(done, 300f, 220f) && lit(b) > 100
        }
        waitForFrame("the picture") { at(it, 300f, 440f) == Color.WHITE }
        val open = frame()
        assertEquals("no ink on the picture yet", hex(Color.WHITE), hex(at(open, 200f, 462f)))
        assertEquals("nor text", 0, h.countPixels(open, 72f, 402f, 330f, 430f) { Color.red(it) < 100 })
        saveForInspection(open, "backdrop_opening")
        gate.complete(Unit)
        val after = screen()
        assertEquals(hex(black), hex(at(after, 200f, 462f)))
        assertTrue("then it is all as before", after.sameAs(done))
    }

    @Test
    fun aPictureThatIsMovedNeedsNoLookAndItsInkIsDrawnOnce() {
        open(PaperColors.INK)
        pen(black)
        line(60f, 200f, 540f, 200f)
        val id = image("sheet.png", sheet, 60f, 120f, 200f, 150f)
        image("night.png", Backdrops.nightPhoto(), 60f, 400f, 200f, 150f)
        screen()
        hold()
        val c = h.controller
        c.selectById(h.slot(), id)
        assertTrue(NativeEngine.selectionTransform(h.handle, floatArrayOf(1f, 0f, 0f, 1f, 260f, 0f), FloatArray(4)))
        c.applied(h.slot(), floatArrayOf(60f, 120f, 520f, 270f), 1)
        c.clearSelection()
        assertEquals(listOf(light, black).map(::hex), coloursUntilDone(400f, 200f))
        assertEquals(hex(light), hex(at(screen(), 150f, 200f)))
        c.undo()
        assertEquals(listOf(black, light).map(::hex), coloursUntilDone(400f, 200f))
        c.redo()
        assertEquals(listOf(light, black).map(::hex), coloursUntilDone(400f, 200f))
        // another paper: everything on it is readable at once
        runBlocking { app.pages.updatePaper(listOf(h.slot().id)) { it.paper().copy(paperColor = PaperColors.WHITE) } }
        waitUntil(message = "paper") { h.slot().entity.paperColor == PaperColors.WHITE }
        val s = screen()
        assertEquals(listOf(black, black).map(::hex), listOf(hex(at(s, 150f, 200f)), hex(at(s, 400f, 200f))))
        assertEquals("nothing was looked at again", emptyList<String>(), looked.toList())
    }

    @Test
    fun inkUnderANewPictureKeepsItsColourUntilThePictureWasLookedAt() {
        open(PaperColors.INK)
        pen(black)
        line(60f, 200f, 540f, 200f)
        line(60f, 600f, 540f, 600f)
        screen()
        Backdrops.save(app, docId, "sheet.png", sheet)
        hold()
        val payload = ElementJson.encodeToString(ImagePayload.serializer(), ImagePayload(asset = "sheet.png"))
        assertTrue(NativeEngine.elementAdd(h.handle, NativeEngine.KIND_IMAGE, floatArrayOf(1f, 0f, 0f, 1f, 200f, 120f), 330f, 230f, payload, 1L) != 0L)
        h.controller.applied(h.slot(), floatArrayOf(200f, 120f, 530f, 350f), 1)
        val colours = coloursUntilDone(300f, 200f) {
            assertEquals(listOf("sheet.png"), looked.toList())
            assertEquals("ink elsewhere", hex(light), hex(at(frame(), 300f, 600f)))
            gate.complete(Unit)
        }
        assertEquals(listOf(light, black).map(::hex), colours)
    }

    @Test
    fun aMissingFileIsNotAReasonToLookAtEverythingAgain() {
        open(PaperColors.INK)
        for (i in 0..4) image("p$i.png", Backdrops.busyPhoto(i.toLong()), 30f + i * 110f, 100f, 100f, 75f)
        val payload = ElementJson.encodeToString(ImagePayload.serializer(), ImagePayload(asset = "gone.png"))
        box(NativeEngine.KIND_IMAGE, payload, 200f, 300f, 200f, 150f)
        screen()
        hold()
        gate.complete(Unit)
        for (zoom in listOf(1.4f, 2.1f, 3f, 1f)) {
            h.controller.setZoom(zoom, animate = false)
            screen()
        }
        assertEquals("other pictures were loaded in another size", emptyList<String>(), looked.toList())
        assertTrue(h.controller.isRenderIdle)
    }

    @Test
    fun greyInkIsReadableOnGreyPicturesEverywhere() {
        open(PaperColors.WHITE)
        val greys = listOf(0xFF767676, 0xFF808080, 0xFF8C8C8C).map { it.toInt() }
        greys.forEachIndexed { i, grey ->
            image("g$i.png", Bitmap.createBitmap(120, 90, Bitmap.Config.ARGB_8888).apply { eraseColor(grey) }, 200f, 60f + i * 160f, 300f, 140f)
        }
        for (ink in listOf(0xFF5F6368, 0xFF8E8E93).map { it.toInt() }) {
            pen(ink)
            greys.forEachIndexed { i, grey ->
                val expected = InkContrast.forPaper(ink, grey)
                val y = 90f + i * 160f + if (ink == 0xFF5F6368.toInt()) 0f else 40f
                val wet = line(60f, y, 460f, y, 120f to y, 300f to y)
                assertEquals("wet on %06X".format(grey and 0xFFFFFF), listOf(ink, expected).map(::hex), wet.map(::hex))
                assertInk("%06X on %06X".format(ink and 0xFFFFFF, grey and 0xFFFFFF), expected, 300f to y)
                assertInk("beside it", ink, 120f to y)
                assertTrue("readable", kotlin.math.abs(InkContrast.luminance(expected) - InkContrast.luminance(grey)) > 0.33f)
            }
        }
        // text has the colour of ink
        greys.forEachIndexed { i, grey -> text("HHHHHHHHHH", 210f, 160f + i * 160f, 280f, 36f, color = 0xFF5F6368.toInt(), size = 22f) }
        val s = screen()
        greys.forEachIndexed { i, grey ->
            val expected = InkContrast.forPaper(0xFF5F6368.toInt(), grey)
            assertTrue("text on %06X".format(grey and 0xFFFFFF), h.countPixels(s, 212f, 162f + i * 160f, 480f, 194f + i * 160f) { it == expected } > 100)
        }
    }
}
