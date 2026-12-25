package de.finnbusse.betternotes.feature.editor.canvas

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.engine.PageStore
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.feature.editor.chrome.MeasurePillState
import de.finnbusse.betternotes.testing.HandwrittenPage
import de.finnbusse.betternotes.testing.HandwrittenPage.STEP
import de.finnbusse.betternotes.testing.HandwrittenPage.line
import de.finnbusse.betternotes.testing.testContainer
import kotlin.coroutines.CoroutineContext
import kotlin.math.abs
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Making room on the real canvas, with real pages and handwriting from the engine; the touches and frames that the canvas hands on come from here. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "de-w1280dp-h800dp-land-mdpi")
internal class MakeRoomTest {
    private val app = testContainer()
    private val disk = Disk()

    init {
        val store = PageStore(app.files, app.db.pageDao(), app.db.documentDao(), app.scope, engine = disk, integrity = app.integrity, earlier = app.earlierStates)
        AppContainer::class.java.getDeclaredField("pageStore\$delegate").apply { isAccessible = true }.set(app, lazyOf(store))
        resetSettings(app)
    }

    private val docId = newNotebook(app, template = PaperTemplate.RULED).id
    private val h = CanvasHarness(app, docId)
    private val c = h.controller
    private var redraws = 0
    private val guests = PageGuests({ c.readOnly }) { redraws++ }
    private val pill = MeasurePillState()
    private val steps = ArrayList<RoomStep>()
    private val said = ArrayList<String>()
    private var showIt: (() -> Unit)? = null
    private val felt = ArrayList<Tick>()
    private val room = MakeRoom(
        c, guests, pill,
        object : RoomHost {
            override fun record(step: RoomStep) {
                steps += step
            }

            override fun tell(text: String, show: (() -> Unit)?) {
                said += text
                showIt = show
            }

            override fun feel(tick: Tick) {
                felt += tick
            }
        },
    )
    private val rows = HandwrittenPage.write(h.handle)

    init {
        c.setContentPadding(0f, 80f, 0f, 80f)
        c.applied(h.slot(), floatArrayOf(0f, 0f, 595f, 842f), steps = 0, record = false)
        runBlocking { app.pageStore.flush(h.slot().id) }
        view(1.2f, 0f)
        screen()
    }

    @After
    fun tearDown() {
        disk.full = { false }
        room.dispose()
        h.close()
    }

    // ---------------------------------------------------------------- what the canvas does

    /** Lays the point [y] of the first page to the upper edge of what is free. */
    private fun view(scale: Float, y: Float) {
        c.animator.stop()
        c.viewport.scale = scale
        c.viewport.tx = (c.viewport.width - 595f * scale) / 2 - c.pageLeft(h.slot()) * scale
        val limits = FloatArray(2).also { c.viewport.tyRange(scale, it) }
        c.viewport.ty = (92f - (c.pageTop(h.slot()) + y) * scale).coerceIn(limits[0], limits[1])
        c.onViewportChanged()
        room.reposition()
        guests.onViewSettled()
        h.idle()
    }

    private fun screen(): Bitmap {
        val picture = h.renderPages()
        val canvas = Canvas(picture)
        room.checkLeaving()
        room.drawInk(canvas)
        guests.draw(canvas)
        return picture
    }

    /** One frame of [ms]; true while something moves. */
    private fun frame(ms: Int = 16): Boolean {
        h.idle()
        room.drawInk(NOWHERE)
        return guests.step(ms / 1000f)
    }

    private fun settle() {
        repeat(400) {
            waitUntil(message = "pictures") { room.isIdle }
            if (!frame()) {
                h.idle()
                if (room.isIdle && !frame()) return
            }
        }
        throw AssertionError("it never comes to rest")
    }

    /** The line lies in the gap at the height [y] of the first page. */
    private fun open(y: Float, x: Float = 300f) {
        room.look(h.sx(x), h.sy(y))
        waitUntil(message = "a gap") { room.canOpen }
        assertTrue(room.open())
        rest()
    }

    private fun rest() {
        settle()
        screen()
        settle()
    }

    private val lineY: Float get() = room.grip.y
    private val lineAt: Float get() = c.toPageY(h.slot(), lineY)

    private fun take(x: Float = room.grip.x, y: Float = lineY, kind: PointerKind = PointerKind.FINGER) = guests.claim(x, y, kind)

    /** Pulls by [by] pt and leaves the finger there. */
    private fun pull(by: Float, parts: Int = 8) {
        val x = room.grip.x
        val y = lineY
        assertTrue(take(x, y))
        val px = by * c.viewport.scale
        for (i in 1..parts) {
            guests.move(x, y + px * i / parts)
            frame()
        }
        at = y + px
    }

    private var at = 0f

    private fun letGo(speed: Float = 0f) = guests.end(room.grip.x, at, 0f, speed, tap = false, cancelled = false)

    private fun revision(): Long = NativeEngine.pageRevision(h.handle)
    private fun count(index: Int = 0) = h.count(index = index)
    private val everything = rows.values.sumOf { it.size }
    private fun ids(vararg of: Int): LongArray = of.flatMap { rows.getValue(it).asList() }.toLongArray()

    /** Takes the last two lines from the page: there is room for as many below. */
    private fun shorter() {
        NativeEngine.spreadApply(h.handle, LongArray(0), 0f, ids(27, 28), FloatArray(4))
        c.applied(h.slot(), floatArrayOf(0f, 0f, 595f, 842f), steps = 0, record = false)
        screen()
    }

    private fun select(vararg of: Int) {
        NativeEngine.selectIds(h.handle, ids(*of), FloatArray(4))
        c.selectionState.refresh(h.slot())
    }

    /** Where the lines [of] begin on a page, by a copy: nothing of the page is touched. */
    private fun top(vararg of: Int, page: Long = h.handle, ids: LongArray = ids(*of)): Float {
        val copy = NativeEngine.pageOpen("${app.context.cacheDir}/look-${System.nanoTime()}.bnp")
        try {
            val out = FloatArray(4)
            assertEquals(ids.size, NativeEngine.pageCopyElements(page, ids, copy, floatArrayOf(1f, 0f, 0f, 1f, 0f, 0f), out).size)
            assertTrue(NativeEngine.pageContentBounds(copy, out))
            return out[1]
        } finally {
            NativeEngine.pageClose(copy)
        }
    }

    // ---------------------------------------------------------------- the line

    @Test
    fun theLineLiesInTheGapAndEverythingIsAsItWas() {
        val before = h.renderPages().copy(Bitmap.Config.ARGB_8888, false)
        val revision = revision()
        open(line(6) + 12f)
        assertTrue(lineAt > line(6) && lineAt < line(7))
        assertEquals("36 dp left of the edge of the page", h.sx(595f) - 36f, room.grip.x, 0.01f)
        assertEquals(1f, room.grip.alpha, 0.01f)
        assertEquals("nothing of the page has changed", revision, revision())
        assertFalse(c.history.canUndo)
        assertFalse(pill.isShown)
        // only the dashed line has come; the lines below it are drawn by somebody else, and look the same
        val now = screen()
        assertEquals("the ink", 0, different(before, now, 0, lineY.toInt() - 3, tolerance = 16) + different(before, now, lineY.toInt() + 3, before.height, tolerance = 16))
        val pages = h.renderPages()
        assertTrue("and are not in the tiles any more", different(before, pages, lineY.toInt() + 3, before.height) > 1000)
    }

    @Test
    fun aFingerTakesTheWholeLineAndAPenOnlyTheGrip() {
        open(line(6) + 12f)
        val (x, y) = room.grip.x to lineY
        val left = h.sx(0f) + 16f
        for ((kind, at, takes) in listOf(
            Triple(PointerKind.FINGER, x to y, true),
            Triple(PointerKind.FINGER, x + 24f to y - 24f, true),
            Triple(PointerKind.FINGER, x + 26f to y, false),
            Triple(PointerKind.FINGER, left + 1f to y + 23f, true),
            Triple(PointerKind.FINGER, h.sx(200f) to y - 23f, true),
            Triple(PointerKind.FINGER, h.sx(200f) to y - 26f, false),
            Triple(PointerKind.FINGER, left - 2f to y, false),
            Triple(PointerKind.STYLUS, x to y, true),
            Triple(PointerKind.STYLUS, x + 21f to y, true),
            Triple(PointerKind.STYLUS, x + 23f to y, false),
            Triple(PointerKind.STYLUS, h.sx(200f) to y, false),
            Triple(PointerKind.PALM, x to y, false),
        )) {
            assertEquals("$kind at $at", takes, take(at.first, at.second, kind))
            if (takes) guests.end(at.first, at.second, 0f, 0f, tap = true, cancelled = false)
        }
        assertFalse("a mere touch changes nothing", c.history.canUndo)
        assertTrue(felt.isEmpty())
    }

    @Test
    fun whileItIsPulledTheLinesRestOnPrintedLinesAndThePageDoesNotChange() {
        shorter()
        open(line(6) + 12f)
        val y = lineAt
        val revision = revision()
        val x = room.grip.x
        val from = lineY
        assertTrue(take())
        fun shown(steps: Float): Float {
            guests.move(x, from + steps * STEP * c.viewport.scale)
            frame()
            return (lineAt - y) / STEP
        }
        assertEquals(0f, shown(0.24f), 0.01f)
        assertFalse("nothing to say yet", pill.isShown)
        assertEquals(0.5f, shown(0.5f), 0.01f)
        assertEquals(1f, shown(0.8f), 0.01f)
        assertEquals("+1 Zeile", pill.text)
        assertEquals(1f, shown(1.25f), 0.01f)
        assertEquals(2f, shown(1.95f), 0.01f)
        assertEquals("+2 Zeilen", pill.text)
        assertNull(pill.more)
        assertEquals(listOf(Tick.SNAP, Tick.SNAP), felt)
        assertEquals("the page is the same", revision, revision())
        assertFalse(c.history.canUndo)
        // everything below hangs on the finger, everything above stays
        val picture = screen()
        val plain = h.renderPages()
        val gap = h.sy(line(6) + 9f).toInt()..h.sy(line(8)).toInt()
        assertEquals("room", 0, ink(picture, gap.first, lineY.toInt() - 3))
        assertEquals(ink(plain, 0, gap.first), ink(picture, 0, gap.first))
        assertTrue(ink(picture, gap.last, picture.height) > 1000)
        guests.move(x, from + 2f)
        guests.end(x, from + 2f, 0f, 0f, tap = false, cancelled = true)
        settle()
        assertEquals("the hand only lay there: everything is where it was", y, lineAt, 0.01f)
        assertFalse(c.history.canUndo)
        assertFalse(pill.isShown)
    }

    @Test
    fun whatThePenFindsPulledStays() {
        shorter()
        open(line(6) + 12f)
        val was = top(7, 9)
        pull(2 * STEP)
        assertEquals("+2 Zeilen", pill.text)
        // the finger is still on the grip when the pen writes into the gap
        guests.end(room.grip.x, at, 0f, 0f, tap = false, cancelled = true)
        guests.onStrokeStarting(h.slot())
        settle()
        assertEquals(was + 2 * STEP, top(7, 9), 0.05f)
        assertTrue("one step", c.history.canUndo)
        assertFalse("the line goes with the first stroke", room.grip.isShown)
        c.undo()
        assertEquals(was, top(7, 9), 0f)
    }

    @Test
    fun lettingGoMakesTheRoomInOneStep() {
        shorter()
        val all = count()
        open(line(6) + 12f)
        val y = lineAt
        val was = top(7, 9)
        val above = top(4, 6)
        pull(2 * STEP)
        letGo(300f)
        assertTrue(c.history.canUndo)
        assertEquals("the data first", was + 2 * STEP, top(7, 9), 0.05f)
        assertEquals(above, top(4, 6), 0.001f)
        assertEquals(Tick.SOFT, felt.last())
        assertEquals("+2 Zeilen", room.grip.value)
        settle()
        assertEquals("the line stays and can be pulled again", y + 2 * STEP, lineAt, 0.02f)
        assertTrue(pill.isShown)
        val held = screen()
        pull(STEP)
        assertEquals("+1 Zeile", pill.text)
        letGo()
        settle()
        assertEquals(was + 3 * STEP, top(7, 9), 0.05f)
        // closed: the tiles show the same again
        room.close()
        settle()
        assertFalse(room.grip.isShown)
        assertTrue(guests.isEmpty)
        val after = screen()
        assertFalse("nothing floats above the page any more", room.isSeen)
        assertTrue(ink(after, h.sy(line(10) - 6f).toInt(), after.height) > 1000)
        c.undo()
        h.idle()
        assertEquals("one step for each time it was let go", was + 2 * STEP, top(7, 9), 0.05f)
        assertTrue("within half a pixel of what was seen above the page", different(held, screen(), h.sy(line(8)).toInt(), 700, tolerance = 160) < 60)
        c.undo()
        h.idle()
        assertEquals(was, top(7, 9), 0.05f)
        assertFalse(c.history.canUndo)
        assertEquals(all, count())
    }

    @Test
    fun backAtItsPlaceNothingIsWritten() {
        open(line(6) + 12f)
        val revision = revision()
        pull(1.4f * STEP)
        guests.move(room.grip.x, lineY - 1.3f * STEP * c.viewport.scale)
        frame()
        at = lineY
        letGo()
        settle()
        assertEquals(revision, revision())
        assertFalse(c.history.canUndo)
        assertFalse(Tick.SOFT in felt)
        assertFalse(pill.isShown)
        assertNull(room.grip.value)
    }

    @Test
    fun itSpringsToItsLineWithTheSpeedOfTheFinger() {
        shorter()
        open(line(6) + 12f)
        val y = lineAt
        pull(1.6f * STEP)
        val from = lineAt
        letGo(400f)
        val way = ArrayList<Float>()
        while (frame()) way += (lineAt - y) / STEP
        assertEquals("it starts where it was", (from - y) / STEP, way.first(), 0.35f)
        assertEquals(2f, way.last(), 0.02f)
        assertTrue("a spring, not a jump: $way", way.size in 12..60)
        assertTrue("hardly beyond its line: $way", way.max() < 2.2f)
        for (i in 1 until way.size) assertTrue("$way", abs(way[i] - way[i - 1]) < 0.35f)
    }

    @Test
    fun nothingAsksForFramesWhileNothingMoves() {
        open(line(6) + 12f)
        pull(1.5f * STEP)
        waitUntil(message = "what follows the finger") { !frame() }
        redraws = 0
        repeat(10) { assertFalse("held still", frame()) }
        assertEquals(0, redraws)
        letGo()
        settle()
        redraws = 0
        repeat(10) { assertFalse("at rest", frame()) }
        assertEquals(0, redraws)
    }

    @Test
    fun itCannotBeClosedOverTheTextAbove() {
        // a gap of a line lies above row 7
        open(line(7) - 14f)
        val y = lineAt
        pull(-9 * STEP, parts = 40)
        assertTrue("somewhere up to the text", lineAt <= y)
        assertEquals(1, felt.count { it == Tick.REJECT })
        val shown = lineAt
        letGo(-2000f)
        settle()
        assertEquals(shown, lineAt, 0.05f)
        assertTrue("nothing lies in something else", top(7) >= top(6))
    }

    // ---------------------------------------------------------------- to a new page

    private fun overflow() {
        view(1.2f, 320f)
        open(line(19) - 1.5f)
        pull(3 * STEP, parts = 12)
    }

    @Test
    fun whatNoLongerFitsIsPaleAndGoesToANewPage() {
        val top27 = top(27)
        val top20 = top(20)
        overflow()
        assertEquals("+3 Zeilen", pill.text)
        assertEquals("2 auf neue Seite", pill.more)
        assertEquals(1, felt.count { it == Tick.THRESHOLD })
        assertEquals("nothing is written before it is let go", 1, c.pages.value.size)
        letGo()
        waitUntil(message = "the new page") { room.isIdle && steps.size == 1 }
        settle()
        assertEquals(Tick.SOFT, felt.last())
        assertEquals("+3 Zeilen · 2 auf neue Seite", room.grip.value)
        assertEquals(2, c.pages.value.size)
        assertEquals("one step, and it is not one of the engine alone", steps.single().source, h.slot().id)
        assertFalse(c.history.canUndo)
        assertEquals(everything - ids(27, 28).size, count())
        assertEquals(ids(27, 28).size, count(1))
        assertEquals(top20 + 3 * STEP, top(20), 0.05f)
        val step = steps.single()
        assertEquals("on the first and second line", top27 - 27 * STEP, top(page = h.slot(1).engine!!.handle, ids = step.copies), 0.05f)
        assertEquals("2 Zeilen auf Seite 2", said.single())
        assertFalse("the line goes at once", room.grip.isShown)
        assertTrue("what it said can still be read", pill.isShown)
        c.onViewportChanged()
        room.reposition()
        assertFalse("until something else happens", pill.isShown)
        // both pages come from their tiles again
        screen()
        assertFalse(room.isSeen)
        assertEquals(0f, room.shiftOf(h.slot(1)), 0f)
        assertFalse(room.pagesMove)

        // "Anzeigen" glides to them
        assertTrue(h.sy(line(3), 1) > 720f)
        showIt!!()
        h.settle()
        assertTrue("${h.sy(line(3), 1)}", h.sy(line(3), 1) in 90f..300f)
        view(1.2f, 320f)

        var done: RoomResult? = null
        room.step(step, undo = true) { done = it }
        waitUntil(message = "undone") { done == RoomResult.DONE && room.isIdle && c.pages.value.size == 1 }
        settle()
        assertEquals(everything, count())
        assertEquals(top27, top(27), 0.05f)
        assertEquals(top20, top(20), 0.05f)
        screen()
        assertFalse(room.isSeen)

        room.step(step, undo = false) { done = null }
        waitUntil(message = "done again") { done == null && room.isIdle && c.pages.value.size == 2 }
        settle()
        assertEquals(ids(27, 28).size, count(1))
        assertEquals(everything - ids(27, 28).size, count())
    }

    @Test
    fun theNewPageOpensItsPlace() {
        runBlocking { app.pages.addPage(docId, 1) }
        waitUntil(message = "a page behind it") { c.slots.size == 2 && c.slots[1].engine != null }
        val behind = c.slots[1]
        view(1.2f, 320f)
        open(line(19) - 1.5f)
        pull(3 * STEP, parts = 12)
        val y = c.toScreenY(behind, 0f)
        letGo()
        waitUntil(message = "the page is in the document") { c.slots.size == 3 }
        // where it was until its lines are safe
        assertSame(behind, c.slots[2])
        val seen = ArrayList<Float>()
        fun seen() = c.toScreenY(behind, 0f) + room.shiftOf(behind) * c.viewport.scale
        if (room.hides(c.slots[1])) assertEquals(y, seen(), 0.01f)
        waitUntil(message = "written") { room.isIdle }
        seen += seen()
        while (frame()) seen += seen()
        val size = (842f + c.viewport.layout.gap) * c.viewport.scale
        assertEquals(y, seen.first(), 0.01f)
        assertEquals("one page further down", y + size, seen.last(), 0.5f)
        for (i in 1 until seen.size) assertTrue("it never goes back: $seen", seen[i] >= seen[i - 1] - 6f)
        assertFalse(room.hides(c.slots[1]))
        assertFalse(room.pagesMove)
    }

    /** The view holds on to the page in its middle when a page comes or goes. That may be the one behind. */
    @Test
    fun whateverIsInTheMiddleNothingJumps() {
        repeat(3) { runBlocking { app.pages.addPage(docId, 1) } }
        waitUntil(message = "pages behind it") { c.slots.size == 4 && c.slots[1].engine != null }
        val behind = c.slots[1]
        val size = (842f + c.viewport.layout.gap) * SMALL
        fun seen() = c.toScreenY(behind, 0f) + room.shiftOf(behind) * c.viewport.scale
        view(SMALL, 520f)
        assertEquals(1, c.viewport.centerPage())
        open(line(19) - 1.5f)
        pull(3 * STEP, parts = 12)
        val here = h.sy(0f)
        val there = seen()
        letGo()
        waitUntil(message = "the page is in the document") { c.slots.size == 5 }
        // as the canvas does it when its pages have changed
        room.reposition()
        assertEquals(here, h.sy(0f), 0.5f)
        assertEquals(there, seen(), 0.5f)
        waitUntil(message = "written") { steps.size == 1 && room.isIdle }
        settle()
        assertEquals(here, h.sy(0f), 0.5f)
        assertEquals(there + size, seen(), 0.5f)

        var done: RoomResult? = null
        room.step(steps.single(), undo = true) { done = it }
        waitUntil(message = "undone") { done == RoomResult.DONE && c.slots.size == 4 }
        room.reposition()
        assertEquals(here, h.sy(0f), 0.5f)
        waitUntil(message = "undone") { room.isIdle }
        settle()
        assertEquals(here, h.sy(0f), 0.5f)
        assertEquals(there, seen(), 0.5f)

        // he scrolls on while the lines are written: what he sees stays, whether the canvas has
        // already said that there is a new page when they are written or not
        for (saysSo in listOf(true, false)) {
            view(SMALL, 520f)
            open(line(19) - 1.5f)
            pull(3 * STEP, parts = 12)
            letGo()
            c.viewport.ty -= 700f
            c.onViewportChanged()
            room.reposition()
            val now = seen()
            if (saysSo) {
                waitUntil(message = "the page is in the document") { c.slots.size == 5 }
                room.reposition()
                assertEquals(now, seen(), 0.5f)
            }
            waitUntil(message = "written") { steps.size == 2 && room.isIdle }
            settle()
            assertEquals(now, seen(), 0.5f)
            assertFalse(room.pagesMove)
            done = null
            room.step(steps.removeAt(1), undo = true) { done = it }
            waitUntil(message = "undone") { done == RoomResult.DONE && c.slots.size == 4 && room.isIdle }
            settle()
        }
    }

    /** The pen lands while the pages glide to their places: none of them moves under it. */
    @Test
    fun underThePenNoPageMoves() {
        runBlocking { app.pages.addPage(docId, 1) }
        waitUntil(message = "a page behind it") { c.slots.size == 2 && c.slots[1].engine != null }
        val behind = c.slots[1]
        val size = (842f + c.viewport.layout.gap) * SMALL
        view(SMALL, 320f)
        open(line(19) - 1.5f)
        pull(3 * STEP, parts = 12)
        letGo()
        // it is written on before the new page is safe
        room.hold(true)
        /** The page that is seen at a height of the screen. */
        fun at(y: Float) = c.slotAt(c.viewport.docX(h.sx(100f)), room.inLayout(c.viewport.docY(y)))
        fun seen(y: Float) = c.toScreenY(behind, y) + room.shiftOf(behind) * c.viewport.scale
        waitUntil(message = "the page is in the document") { c.slots.size == 3 }
        if (room.hides(c.slots[1])) {
            assertSame("what is seen there is the old page", behind, at(seen(100f)))
            assertSame(h.slot(), at(h.sy(800f)))
        }
        val y = seen(100f)
        waitUntil(message = "written") { room.isIdle }
        repeat(20) { frame() }
        assertEquals("it waits", y, seen(100f), 0.01f)
        assertSame(behind, at(y))
        room.hold(false)
        repeat(3) { frame() }
        assertTrue("then it goes", seen(100f) > y + 2f)
        assertTrue(seen(100f) < y + 0.9f * size)
        assertSame(behind, at(seen(100f)))
        assertSame("the new page is where it was", c.slots[1], at(c.toScreenY(c.slots[1], 20f)))
        // the next stroke finds it at its place
        room.hold(true)
        assertEquals(y + size, seen(100f), 0.5f)
        val there = seen(100f)
        repeat(60) { frame(8) }
        assertEquals(there, seen(100f), 0f)
        assertFalse(room.pagesMove)
        room.hold(false)
        settle()

        var done: RoomResult? = null
        room.step(steps.single(), undo = true) { done = it }
        waitUntil(message = "undone") { done == RoomResult.DONE && room.isIdle && c.slots.size == 2 }
        repeat(2) { frame() }
        assertTrue("it glides back", room.shiftOf(behind) > 0f)
        room.hold(true)
        assertEquals(y, seen(100f), 0.5f)
        assertSame(behind, at(seen(100f)))
        repeat(40) { frame(8) }
        assertEquals(y, seen(100f), 0.5f)
        room.hold(false)
    }

    /** The main thread may be so late that the pictures are there before it has asked for them to the end. */
    @Test
    fun itCanBePulledHoweverFastItsPicturesAre() {
        val worker = RoomInk.worker
        RoomInk.worker = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) = block.run()
        }
        try {
            view(1.2f, 480f)
            open(line(19) - 1.5f)
            pull(3 * STEP)
            assertEquals("+3 Zeilen", pill.text)
        } finally {
            RoomInk.worker = worker
        }
    }

    @Test
    fun whenTheLinesAreInViewNothingIsSaid() {
        runBlocking { app.pages.addPage(docId, 1) }
        waitUntil(message = "a page behind it") { c.slots.size == 2 }
        view(1.2f, 480f)
        open(line(19) - 1.5f)
        pull(3 * STEP, parts = 12)
        letGo()
        waitUntil(message = "the new page") { steps.size == 1 && room.isIdle }
        settle()
        assertEquals(emptyList<String>(), said)
    }

    @Test
    fun whatCannotBeSavedSpringsBack() {
        val was = top(20)
        overflow()
        val source = h.handle
        disk.full = { it != source }
        letGo()
        waitUntil(message = "given up") { said.isNotEmpty() && room.isIdle }
        settle()
        assertEquals("Konnte nicht gespeichert werden, nichts wurde verschoben", said.single())
        assertEquals(everything, count())
        assertEquals(was, top(20), 0f)
        assertEquals(1, c.pages.value.size)
        assertTrue(steps.isEmpty())
        assertFalse(pill.isShown)
        assertFalse(Tick.SOFT in felt)
        assertTrue("the line is still there", room.grip.isShown)
        disk.full = { false }
        pull(3 * STEP, parts = 12)
        letGo()
        waitUntil(message = "the new page") { steps.size == 1 && room.isIdle }
    }

    @Test
    fun undoWaitsUntilTheLinesAreSafe() {
        overflow()
        letGo()
        var later = 0
        assertTrue(room.defer(undo = true) { later++ })
        assertEquals(0, later)
        waitUntil(message = "written") { room.isIdle }
        h.idle()
        assertEquals(1, later)
        assertFalse(room.defer(undo = true) { later++ })
        assertEquals(1, later)
    }

    // ---------------------------------------------------------------- it goes

    @Test
    fun itGoesWithWhateverElseBegins() {
        repeat(2) { runBlocking { app.pages.addPage(docId) } }
        waitUntil(message = "pages behind it") { c.slots.size == 3 }
        val ways = linkedMapOf<String, () -> Unit>(
            "a tap beside it" to { assertTrue(guests.onTapBeside(h.sx(100f), h.sy(100f))) },
            "the pen writes elsewhere" to { assertTrue("a mere tap leaves no dot", guests.onStrokeStarting(h.slot())) },
            "another tool" to { room.close(atOnce = true) },
            "the page changes" to {
                val d = FloatArray(4)
                NativeEngine.spreadApply(h.handle, LongArray(0), 0f, ids(26), d)
                c.applied(h.slot(), d, 1)
            },
            "something is selected" to { select(9) },
            "the page is out of view" to { view(1.2f, 2 * 860f) },
            "the page is gone" to { guests.onPageGone(h.slot().id) },
            "done" to { room.grip.onDone() },
        )
        for ((name, end) in ways) {
            view(1.2f, 0f)
            open(line(6) + 12f)
            end()
            screen()
            settle()
            assertFalse(name, room.grip.isShown)
            assertTrue(name, guests.isEmpty)
            screen()
            assertFalse(name, room.isSeen)
            assertFalse("$name: the next tap is a tap", guests.onTapBeside(0f, 0f))
            c.selectionState.clear()
        }
    }

    @Test
    fun whatWasPulledStaysWhenThePenIsAlreadyWriting() {
        open(line(6) + 12f)
        val was = top(7)
        pull(2 * STEP)
        letGo()
        frame()
        frame()
        guests.onStrokeStarting(h.slot())
        settle()
        screen()
        assertEquals(was + 2 * STEP, top(7), 0.05f)
        assertFalse(room.isSeen)
    }

    // ---------------------------------------------------------------- where there is something to pull

    @Test
    fun theRowIsThereOnlyWhereSomethingLiesBelow() {
        fun there(look: () -> Unit): Boolean {
            look()
            h.advance(50)
            repeat(20) { Thread.sleep(5); h.idle() }
            return room.canOpen
        }
        assertTrue(there { room.look(h.sx(300f), h.sy(line(5))) })
        assertFalse("below the last line", there { room.look(h.sx(300f), h.sy(line(29))) })
        assertFalse("beside the page", there { room.look(5f, h.sy(300f)) })
        assertTrue("the middle of what is seen of the page", there { room.look() })
        select(20)
        assertTrue("above what is selected", there { room.look() })
        assertTrue(room.open())
        rest()
        assertNull("the selection has gone", c.selectionState.slot)
        assertTrue("$lineAt", lineAt > line(18) && lineAt < line(20))
        assertTrue("the menu that was open is still fading", room.canOpen)
        assertFalse("but its row does nothing twice", room.open())
        room.close()
        settle()
    }

    @Test
    fun aMenuWaitsForItsLastRow() {
        val answers = ArrayList<Boolean>()
        fun ask(y: Float) {
            room.look(h.sx(300f), h.sy(y))
            c.scope.launch { answers += room.looked() }
        }
        ask(line(5))
        waitUntil(message = "an answer") { answers.size == 1 }
        ask(line(29))
        waitUntil(message = "an answer") { answers.size == 2 }
        assertEquals(listOf(true, false), answers)
    }

    // ---------------------------------------------------------------- the edge of the window

    @Test
    fun atTheEdgeOfTheWindowThePageMovesOn() {
        view(1.2f, 0f)
        open(line(6) + 12f)
        val x = room.grip.x
        val y = lineY
        assertTrue(take())
        // above the toolbar: the padding ends 12 dp below its upper edge
        val edge = c.viewport.height - 80f + 12f
        var before = c.viewport.ty
        guests.move(x, edge - 49f)
        frame()
        assertEquals("not yet", before, c.viewport.ty, 0f)
        val speeds = listOf(36f, 24f, 0f).map { beside ->
            guests.move(x, edge - beside)
            before = c.viewport.ty
            frame(16)
            (before - c.viewport.ty) / 0.016f
        }
        assertEquals(150f, speeds[0], 1f)
        assertEquals(300f, speeds[1], 1f)
        assertEquals(600f, speeds[2], 1f)
        assertEquals("the lines stay at the finger", edge, lineY, STEP * 0.3f * c.viewport.scale)
        // up to the end
        repeat(200) { frame() }
        val limits = FloatArray(2).also { c.viewport.tyRange(c.viewport.scale, it) }
        assertTrue(c.viewport.ty >= limits[0] - 0.01f)
        assertFalse("then it rests", frame())
        guests.end(x, y, 0f, 0f, tap = false, cancelled = true)
        settle()
    }

    @Test
    fun aLineBesideTheToolbarIsTakenWithoutThePageMoving() {
        view(1.2f, 0f)
        val y = (c.viewport.height - 80f + 12f - 20f - 92f) / 1.2f
        open(y)
        assertTrue("near enough to the edge", lineY > c.viewport.height - 80f + 12f - 48f)
        val before = c.viewport.ty
        assertTrue(take())
        guests.move(room.grip.x, lineY)
        repeat(5) { frame() }
        assertEquals(before, c.viewport.ty, 0f)
        guests.end(0f, 0f, 0f, 0f, tap = false, cancelled = true)
    }

    // ---------------------------------------------------------------- without a finger

    @Test
    fun talkBackPullsByLines() {
        shorter()
        open(line(6) + 12f)
        val was = top(7)
        assertTrue(room.grip.stepsDown >= 20)
        room.grip.onStep(1)
        settle()
        room.grip.onStep(2)
        settle()
        assertEquals("+2 Zeilen", room.grip.value)
        assertEquals(2, room.grip.step)
        assertEquals("not written yet", was, top(7), 0f)
        room.grip.onStep(0)
        settle()
        assertNull(room.grip.value)
        room.grip.onStep(3)
        settle()
        room.grip.onDone()
        settle()
        assertEquals(was + 3 * STEP, top(7), 0.05f)
        assertTrue(c.history.canUndo)
        assertFalse(room.grip.isShown)
    }

    @Test
    fun whatTalkBackHasNotFinishedIsForgottenWhenThePageChanges() {
        shorter()
        val was = top(7)
        c.selectionState.clear()
        val d = FloatArray(4)
        NativeEngine.spreadApply(h.handle, ids(26), 1f, LongArray(0), d)
        c.applied(h.slot(), d, 1)
        open(line(6) + 12f)
        room.grip.onStep(2)
        settle()
        c.undo()
        screen()
        settle()
        assertEquals("only what was undone has changed", was, top(7), 0f)
        assertFalse(c.history.canUndo)
        assertTrue(c.history.canRedo)
        assertFalse(room.grip.isShown)
        screen()
        assertFalse(room.isSeen)
    }

    // ---------------------------------------------------------------- pictures

    /** Pixels that differ between [a] and [b] in the rows from [y0] to [y1]. */
    private fun different(a: Bitmap, b: Bitmap, y0: Int, y1: Int, tolerance: Int = 24): Int {
        var n = 0
        for (y in y0.coerceAtLeast(0) until y1.coerceAtMost(a.height)) for (x in 0 until a.width) {
            val p = a.getPixel(x, y)
            val q = b.getPixel(x, y)
            if (p != q && abs(Color.green(p) - Color.green(q)) > tolerance) n++
        }
        return n
    }

    /** Pixels of ink in the rows from [y0] to [y1]. */
    private fun ink(a: Bitmap, y0: Int, y1: Int): Int {
        var n = 0
        for (y in y0.coerceAtLeast(0) until y1.coerceAtMost(a.height)) for (x in 0 until a.width) if (isDark(a.getPixel(x, y))) n++
        return n
    }

    private class Disk : PageStore.Engine {
        @Volatile var full: (Long) -> Boolean = { false }
        override fun open(path: String): Long = NativeEngine.pageOpen(path)
        override fun close(handle: Long) = NativeEngine.pageClose(handle)
        override fun save(handle: Long): Boolean = if (full(handle)) throw IllegalStateException("no space left") else NativeEngine.pageSave(handle)
        override fun isDirty(handle: Long): Boolean = NativeEngine.pageIsDirty(handle)
        override fun health(handle: Long): Int = NativeEngine.pageHealth(handle)
        override fun resetDamaged(handle: Long): Boolean = NativeEngine.pageResetDamaged(handle)
        override fun log(handle: Long, sync: Boolean) = if (full(handle)) throw IllegalStateException("no space left") else NativeEngine.pageLog(handle, sync)
        override fun draft(handle: Long, id: Long, payload: String?, height: Float) = NativeEngine.pageDraft(handle, id, payload, height)
        override fun recovery(handle: Long): Int = NativeEngine.pageRecovery(handle)
        override fun moveBegin(handle: Long) = NativeEngine.pageMoveBegin(handle)
        override fun moveEnd(handle: Long) = NativeEngine.pageMoveEnd(handle)
        override fun moveDone(handle: Long) = NativeEngine.pageMoveDone(handle)
    }

    private companion object {
        val NOWHERE = Canvas()

        /** The page behind is in view too; the view may be a little smaller still. */
        const val SMALL = 0.8f
    }
}
