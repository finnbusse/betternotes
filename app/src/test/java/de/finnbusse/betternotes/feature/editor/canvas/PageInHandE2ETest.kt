package de.finnbusse.betternotes.feature.editor.canvas

import android.graphics.RectF
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.core.model.ElementJson
import de.finnbusse.betternotes.core.model.PageSpec
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.core.model.ScrollMode
import de.finnbusse.betternotes.core.model.TextPayload
import de.finnbusse.betternotes.testing.Devices
import de.finnbusse.betternotes.testing.testContainer
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowChoreographer
import java.time.Duration
import kotlin.math.abs

/**
 * The page and the hands on it, frame by frame on the real canvas: it stands still under the pen,
 * a finger holds it while it glides, and two fingers push it without zooming.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = Devices.TABLET_PORTRAIT)
class PageInHandE2ETest {
    private lateinit var app: AppContainer
    private lateinit var h: CanvasHarness
    private val c get() = h.controller
    private val vp get() = h.controller.viewport

    @After
    fun tearDown() {
        h.close()
        app.db.close()
    }

    private fun open(pages: Int = 12, mode: ScrollMode = ScrollMode.VERTICAL, start: Int = 3, fingerDraws: Boolean = false) {
        app = testContainer()
        resetSettings(app)
        val doc = runBlocking {
            app.library.createDocument(DocumentType.NOTEBOOK, "Hand", spec = PageSpec(595f, 842f, PaperTemplate.BLANK, 0xFFFFFFFF.toInt()), scrollMode = mode)
                .also { d -> repeat(pages - 1) { app.pages.addPage(d.id) } }
        }
        h = CanvasHarness(app, doc.id)
        waitUntil(message = "laid out") { h.idle(); vp.layout.count == pages && vp.layout.mode == mode }
        h.configure(settings = { it.copy(fingerDrawing = fingerDraws) })
        // from here on frames come with the clock only, one every 16 ms
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        c.setContentPadding(0f, 76f, 0f, 84f)
        c.scrollToPage(start, animate = false)
        h.advance(200)
        waitUntil(message = "page open") { h.advance(1); h.slot(start).engine != null }
        speed(0f, 0f)
    }

    /** What the tracker says about every finger (Robolectric's own depends on the order of the tests). */
    private fun speed(vx: Float, vy: Float) {
        c.input.velocityProvider = { floatArrayOf(vx, vy) }
    }

    /** A finger pushes the page by ([dx], [dy]) in ten steps and lets go at ([vx], [vy]) px/s. */
    private fun fling(dx: Float, dy: Float, vx: Float, vy: Float, x: Float = 400f, y: Float = 700f) {
        speed(vx, vy)
        h.press(x, y)
        for (i in 1..10) { h.advance(8); h.slide(x + dx * i / 10, y + dy * i / 10) }
        h.lift()
        speed(0f, 0f)
    }

    private fun rest(): Int {
        var frames = 0
        while (c.animator.isRunning) { h.advance(16); check(++frames < 400) }
        return frames
    }

    // ------------------------------------------------------------------ the pen

    @Test
    fun aLineWrittenOnAGlidingPageLiesWhereThePenIs() {
        open()
        fling(0f, -240f, 0f, -4000f)
        h.advance(60)
        assertTrue("gliding", c.animator.isSeenMoving)
        val ps = c.slotNear(vp.docX(200f), vp.docY(600f))!!
        h.press(200f, 600f, PointerKind.STYLUS)
        val from = c.toPageY(ps, 600f)
        for (i in 1..30) {
            h.advance(8)
            h.slide(200f + i * 12f, 600f, id = 0)
            assertEquals("sample $i", from, c.toPageY(ps, 600f), 0.01f)
        }
        val wet = h.renderScreen()
        val under = (210 until 550 step 10).count { x -> (596..604).any { y -> isDark(wet.getPixel(x, y)) } }
        assertEquals("ink where the pen went", 34, under)
        h.lift()
        assertEquals(1, h.count(NativeEngine.KIND_STROKE, ps.index))
        val b = FloatArray(4)
        assertTrue(NativeEngine.pageContentBounds(ps.engine!!.handle, b))
        assertEquals("a straight line", 0f, b[3] - b[1] - h.controller.tools.pen.width, 1f)
        assertEquals(from, (b[1] + b[3]) / 2f, 1f)
        // it stopped in the middle of the notebook: there it stays
        val ty = vp.ty
        h.advance(2_000)
        assertEquals(ty, vp.ty, 0f)
    }

    @Test
    fun aPageStoppedBeyondItsEndGoesHomeOnceThePenStaysAway() {
        open(pages = 3, start = 0)
        h.press(400f, 300f)
        for (i in 1..20) { h.advance(8); h.slide(400f, 300f + i * 20f) }
        h.lift()
        h.advance(16)
        assertTrue("on its way back", c.animator.isRunning && vp.isOutOfBounds())
        val held = vp.ty
        fun line(y: Float) {
            h.press(200f, y, PointerKind.STYLUS)
            for (i in 1..10) { h.advance(8); h.slide(200f + i * 10f, y) }
            h.lift()
        }
        line(700f)
        repeat(4) {
            h.advance(450)
            assertEquals("the pen comes back within half a second", held, vp.ty, 0f)
            line(720f + it * 20f)
        }
        h.advance(CanvasEditorController.REST_AFTER_PEN_MS - 20)
        assertEquals(held, vp.ty, 0f)
        h.advance(60)
        assertTrue("now it goes", c.animator.isRunning)
        rest()
        assertFalse(vp.isOutOfBounds())
        assertEquals(5, h.count(NativeEngine.KIND_STROKE))
    }

    @Test
    fun aPageStoppedHalfTurnedGoesOnTurning() {
        open(pages = 5, mode = ScrollMode.HORIZONTAL, start = 1)
        fling(-60f, 0f, -1500f, 0f)
        h.advance(96)
        assertTrue(c.animator.isBetweenPages())
        val at = vp.tx
        h.press(300f, 600f, PointerKind.STYLUS)
        h.advance(8); h.slide(330f, 600f)
        h.lift()
        h.advance(400)
        assertEquals(at, vp.tx, 0f)
        h.advance(200)
        rest()
        assertFalse(c.animator.isBetweenPages())
        // a hand that takes the page meanwhile decides itself
        fling(-60f, 0f, -1500f, 0f)
        h.advance(96)
        h.press(300f, 600f, PointerKind.STYLUS); h.advance(8); h.slide(330f, 600f); h.lift()
        h.advance(420) // sooner it would be the palm of the hand that writes
        h.press(400f, 600f); h.advance(8); h.slide(430f, 600f); h.advance(8); h.slide(440f, 600f)
        val dragged = vp.tx
        h.advance(1_000)
        assertEquals("the finger holds it", dragged, vp.tx, 0f)
        h.lift()
        rest()
        assertFalse(c.animator.isBetweenPages())
    }

    @Test
    fun aPageStoppedHalfTurnedGoesHomeEvenWhenTheRoomAroundItChanges() {
        open(pages = 8, mode = ScrollMode.HORIZONTAL, start = 6)
        c.scrollToPage(1)
        while (!c.animator.isBetweenPages() || c.currentPageIndex.value > 2) h.advance(16)
        h.press(300f, 600f, PointerKind.STYLUS)
        for (i in 1..5) { h.advance(8); h.slide(300f + i * 8f, 600f) }
        h.lift()
        assertTrue("stopped between two pages", c.animator.isBetweenPages())
        // a bar comes and goes at the bottom, while it is not decided yet whether the pen comes back
        h.advance(100)
        c.setContentPadding(0f, 76f, 0f, 400f)
        h.advance(200)
        c.setContentPadding(0f, 76f, 0f, 84f)
        h.advance(3_000)
        rest()
        assertFalse("one page lies in the middle", c.animator.isBetweenPages())
        assertFalse(vp.isOutOfBounds())
        assertEquals(vp.focusX, vp.screenX(vp.layout.centerX(vp.centerPage())), 0.5f)
    }

    @Test
    fun nothingMovesThePageWhileThePenIsDown() {
        open()
        h.press(200f, 600f, PointerKind.STYLUS)
        h.advance(8); h.slide(260f, 600f)
        val ty = vp.ty
        c.scrollToPage(6)
        c.setZoom(2f)
        c.zoomToFit()
        h.advance(300)
        assertFalse(c.animator.isRunning)
        assertEquals(ty, vp.ty, 0f)
        h.lift()
        h.advance(1_000)
        assertEquals(ty, vp.ty, 0f)
        c.scrollToPage(6)
        rest()
        assertEquals(6, c.currentPageIndex.value)
    }

    // ------------------------------------------------------------------ one finger

    @Test
    fun aFingerHoldsTheGlidingPageAndIsNothingElse() = catchThePage(fingerDraws = false)

    @Test
    fun aFingerThatWritesHoldsTheGlidingPageAndDrawsNoDot() = catchThePage(fingerDraws = true)

    private fun catchThePage(fingerDraws: Boolean) {
        open(fingerDraws = fingerDraws)
        c.setZoom(1f, animate = false)
        // a text box everywhere on the next pages: whatever is tapped is selected
        for (i in 3..5) {
            val ep = h.slot(i).engine ?: c.loadNow(h.slot(i))!!
            NativeEngine.elementAdd(ep.handle, NativeEngine.KIND_TEXT, floatArrayOf(1f, 0f, 0f, 1f, 20f, 20f), 550f, 800f, ElementJson.encodeToString(TextPayload.serializer(), TextPayload(text = "Text")), 0L)
            c.refreshBoxes(h.slot(i), force = true)
        }
        if (fingerDraws) {
            // two fingers push the page when one writes
            speed(0f, -3000f)
            h.press(300f, 900f, id = 0); h.press(460f, 900f, id = 1)
            for (i in 1..10) { h.advance(8); h.slide(mapOf(0 to Pair(300f, 900f - i * 20f), 1 to Pair(460f, 900f - i * 20f))) }
            h.lift(1); h.lift(0)
            speed(0f, 0f)
        } else {
            fling(0f, -240f, 0f, -3000f)
        }
        h.advance(96)
        assertTrue(c.animator.isSeenMoving)
        h.press(400f, 700f)
        val ty = vp.ty
        h.advance(700) // longer than a long press
        assertEquals("held", ty, vp.ty, 0f)
        h.lift()
        h.advance(200)
        assertEquals("nowhere to go: it stays", ty, vp.ty, 0f)
        assertNull("nothing selected", c.selection.value)
        assertEquals("no dot", 0, (0 until 12).sumOf { i -> if (h.slot(i).engine != null) h.count(NativeEngine.KIND_STROKE, i) else 0 })
        assertFalse(c.canUndo.value)
        // the next tap is a tap, and only the first of two
        h.press(400f, 700f); h.advance(30); h.lift()
        h.advance(100)
        assertEquals(1f, vp.zoom, 1e-3f)
        if (fingerDraws) assertTrue("a dot", c.canUndo.value) else assertNotNull("selected", c.selection.value)
    }

    @Test
    fun aCaughtPageFollowsFromTheFirstPixelAndGoesHome() {
        open(pages = 3, start = 0)
        fling(0f, 200f, 0f, 3000f)
        h.advance(80)
        assertTrue(vp.isOutOfBounds())
        h.press(400f, 700f)
        val ty = vp.ty
        h.advance(8); h.slide(400f, 698f)
        assertTrue("2 px are followed", vp.ty < ty)
        h.advance(300)
        val held = vp.ty
        h.advance(300)
        assertEquals(held, vp.ty, 0f)
        h.lift()
        rest()
        assertFalse(vp.isOutOfBounds())
    }

    @Test
    fun aGlideGoesStraightOnWhereThePageMeetsItsSide() {
        open()
        c.setZoom(2f, animate = false)
        val r = FloatArray(2)
        vp.txRange(vp.scale, r)
        vp.tx = r[1] - 60f
        c.onViewportChanged()
        val start = vp.ty
        fling(36f, -240f, 375f, -3000f)
        assertTrue("far enough", start - vp.ty > 200f)
        val let = vp.ty
        val frames = rest()
        assertEquals("the whole way down", 3000f / ViewportAnimator.FRICTION, let - vp.ty, 40f)
        assertTrue("$frames frames", frames in 40..80)
        assertEquals(r[1], vp.tx, 0.5f)
        // a hand that does not go quite straight moves nothing sideways at fit width
        c.setZoom(1f, animate = false)
        val middle = vp.tx
        speed(200f, -2500f)
        h.press(400f, 900f)
        for (i in 1..12) { h.advance(8); h.slide(400f + i * 1.5f, 900f - i * 20f); assertEquals(middle, vp.tx, 0.01f) }
        h.lift()
        while (c.animator.isRunning) { h.advance(16); assertEquals(middle, vp.tx, 0.01f) }
    }

    @Test
    fun aFlickTurnsExactlyOnePage() {
        open(pages = 8, mode = ScrollMode.HORIZONTAL, start = 1)
        var page = 1
        for ((way, v) in listOf(60 to 800, 100 to 800, 150 to 1000, 250 to 600, 250 to 6000)) {
            fling(-way.toFloat(), 4f, -v.toFloat(), 30f)
            rest()
            assertEquals("$way dp at $v dp/s", ++page, vp.centerPage())
            assertEquals(vp.focusX, vp.screenX(vp.layout.centerX(page)), 0.5f)
        }
        // two in quick succession are two pages
        c.scrollToPage(1, animate = false)
        fling(-80f, 0f, -900f, 0f)
        h.advance(32)
        fling(-80f, 0f, -900f, 0f)
        rest()
        assertEquals(3, vp.centerPage())
    }

    // ------------------------------------------------------------------ two fingers

    @Test
    fun twoFingersPushThePageWithoutZoomingAndItGlidesOn() {
        open()
        val scale = vp.scale
        speed(0f, -3000f)
        h.press(300f, 900f, id = 0); h.advance(8); h.press(460f, 900f, id = 1)
        for (i in 1..16) {
            h.advance(8)
            // 6 px further apart in the end
            h.slide(mapOf(0 to Pair(300f - i * 0.2f, 900f - i * 24f), 1 to Pair(460f + i * 0.2f, 900f - i * 24f)))
            assertEquals("no larger", scale, vp.scale, 0f)
        }
        h.lift(1)
        speed(0f, 0f) // the one that is left has stopped when it is lifted
        h.advance(24)
        h.lift(0)
        val let = vp.ty
        rest()
        assertEquals("glides on at the speed of both", 3000f / ViewportAnimator.FRICTION, let - vp.ty, 40f)
        assertEquals(scale, vp.scale, 0f)
    }

    @Test
    fun aPinchBeginsWithoutAJumpAndEndsAtFitWidth() {
        open()
        c.setZoom(1.5f, animate = false)
        val fx = vp.docX(400f)
        val fy = vp.docY(600f)
        h.press(200f, 600f, id = 0); h.press(600f, 600f, id = 1)
        var last = vp.scale
        var steps = 0
        // together by two pixels per event, down to two percent above fit width
        while (vp.zoom > 1.02f) {
            check(++steps < 200)
            h.advance(8)
            h.slide(mapOf(0 to Pair(200f + steps, 600f), 1 to Pair(600f - steps, 600f)))
            assertTrue("step $steps: ${last / vp.scale}", last / vp.scale < 1.01f)
            last = vp.scale
        }
        assertEquals("what is between the fingers stays there", fx, vp.docX(400f), 1f)
        assertEquals(fy, vp.docY(600f), 1f)
        h.lift(1); h.lift(0)
        rest()
        assertEquals("fit width", vp.baseScale, vp.scale, 1e-4f)
        assertEquals(fy, vp.docY(600f), 1f)
        assertFalse(vp.isOutOfBounds())
    }

    // ------------------------------------------------------------------ animations switched off

    @Test
    fun withoutMotionThePageIsThereAtOnce() {
        open()
        c.motionAllowed = { false }
        c.scrollToPage(8)
        assertFalse(c.animator.isRunning)
        assertEquals(8, c.currentPageIndex.value)
        waitUntil(message = "opened") { h.advance(1); h.slot(8).engine != null }
        c.input.onDoubleTap(300f, 500f)
        assertEquals(2f, vp.zoom, 1e-3f)
        c.zoomToFit()
        assertEquals(1f, vp.zoom, 1e-3f)
        val ty = vp.ty
        fling(0f, -240f, 0f, -4000f)
        assertFalse("nothing glides", c.animator.isRunning)
        assertTrue(abs(ty - vp.ty) in 200f..240f)
        c.scrollToPage(0)
        fling(0f, 300f, 0f, 900f)
        assertFalse("home at once", vp.isOutOfBounds())
        assertFalse(c.animator.isRunning)
        c.flashRegions(h.slot(0).id, listOf(RectF(60f, 60f, 200f, 90f)))
        assertTrue(c.flashes.isNotEmpty())
        h.advance(3_000)
        assertTrue(c.flashes.isEmpty())
    }
}
