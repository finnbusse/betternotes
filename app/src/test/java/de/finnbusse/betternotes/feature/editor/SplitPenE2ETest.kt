package de.finnbusse.betternotes.feature.editor

import android.graphics.Color
import android.os.Looper
import android.view.MotionEvent
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.core.data.db.DocumentEntity
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.feature.editor.canvas.CanvasHostView
import de.finnbusse.betternotes.testing.Devices
import java.time.Duration
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The other hand changes what lies in the halves while the pen writes, or just before it does. */
internal abstract class SplitPenBase(motion: Float) : SplitTouchBase(motion) {
    protected lateinit var c: DocumentEntity

    /** "Mechanik" alone, or with "Vokabeln" beside it when it is to be [two]; "Chemie" is a tab as well. */
    protected fun begin(two: Boolean = true) {
        open(SplitViewState()) {
            c = notebook("Chemie", PaperTemplate.DOTTED)
            runBlocking { app.library.openTab(c.id) }
        }
        if (!two) return
        act { open(b.id) }
        rest()
        act { activate(SplitSide.START) }
        rest()
    }

    protected fun tap(title: String) = compose.runOnUiThread { tab(title).fetchSemanticsNode().config[SemanticsActions.OnClick].action!!() }

    protected fun put(title: String, label: Int) = compose.runOnUiThread {
        tab(title).fetchSemanticsNode().config.getOrNull(SemanticsActions.CustomActions).orEmpty().first { it.label == text(label) }.action()
    }

    protected fun divider(label: Int) = compose.runOnUiThread {
        compose.onNodeWithTag(SPLIT_DIVIDER_TAG).fetchSemanticsNode().config[SemanticsActions.CustomActions].first { it.label == text(label) }.action()
    }

    /** How much ink the first page of [docId] has, and from where to where it reaches; also when nobody shows it. */
    protected fun ink(docId: String): Pair<Int, FloatArray> {
        val page = runBlocking { app.pages.getFirstPage(docId)!!.id }
        val open = app.pageStore.acquire(docId, page)
        val bounds = FloatArray(4)
        NativeEngine.pageContentBounds(open.handle, bounds)
        return (NativeEngine.pageElementCount(open.handle, NativeEngine.KIND_ALL) to bounds).also { app.pageStore.release(open) }
    }

    /**
     * A straight stroke over the page of [view] with a frame after every sample; [meanwhile] happens
     * when a third of it is there. All of it has to be on that page, and straight: the page has not
     * moved under the pen.
     */
    protected fun write(view: CanvasHostView, meanwhile: () -> Unit) {
        val controller = view.controller
        val slot = controller.slots[0]
        val place = placeOf(view)
        val y = place.top + controller.toScreenY(slot, 300f)
        val from = place.left + controller.toScreenX(slot, 120f)
        val to = place.left + controller.toScreenX(slot, 460f)
        touch(MotionEvent.ACTION_DOWN, from, y, MotionEvent.TOOL_TYPE_STYLUS)
        frame()
        for (i in 1..60) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(8))
            touch(MotionEvent.ACTION_MOVE, from + (to - from) * i / 60f, y, MotionEvent.TOOL_TYPE_STYLUS)
            frame()
            if (i == 20) meanwhile()
        }
        touch(MotionEvent.ACTION_UP, to, y, MotionEvent.TOOL_TYPE_STYLUS)
        pause(1000)
        rest()
        val (count, bounds) = ink(controller.docId)
        val seen = bounds.toList().toString()
        assertEquals("one stroke", 1, count)
        assertEquals("its beginning: $seen", 120f, bounds[0], 6f)
        assertEquals("its end: $seen", 460f, bounds[2], 6f)
        assertEquals("straight: $seen", 0f, bounds[3] - bounds[1], 14f)
    }

    /** A letter: a short stroke that begins at ([x], [y]) of the window. [seen] is looked at once the pen is down. */
    protected fun letter(x: Float, y: Float, seen: () -> Unit = {}) {
        touch(MotionEvent.ACTION_DOWN, x, y, MotionEvent.TOOL_TYPE_STYLUS)
        frame()
        seen()
        for (i in 1..8) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
            touch(MotionEvent.ACTION_MOVE, x + 5 * i, y, MotionEvent.TOOL_TYPE_STYLUS)
            frame()
        }
        touch(MotionEvent.ACTION_UP, x + 40, y, MotionEvent.TOOL_TYPE_STYLUS)
    }

    /** Also what waits for a while without asking for frames goes on meanwhile. */
    protected fun pause(ms: Int) = repeat(ms / 16) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
        frame()
    }
}

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "de-${Devices.TABLET}")
internal class SplitPenE2ETest : SplitPenBase(motion = 1f) {
    @Test
    fun anotherTabInsteadOfTheOnlyNotebook() {
        begin(two = false)
        write(of(a.id)!!) { tap("Chemie") }
        assertEquals("the tab was an answer all the same", listOf(c.id), canvases().map { it.controller.docId })
    }

    @Test
    fun anotherTabInTheHalf() {
        begin()
        write(of(a.id)!!) { tap("Chemie") }
        assertEquals(listOf(c.id, b.id), canvases().map { it.controller.docId })
    }

    @Test
    fun anotherTabInTheOtherHalf() {
        begin()
        write(of(a.id)!!) { put("Chemie", R.string.editor_split_open_right) }
        assertEquals(listOf(a.id, c.id), canvases().map { it.controller.docId })
    }

    @Test
    fun theHalfIsClosed() {
        begin()
        write(of(a.id)!!) { divider(R.string.editor_split_only_right_hint) }
        assertEquals(listOf(b.id), canvases().map { it.controller.docId })
    }

    @Test
    fun theHalfAsksForAnotherNotebook() {
        begin()
        write(of(a.id)!!) { act { choose(SplitSide.START) } }
        assertEquals(SplitSide.START, split.choosing)
    }

    /** How many points of the band ([top] to [bottom]) in the left half are as dark as ink. */
    private fun darkPoints(top: Int, bottom: Int): Int = shot().let { picture ->
        var dark = 0
        for (x in 150 until 420 step 2) for (y in top until bottom) if (Color.green(picture.getPixel(x, y)) < 120) dark++
        picture.recycle()
        dark
    }

    /**
     * Another tab fades in; the pen does not wait for that. From its first point on the page it writes
     * on is the page one sees, and nothing of the one before shines through.
     */
    @Test
    fun thePenComesWhileAnotherNotebookFadesIn() {
        begin()
        write(of(a.id)!!, line(200f)) { frame() }
        rest()
        val view = of(a.id)!!
        val y = (placeOf(view).top + view.controller.run { toScreenY(slots[0], 200f) }).toInt()
        assertTrue("the ink of the first notebook", darkPoints(y - 6, y + 6) > 100)
        for ((round, frames) in listOf(1, 3, 6).withIndex()) {
            tap("Chemie")
            frame()
            waitUntil(message = "its page") { frame(); of(c.id)?.controller?.slots?.isNotEmpty() == true }
            frame(frames)
            letter(200f, y + 200f + 30f * round) { assertEquals("$frames frames after the tap", 0, darkPoints(y - 6, y + 6)) }
            rest()
            assertEquals("the ink is where one saw it", round + 1, ink(c.id).first)
            assertEquals(1, ink(a.id).first)
            tap("Mechanik")
            rest()
        }
    }

    /** The other half goes out at its edge. What is written into it on its way is written, and until then it stays. */
    @Test
    fun aLetterInAHalfThatCloses() {
        begin()
        for ((i, frames) in listOf(2, 6, 10).withIndex()) {
            if (!split.isOpen) act { open(b.id) }
            rest()
            divider(R.string.editor_split_only_left_hint)
            frame(frames)
            val at = placeOf(of(b.id)!!)
            letter((at.left + 60f).coerceAtMost(1200f), 300f + 40f * i) { frame(4) }
            assertEquals("$frames frames after: it stands still under the pen", at, placeOf(of(b.id)!!))
            pause(1000)
            rest()
            assertEquals("$frames frames after", i + 1, ink(b.id).first)
            assertEquals("then it is gone", listOf(a.id), canvases().map { it.controller.docId })
        }
        assertEquals(0, ink(a.id).first)
    }
}

/** The same for whoever has switched animations off: nothing is on its way, but it waits for the pen all the same. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "de-${Devices.TABLET}")
internal class SplitPenWithoutMotionE2ETest : SplitPenBase(motion = 0f) {
    @Test
    fun theHalvesChangePlaces() {
        begin()
        write(of(a.id)!!) { divider(R.string.editor_split_swap) }
        assertEquals(listOf(b.id, a.id), canvases().map { it.controller.docId })
    }

    @Test
    fun theHalfBecomesWider() {
        begin()
        write(of(a.id)!!) { divider(R.string.editor_split_wider) }
        assertEquals(2f / 3f, split.fraction, 0.001f)
        assertTrue(of(a.id)!!.width > 800)
    }

    @Test
    fun theHalfIsClosed() {
        begin()
        write(of(a.id)!!) { divider(R.string.editor_split_only_right_hint) }
        assertEquals(listOf(b.id), canvases().map { it.controller.docId })
    }

    @Test
    fun theOtherHalfIsClosed() {
        begin()
        write(of(a.id)!!) { divider(R.string.editor_split_only_left_hint) }
        assertEquals(1280, canvases().single().width)
    }

    @Test
    fun aNotebookComesBesideIt() {
        begin(two = false)
        write(of(a.id)!!) { put("Chemie", R.string.editor_split_open_left) }
        assertEquals(listOf(c.id, a.id), canvases().map { it.controller.docId })
    }

    @Test
    fun aLetterRightAfterAnotherTab() {
        begin(two = false)
        for ((i, frames) in listOf(0, 1, 2, 4).withIndex()) {
            tap("Chemie")
            frame(frames)
            val into = canvases().last().controller.docId
            letter(400f, 300f + 40f * i)
            pause(1000)
            rest()
            assertEquals("$frames frames after the tap", i + 1, ink(a.id).first + ink(c.id).first)
            assertTrue(into == a.id || into == c.id)
            tap("Mechanik")
            rest()
        }
    }
}
