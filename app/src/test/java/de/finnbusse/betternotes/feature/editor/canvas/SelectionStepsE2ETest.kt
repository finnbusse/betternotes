package de.finnbusse.betternotes.feature.editor.canvas

import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.core.model.PenConfig
import de.finnbusse.betternotes.core.model.Tool
import de.finnbusse.betternotes.feature.editor.EditorEvent
import de.finnbusse.betternotes.testing.Devices
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.random.Random
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** What is pulled to other pages, among everything else one does: undo and redo lead to every state there was. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = Devices.TABLET)
internal class SelectionStepsE2ETest : SelectionPages() {
    /** A letter N, 60 x 50 pt. */
    private fun write(l: Float, t: Float, index: Int = 0) {
        tools { it.copy(active = Tool.PEN) }
        h.advance(1_500)
        h.stroke(trace(l, t + 50f, l, t, l + 60f, t + 50f, l + 60f, t), index = index)
        rest()
    }

    private fun ids(index: Int) = NativeEngine.elementIds(h.slot(index).engine!!.handle)

    /** Every stroke of a page from the bottom to the top: its colour, and the box around it to half a pt. */
    private fun strokes(ps: PageSlot): List<String> {
        val b = ByteBuffer.wrap(NativeEngine.exportOutlines(c.loadNow(ps)!!.handle, NativeEngine.LAYER_INK)).order(ByteOrder.LITTLE_ENDIAN)
        return List(b.int) {
            val argb = b.int
            val box = floatArrayOf(Float.MAX_VALUE, Float.MAX_VALUE, -Float.MAX_VALUE, -Float.MAX_VALUE)
            repeat(b.int) {
                repeat(b.int) {
                    val px = b.float
                    val py = b.float
                    box[0] = minOf(box[0], px)
                    box[1] = minOf(box[1], py)
                    box[2] = maxOf(box[2], px)
                    box[3] = maxOf(box[3], py)
                }
            }
            hex(argb) + box.joinToString(" ", " at ") { ((it + 0.13f) * 2).roundToInt().toString() }
        }
    }

    /** All the states there were, and in which of them the notebook is. */
    private inner class Steps(private val state: () -> Any) {
        private val all = arrayListOf(state())
        private var at = 0
        private val done = StringBuilder()

        fun did(what: String) {
            done.append(what).append("; ")
            while (all.size > at + 1) all.removeAt(all.size - 1)
            all += state()
            at++
        }

        fun note(what: String) {
            done.append(what).append("; ")
        }

        fun assertRight() = assertEquals("$done", all[at], state())

        /** Up to [steps] steps back, or forward again. */
        fun go(steps: Int, back: Boolean) = repeat(steps) {
            if (if (back) at == 0 else at == all.size - 1) return
            if (back) c.undo() else c.redo()
            rest()
            at += if (back) -1 else 1
            note(if (back) "undo" else "redo")
            assertRight()
        }

        override fun toString() = done.toString()
    }

    /** Some of what is on the page [index], pulled to somewhere on the page [to]. */
    private fun Random.pulled(index: Int, to: Int) {
        val here = ids(index)
        lasso()
        h.advance(20_000)
        select(*here.filter { nextBoolean() }.ifEmpty { listOf(here.first()) }.toLongArray(), index = index)
        take()
        pullTo(to, 150f + nextInt(250), if (to == 0) 600f + nextInt(150) else 100f + nextInt(150), steps = 3)
        h.lift()
    }

    /** The screen as it is, and once every tile was drawn anew. */
    private fun assertTilesAreRight(steps: Steps) {
        sel.clear()
        rest()
        val was = shot()
        for (ps in c.slots) c.tiles.invalidate(ps.slot, -Float.MAX_VALUE, -Float.MAX_VALUE, Float.MAX_VALUE, Float.MAX_VALUE)
        c.invalidate()
        rest()
        val now = shot()
        var n = 0
        for (yy in 0 until was.height step 2) for (xx in 0 until was.width step 2) if (abs(Color.red(was.getPixel(xx, yy)) - Color.red(now.getPixel(xx, yy))) > 60) n++
        assertEquals("pixels of old tiles: $steps", 0, n)
    }

    private fun toAndFro(seed: Int) {
        open(3)
        tools { it.withPen(PenConfig(black, 5f)) }
        lookBetween()
        val random = Random(seed)
        // of each page what is on it, in its order and where it lies
        val steps = Steps { c.slots.associate { it.id to strokes(it) } }
        repeat(32) {
            val i = random.nextInt(2)
            when (random.nextInt(16)) {
                in 0..3 -> {
                    write(50f + random.nextInt(400), if (i == 0) 560f + random.nextInt(200) else 20f + random.nextInt(200), i)
                    steps.did("write on $i")
                }
                in 4..8 -> if (ids(i).isNotEmpty()) {
                    val total = counts().sum()
                    val to = if (random.nextInt(5) == 0) i else 1 - i
                    random.pulled(i, to)
                    // in the moment it was let go
                    if (to != i && random.nextInt(4) == 0) {
                        c.undo()
                        rest()
                        steps.assertRight()
                        c.redo()
                        steps.note("undo and redo at once")
                    }
                    rest()
                    steps.did("from $i to $to")
                    assertEquals("nothing is lost: $steps", total, counts().sum())
                }
                9, 10 -> if (ids(i).isNotEmpty()) {
                    lasso()
                    h.advance(20_000)
                    select(ids(i).random(random), index = i)
                    if (random.nextBoolean()) c.deleteSelection() else c.recolorSelection(0xFF000000.toInt() or random.nextInt(0xFFFFFF))
                    rest()
                    steps.did("changed on $i")
                }
                in 11..13 -> steps.go(1 + random.nextInt(3), back = true)
                14 -> steps.go(1 + random.nextInt(3), back = false)
                else -> assertTilesAreRight(steps)
            }
        }
        steps.go(Int.MAX_VALUE, back = true)
        assertTilesAreRight(steps)
        steps.go(Int.MAX_VALUE, back = false)
        assertTilesAreRight(steps)
    }

    @Test
    fun toAndFro1() = toAndFro(1)

    @Test
    fun toAndFro2() = toAndFro(2)

    @Test
    fun toAndFro3() = toAndFro(3)

    /** Room is made on the pages as well, which adds some, and they change places. */
    private fun withRoom(seed: Int) {
        open(3, template = PaperTemplate.RULED)
        tools { it.withPen(PenConfig(black, 3f)) }
        lookBetween()
        val random = Random(seed)
        // pages without ink do not count: room adds them, and its undo takes them away
        val steps = Steps { c.slots.map(::strokes).filter { it.isNotEmpty() }.sortedBy { it.toString() } }
        repeat(30) {
            lookBetween()
            val i = random.nextInt(2)
            when (random.nextInt(14)) {
                in 0..3 -> {
                    write(60f + random.nextInt(380), (if (i == 0) 560f else 20f) + 25.5f * random.nextInt(9), i)
                    steps.did("write on $i")
                }
                in 4..7 -> if (ids(i).isNotEmpty()) {
                    val total = counts().sum()
                    random.pulled(i, 1 - i)
                    rest()
                    steps.did("from $i to ${1 - i}")
                    assertEquals("nothing is lost: $steps", total, counts().sum())
                    sel.clear()
                }
                8, 9 -> {
                    val before = c.slots.map(::strokes)
                    if (madeRoom(i, 25.5f * (1 + random.nextInt(6))) && c.slots.map(::strokes) != before) steps.did("room on $i")
                }
                10 -> {
                    runBlocking { app.pages.movePage(docId, 0, 1) }
                    h.advance(300)
                    rest()
                    steps.note("the pages change places")
                }
                11, 12 -> steps.go(1 + random.nextInt(3), back = true)
                else -> steps.go(1 + random.nextInt(3), back = false)
            }
        }
        steps.go(Int.MAX_VALUE, back = true)
        steps.go(Int.MAX_VALUE, back = false)
    }

    /** Pulls all that is written on the page [index] down by [by] pt. False when no line opens there. */
    private fun madeRoom(index: Int, by: Float): Boolean {
        val box = FloatArray(4)
        if (!NativeEngine.pageContentBounds(h.slot(index).engine!!.handle, box)) return false
        sel.clear()
        h.advance(500)
        val room = c.makeRoom
        room.look(h.sx(300f, index), h.sy(box[1] - 6f, index))
        val until = System.currentTimeMillis() + 1_500
        while (!room.canOpen && System.currentTimeMillis() < until) h.advance(8)
        if (!room.canOpen || !room.open()) return false
        waitUntil(message = "the line") { h.advance(16); h.renderPages(); room.isIdle }
        val (gx, gy) = room.grip.x to room.grip.y
        if (!c.guests.claim(gx, gy, PointerKind.FINGER)) return false
        val way = by * c.viewport.scale
        for (k in 1..6) {
            c.guests.move(gx, gy + way * k / 6)
            h.advance(16)
        }
        c.guests.end(gx, gy + way, 0f, 0f, tap = false, cancelled = false)
        rest()
        room.close(atOnce = true)
        rest()
        return true
    }

    @Test
    fun withRoom1() = withRoom(1)

    @Test
    fun withRoom2() = withRoom(2)

    @Test
    fun withRoom3() = withRoom(3)

    // ------------------------------------------------------------------ the page it went to is not here any more

    /** The page it went to is in another notebook by now: that step cannot go back. What was written since can, and comes again. */
    @Test
    fun whatWasWrittenSinceStaysWhenThePageHasGoneElsewhere() {
        open(3)
        tools { it.withPen(PenConfig(black, 5f)) }
        lookBetween()
        write(200f, 700f)
        write(300f, 700f)
        lasso()
        h.advance(20_000)
        select(ids(0).first())
        take()
        pullTo(1, 300f, 300f)
        drop()
        sel.clear()
        for (k in 0..2) write(100f + 90f * k, 600f)
        assertEquals(listOf(4, 1, 0), counts())
        val other = runBlocking { app.library.createDocument(DocumentType.NOTEBOOK, "Anderes") }.id
        runBlocking { app.pages.transferPages(docId, listOf(h.slot(1).id), other, move = true) }
        waitUntil(message = "it is there") { h.advance(16); c.slots.size == 2 }
        rest()
        repeat(3) { undo() }
        assertEquals(listOf(1, 0), counts())
        assertTrue("the step before them is still there", c.canUndo.value)
        // it cannot be done: nothing happens but that it is said, and nothing that was written since is lost
        undo()
        assertEquals(listOf(1, 0), counts())
        assertTrue(c.canRedo.value)
        repeat(3) { redo() }
        assertEquals("all of it is there again", listOf(4, 0), counts())
    }

    /** It was taken back, and then the page it had been on goes: it cannot come there again. Redo leaves it where it is. */
    private fun redoWithoutThePage(goes: (String) -> Unit) {
        open(3)
        tools { it.withPen(PenConfig(black, 5f)) }
        lookBetween()
        write(200f, 700f)
        lasso()
        h.advance(20_000)
        select()
        take()
        pullTo(1, 300f, 300f)
        drop()
        sel.clear()
        write(100f, 600f)
        undo()
        undo()
        assertEquals(listOf(1, 0, 0), counts())
        val before = strokes(h.slot(0))
        goes(h.slot(1).id)
        waitUntil(message = "it is gone") { h.advance(16); c.slots.size == 2 }
        rest()
        val messages = ArrayList<String>()
        val listening = c.scope.launch { c.events.collect { if (it is EditorEvent.Message) messages += it.text } }
        repeat(3) { redo() }
        listening.cancel()
        assertEquals("it is where it was", before, strokes(h.slot(0)))
        assertEquals("that is said once", 1, messages.size)
        assertFalse(c.canRedo.value)
        undo()
        assertEquals("the stroke itself can be taken back as ever", listOf(0, 0), counts())
        redo()
        assertEquals(listOf(1, 0), counts())
    }

    @Test
    fun redoWithoutThePageThatIsInAnotherNotebook() {
        val other = runBlocking { app.library.createDocument(DocumentType.NOTEBOOK, "Anderes") }.id
        redoWithoutThePage { page -> runBlocking { app.pages.transferPages(docId, listOf(page), other, move = true) } }
    }

    @Test
    fun redoWithoutThePageThatIsDeleted() = redoWithoutThePage { page -> runBlocking { app.pages.deletePages(docId, listOf(page)) } }

    /** The engine keeps so many steps of a page and no more. All of the ink is somewhere, however many there were since. */
    @Test
    fun moreWasWrittenSinceThanCanBeTakenBack() {
        open(2)
        tools { it.withPen(PenConfig(black, 5f)) }
        lookBetween()
        write(200f, 700f)
        write(100f, 60f, index = 1)
        lasso()
        h.advance(20_000)
        select()
        take()
        pullTo(1, 300f, 300f)
        drop()
        sel.clear()
        for (i in 0..1) repeat(120) { k ->
            val dirty = FloatArray(4)
            val stroke = NativeEngine.strokeBegin(h.slot(i).engine!!.handle, NativeEngine.BRUSH_BALLPOINT, black, 2f, 0f, 0, 5_000L + k)
            NativeEngine.strokeFeed(stroke, floatArrayOf(20f + k * 4f, 500f, 0.5f, 0f, 0f, 22f + k * 4f, 510f, 0.5f, 0f, 20f), 2)
            NativeEngine.strokeEnd(stroke, dirty)
            c.applied(h.slot(i), dirty, 1)
        }
        assertEquals(listOf(120, 122), counts())
        fun all(what: () -> Unit, more: () -> Boolean): Int {
            var n = 0
            while (more()) {
                what()
                h.advance(8)
                waitUntil(message = "done") { h.advance(4); !c.makeRoom.isBusy }
                n++
                assertTrue("it ends", n < 400)
            }
            rest()
            return n
        }
        val back = all(c::undo) { c.canUndo.value }
        assertTrue("$back steps: ${counts()}", back >= 100)
        assertNull(sel.slot)
        all(c::redo) { c.canRedo.value }
        assertEquals("nothing is lost: ${counts()}", 242, counts().sum())
    }
}
