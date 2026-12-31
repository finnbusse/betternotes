package de.finnbusse.betternotes.feature.editor.canvas

import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.PenConfig
import de.finnbusse.betternotes.core.model.Tool
import de.finnbusse.betternotes.testing.Devices
import de.finnbusse.betternotes.testing.HandLettering
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The pen is quicker than the pages: it goes on while something it has pulled is still on its way, or a page still opens. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = Devices.TABLET)
internal class PenMeanwhileE2ETest : SelectionPages() {
    private fun start(pages: Int) {
        open(pages)
        tools { it.copy(active = Tool.PEN).withPen(PenConfig(0xFF1F1F1F.toInt(), 1.4f)) }
        lookBetween()
    }

    /** Two strokes, 60 x 30 pt. */
    private fun write(l: Float = 200f, t: Float = 700f, index: Int = 0) {
        h.stroke(trace(l, t + 30f, l + 20f, t, l + 40f, t + 30f, l + 60f, t), index = index)
        h.advance(700)
        h.stroke(trace(l, t + 15f, l + 60f, t + 18f), index = index)
        h.advance(20_000)
    }

    /** A word with its baseline at ([wx], [wy]); as many strokes as it has. */
    private fun word(text: String, wx: Float, wy: Float): Int {
        val n = PenHand.write(h.handle, text, wx, wy, SIZE).size
        c.applied(h.slot(), floatArrayOf(wx - 5f, wy - 40f, wx + 120f, wy + 20f), n)
        screen()
        return n
    }

    private fun width(text: String) = HandLettering.width(text, SIZE)

    /** The pen goes along [line] and stays on the glass. */
    private fun draw(line: List<Pt>, index: Int = 0) {
        x = h.sx(line[0].x, index)
        y = h.sy(line[0].y, index)
        h.press(x, y, PointerKind.STYLUS)
        for (p in line.drop(1)) {
            h.advance(8)
            x = h.sx(p.x, index)
            y = h.sy(p.y, index)
            h.slide(x, y)
        }
    }

    /** Around the two strokes, or whatever else lies there, and at rest until it is caught. */
    private fun encircle(l: Float = 185f, t: Float = 685f, r: Float = 275f, b: Float = 745f, index: Int = 0) {
        draw(PenHand.ellipse(l, t, r, b), index)
        h.advance(1_070)
    }

    private fun scribble(l: Float, t: Float, r: Float, b: Float, index: Int) {
        draw(PenHand.scratch(l, r, t, b, glassMmPerPt(c.viewport.scale, c.density)), index)
        h.advance(8)
        h.lift()
        h.idle()
    }

    private fun decided() = waitUntil(message = "it is decided") { h.advance(8); c.gestures.isIdle }

    private fun ids(index: Int = 0) = NativeEngine.elementIds(c.loadNow(h.slot(index))!!.handle).toList()

    /** How many strokes the page [index] has in its file. */
    private fun stored(index: Int): Int {
        val page = NativeEngine.pageOpen(app.files.pageFile(docId, h.slot(index).id).path)
        return NativeEngine.pageElementCount(page, NativeEngine.KIND_ALL).also { NativeEngine.pageClose(page) }
    }

    /** What is pulled has two waits: for its turn, and for the copy to be on the disk. */
    private enum class While { COPYING, SAVING }

    private val commit: RoomCommit get() = MakeRoom::class.java.getDeclaredField("commit").apply { isAccessible = true }.get(c.makeRoom) as RoomCommit

    /** Lets go of what hangs on the pen, and [act] happens while it is on its way; then until all of it lies there. */
    private fun letGo(moment: While, act: () -> Unit) {
        when (moment) {
            While.COPYING -> {
                runBlocking { c.history.turn.lock() }
                try {
                    h.lift()
                    h.advance(250)
                    act()
                } finally {
                    c.history.turn.unlock()
                }
            }
            While.SAVING -> {
                var isDone = false
                commit.fault = { stage ->
                    if (stage == RoomStage.COPIED) {
                        commit.fault = null
                        h.advance(250)
                        act()
                        isDone = true
                    }
                }
                h.lift()
                waitUntil(message = "copied") { h.advance(8); isDone }
            }
        }
        rest()
    }

    // ------------------------------------------------------------------ a page that still opens

    /** A stroke is written on the last page while that opens, and then two are pulled there, which opens it at once. */
    private fun pulledToAPageThatOpens(isLate: Boolean = false, more: () -> Unit) {
        start(pages = 7)
        val gate = CountDownLatch(1)
        val last = h.slot(6)
        c.beforeAcquire = { id ->
            if (id == last.id) {
                gate.await(20, TimeUnit.SECONDS)
                if (isLate) throw IllegalStateException("too late")
            }
        }
        try {
            lookBetween(index = 6)
            waitUntil(message = "the page before it") { h.advance(16); h.slot(5).engine != null }
            write(index = 5)
            h.stroke(trace(120f, 60f, 200f, 100f), index = 6)
            assertTrue("it waits for its page", c.input.holdsPage(last))
            lasso()
            select(index = 5)
            h.advance(20_000)
            take()
            pullTo(6, 300f, 300f)
            assertNull("still opening", last.engine)
            h.lift()
            waitUntil(message = "there") { h.advance(16); last.engine != null }
            more()
        } finally {
            gate.countDown()
            c.beforeAcquire = null
        }
        rest()
        waitUntil(message = "written") { h.advance(16); !c.input.holdsPage(last) }
        assertEquals("the stroke and what was pulled", 3, h.count(index = 6))
        undo()
        undo()
        assertEquals("everything goes the way it came", listOf(2, 0), counts().drop(5))
    }

    @Test
    fun inkThatWaitsForAPageIsWrittenWhenThePullHasOpenedIt() = pulledToAPageThatOpens {}

    @Test
    fun inkThatWaitsForAPageIsWrittenEvenWhenThatFailsToOpenASecondTime() = pulledToAPageThatOpens(isLate = true) {}

    @Test
    fun whoLeavesTheAppHasItOnTheDisk() = pulledToAPageThatOpens {
        val leaving = c.scope.launch { c.flush() }
        waitUntil(message = "saved") { h.advance(16); leaving.isCompleted }
        assertEquals(3, stored(6))
    }

    // ------------------------------------------------------------------ pages far away

    @Test
    fun aPageThatIsReachedBeforeItIsOpenTakesItToo() {
        start(pages = 7)
        write()
        val before = ids()
        encircle()
        assertEquals("both are caught", 2, sel.count)
        val gate = CountDownLatch(1)
        c.beforeAcquire = { gate.await(20, TimeUnit.SECONDS) }
        try {
            // at the lower edge the pages move on
            pull(x, h.view.height - 12f, steps = 12)
            waitUntil(message = "the fifth page") { h.advance(8); (travel.target?.index ?: 0) >= 4 }
            assertNull("not open yet", travel.target!!.engine)
            h.lift()
        } finally {
            gate.countDown()
            c.beforeAcquire = null
        }
        rest()
        assertEquals(listOf(0, 0, 0, 0, 2, 0, 0), counts())
        assertSame(h.slot(4), sel.slot)
        undo()
        assertEquals(before, ids())
        redo()
        assertEquals(listOf(0, 0, 0, 0, 2, 0, 0), counts())
        undo()
        undo()
        assertEquals("then an older stroke, and no line", listOf(1, 0, 0, 0, 0, 0, 0), counts())
    }

    // ------------------------------------------------------------------ the pen loses what it holds

    private fun hangsOverTheNextPage(): FloatArray {
        start(pages = 2)
        write()
        encircle()
        val home = place()
        pull(x, h.sy(150f, 1), steps = 20)
        assertSame(h.slot(1), travel.target)
        return home
    }

    @Test
    fun whatTheSystemTakesOffThePenIsAtHome() {
        val home = hangsOverTheNextPage()
        h.cancel()
        rest()
        assertEquals(listOf(2, 0), counts())
        assertArrayEquals(home, place(), 0.05f)
        assertFalse(c.input.isBusy)
        val before = ids()
        undo()
        assertEquals("the line is ink", listOf(3, 0), counts())
        undo()
        assertEquals("as it was drawn", listOf(3, 0), counts())
        undo()
        assertEquals("and nothing else goes", listOf(2, 0), counts())
        assertEquals(before, ids())
        redo()
        assertEquals(listOf(3, 0), counts())
        redo()
        assertEquals("never twice", listOf(3, 0), counts())
        assertFalse(c.canRedo.value)
    }

    @Test
    fun undoWhileItHangsOnThePenGivesTheLine() {
        hangsOverTheNextPage()
        c.undo()
        h.advance(30)
        pull(x + 30f, y + 60f)
        drop()
        assertEquals("the line is ink, and nothing went", listOf(3, 0), counts())
        assertNull(sel.slot)
        val line = ids().last()
        undo()
        assertEquals("as it was drawn", listOf(3, 0), counts())
        assertEquals("the same line", line, ids().last())
        undo()
        assertEquals(listOf(2, 0), counts())
        assertFalse(line in ids())
    }

    /** The hand that writes lies on the glass all the while. */
    @Test
    fun aPalmChangesNothing() {
        start(pages = 2)
        write()
        val view = c.viewport.scale to h.sy(0f)
        h.touchMajor = 160f
        h.press(h.sx(300f), h.sy(790f), PointerKind.FINGER, id = 1)
        h.advance(40)
        encircle()
        assertEquals("both are caught", 2, sel.count)
        pull(x, h.sy(150f, 1), steps = 20)
        h.lift(id = 0)
        h.advance(60)
        h.lift(id = 1)
        h.touchMajor = 4f
        rest()
        assertEquals("the pages are where they were", view, c.viewport.scale to h.sy(0f))
        assertEquals(listOf(0, 2), counts())
    }

    // ------------------------------------------------------------------ what is still on its way

    /** Two words are pulled over, the second one while the first is being written. */
    private fun twoInARow(moment: While) {
        start(pages = 2)
        val first = word("Kraft", 200f, 740f)
        val second = word("Weg", 330f, 740f)
        encircle(188f, 712f, 212f + width("Kraft"), 752f)
        assertEquals("the first one is caught", first, sel.count)
        pull(x, h.sy(150f, 1), steps = 20)
        letGo(moment) {
            encircle(318f, 712f, 342f + width("Weg"), 757f)
            assertEquals("the second one is caught", second, sel.count)
            pull(x, h.sy(200f, 1), steps = 20)
            h.lift()
        }
        assertEquals(listOf(0, first + second), counts())
        undo()
        assertEquals("the second one goes back first", listOf(second, first), counts())
        undo()
        assertEquals(listOf(first + second, 0), counts())
        redo()
        redo()
        assertEquals(listOf(0, first + second), counts())
    }

    @Test
    fun twoInARowBeforeTheFirstIsCopied() = twoInARow(While.COPYING)

    @Test
    fun twoInARowBeforeTheFirstIsOnTheDisk() = twoInARow(While.SAVING)

    private fun undoneAtOnce(moment: While) {
        start(pages = 2)
        write()
        encircle()
        pull(x, h.sy(150f, 1), steps = 20)
        letGo(moment) { c.undo(); c.undo(); c.redo(); c.redo() }
        assertEquals(listOf(0, 2), counts())
        undo()
        assertEquals(listOf(2, 0), counts())
        undo()
        undo()
        assertEquals(listOf(0, 0), counts())
    }

    @Test
    fun undoneAndRedoneAtOnceBeforeItIsCopied() = undoneAtOnce(While.COPYING)

    @Test
    fun undoneAndRedoneAtOnceBeforeItIsOnTheDisk() = undoneAtOnce(While.SAVING)

    /** Two words lie on each other, and one is pulled away. The other one is scribbled out at once: only that is seen there. */
    private fun scribbledOutWhereItWas(moment: While) {
        start(pages = 2)
        val gone = word("Kraft", 200f, 740f)
        val away = ids()
        val stays = word("Weg", 204f, 742f)
        lasso()
        select(*away.toLongArray())
        h.advance(20_000)
        take()
        pullTo(1, 300f, 300f)
        tools { it.copy(active = Tool.PEN) }
        letGo(moment) { scribble(200f, 727f, 200f + width("Kraft"), 741f, 0) }
        decided()
        rest()
        val now = counts()
        assertEquals("what was pulled lies on the second page", gone, now[1])
        assertTrue("what was scribbled over is gone: $now", now[0] < stays)
        undo()
        assertEquals("it lies under the scribble", listOf(stays + 1, gone), counts())
        undo()
        undo()
        assertEquals("then the pull and the scribble", listOf(gone + stays, 0), counts())
    }

    @Test
    fun scribbledOutWhereItWasBeforeItIsCopied() = scribbledOutWhereItWas(While.COPYING)

    @Test
    fun scribbledOutWhereItWasBeforeItIsOnTheDisk() = scribbledOutWhereItWas(While.SAVING)

    /** What was pulled is scribbled out where it is just landing, as one sees it there. It fades like any ink, and not before it is decided. */
    private fun scribbledOutWhereItLands(moment: While) {
        start(pages = 2)
        val strokes = word("Kraft", 200f, 740f)
        // as it lies on the page: what is pulled is seen a little paler until there is a sharp picture of it
        val word = h.countPixels(shot(), 190f, 700f, 210f + width("Kraft"), 760f, 0, ::isDark)
        encircle(188f, 712f, 212f + width("Kraft"), 752f)
        assertEquals("the word is caught", strokes, sel.count)
        val b = sel.bounds.copyOf()
        val fromX = c.toPageX(h.slot(0), x)
        val fromY = c.toPageY(h.slot(0), y)
        pull(x, h.sy(150f, 1), steps = 20)
        val dx = c.toPageX(h.slot(1), x) - fromX
        val dy = c.toPageY(h.slot(1), y) - fromY
        fun seen() = h.countPixels(shot(), b[0] + dx - 8f, b[1] + dy - 8f, b[2] + dx + 8f, b[3] + dy + 8f, 1, ::isDark)
        letGo(moment) {
            scribble(b[0] + dx - 1f, b[1] + dy + 5f, b[2] + dx + 1f, b[3] + dy - 3f, 1)
            assertTrue("the word and the scribble are seen until it is decided", seen() > word)
        }
        decided()
        rest()
        // it only begins to fade once the tiles are there without it, however long they take
        waitUntil(message = "it has faded") { h.advance(16); !c.effects.isRunning }
        val now = counts()
        // a hook at the end of a letter may stick out
        assertTrue("the word is gone: $now", now[0] == 0 && now[1] <= 2)
        assertTrue("and nobody sees it any more: ${seen()} of $word", seen() < word / 5)
        undo()
        assertEquals("it lies under the scribble", listOf(0, strokes + 1), counts())
        undo()
        undo()
        assertEquals("then the pull and the scribble", listOf(strokes, 0), counts())
        redo()
        redo()
        redo()
        assertEquals(now, counts())
    }

    @Test
    fun scribbledOutWhereItLandsBeforeItIsCopied() = scribbledOutWhereItLands(While.COPYING)

    @Test
    fun scribbledOutWhereItLandsBeforeItIsOnTheDisk() = scribbledOutWhereItLands(While.SAVING)

    private companion object {
        const val SIZE = 13f
    }
}
