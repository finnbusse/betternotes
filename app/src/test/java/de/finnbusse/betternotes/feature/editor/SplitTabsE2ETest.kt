package de.finnbusse.betternotes.feature.editor

import android.graphics.Color
import android.os.Looper
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.testing.Devices
import java.time.Duration
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** A tab that is lifted out of the strip and laid into a half, by finger, pen and mouse, and what does the same without a drag. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "de-${Devices.TABLET}")
internal class SplitTabsE2ETest : SplitTouchBase() {
    private val onTheRight = Offset(960f, 420f)
    private val onTheLeft = Offset(320f, 420f)
    private val inTheBar = Offset(420f, 44f)

    private fun shown() = canvases().map { it.controller.docId }
    private fun order() = runBlocking { app.library.observeTabs().first().sortedBy { it.position }.map { it.docId } }
    private fun menuIsOpen() = compose.onAllNodes(hasText(text(R.string.editor_tab_close))).fetchSemanticsNodes().isNotEmpty()

    @Test
    fun aTabLaidIntoAHalfOpensTheNotebookThere() {
        open(SplitViewState())
        val first = of(a.id)!!
        hold("Vokabeln")
        assertEquals("it has come off", listOf(HapticFeedbackType.LongPress), felt)
        carry(onTheRight)
        frame(60)
        // The page has made room already, and nothing is decided.
        assertEquals(634, first.width)
        assertEquals(0f, placeOf(first).left, 0f)
        assertFalse(split.isSplit)
        assertEquals(1, canvases().size)
        carry(onTheLeft)
        frame(60)
        assertEquals("over the other half it lies on the other side", 646f, placeOf(first).left, 1f)
        carry(onTheRight)
        frame(60)
        assertEquals(listOf(HapticFeedbackType.LongPress) + List(3) { HapticFeedbackType.SegmentTick }, felt)
        release()
        assertEquals(HapticFeedbackType.Confirm, felt.last())
        assertEquals(b.id, split.secondDocId)
        rest()
        assertEquals(listOf(a.id, b.id), shown())
        assertSame("the page that made room is the same sheet", first, of(a.id))
        assertTrue(split.secondActive)
        assertNull("nothing is held any more", split.offer)
        assertEquals("it lies in its half", 646f, placeOf(of(b.id)!!).left, 1f)
    }

    /** Where a page lies already the field lies on its paper, which is white in the dark theme as well. */
    @Test
    fun theFieldIsSeenOnAPage() {
        open(SplitViewState(), dark = true)
        act { open(b.id) }
        rest()
        hold("Vokabeln")
        carry(onTheLeft)
        frame(60)
        val held = shot()
        release()
        rest()
        val laid = shot()
        val line = (500 until 720).count { y -> Color.green(laid.getPixel(200, y)) > 240 && Color.green(held.getPixel(200, y)) < 180 }
        assertTrue("$line", line in 2..4)
    }

    /** Nobody has to wait for the halves: thrown into one, the notebook opens there. */
    @Test
    fun aTabThatIsThrownIntoAHalf() {
        open(SplitViewState())
        hold("Vokabeln")
        carry(onTheRight, steps = 4)
        assertEquals("a finger on its way moves nothing", 1280, of(a.id)!!.width)
        release()
        rest()
        assertEquals(listOf(a.id, b.id), shown())
        assertEquals(634, of(a.id)!!.width)
    }

    @Test
    fun letGoInTheBarItGoesHome() {
        open(SplitViewState())
        val before = order()
        hold("Vokabeln")
        val home = placeOfTab("Vokabeln")
        carry(onTheRight)
        frame(60)
        assertEquals(634, of(a.id)!!.width)
        carry(Offset(home.center.x, home.center.y))
        release()
        rest()
        assertFalse(split.isSplit)
        assertNull(split.offer)
        assertEquals(1280, canvases().single().width)
        assertEquals(before, order())
        assertFalse(HapticFeedbackType.Confirm in felt)
        assertFalse(menuIsOpen())
    }

    /** Whatever way it has gone, at home it is a tab like the others: nothing shines as if it were pressed. */
    @Test
    fun atHomeNothingIsLeftOfIt() {
        open(SplitViewState())
        fun ground() = shot().let { it.getPixel((placeOfTab("Vokabeln").left + 6f).toInt(), placeOfTab("Vokabeln").center.y.toInt()).also { _ -> it.recycle() } }
        val before = ground()
        for (way in listOf(onTheRight, Offset(900f, inTheBar.y))) {
            hold("Vokabeln")
            carry(way)
            frame(40)
            assertNotEquals("its place is empty", before, ground())
            if (way == onTheRight) carry(Offset(900f, inTheBar.y))
            release()
            frame(40)
            assertEquals(before, ground())
        }
    }

    /** Taken away by the system, it has not been let go. */
    @Test
    fun aDragThatIsTakenAwayChangesNothing() {
        open(SplitViewState())
        hold("Vokabeln")
        carry(onTheRight)
        frame(60)
        touch(MotionEvent.ACTION_CANCEL, at.x, at.y)
        rest()
        assertFalse(split.isSplit)
        assertNull(split.offer)
        assertEquals(1280, canvases().single().width)
    }

    /** A step back lets go of the tab, not of the notebook. */
    @Test
    fun backBringsAHeldTabHome() {
        open(SplitViewState())
        hold("Vokabeln")
        carry(onTheRight)
        frame(60)
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        frame(2)
        assertNull(split.offer)
        carry(onTheLeft)
        release()
        rest()
        assertFalse(split.isSplit)
        assertEquals(1280, canvases().single().width)
    }

    @Test
    fun theOwnTabChoosesItsHalfAndTheOtherOneAsks() {
        open(SplitViewState())
        val own = of(a.id)!!
        hold("Mechanik")
        carry(onTheRight)
        frame(60)
        assertEquals(646f, placeOf(own).left, 1f)
        release()
        rest()
        assertEquals(SplitSide.START, split.choosing)
        assertSame(own, canvases().single())
        assertEquals(646f, placeOf(own).left, 1f)
        awaitNode(hasText(text(R.string.editor_chooser_title)))
    }

    /** The other half has it already: they change places, and both keep what they had. */
    @Test
    fun aNotebookThatIsShownChangesSides() {
        open(SplitViewState())
        act { open(b.id) }
        rest()
        val first = of(a.id)!!
        val second = of(b.id)!!
        hold("Mechanik")
        // over its own half nothing would happen, and nothing is shown
        carry(onTheLeft)
        frame(60)
        assertEquals(0f, placeOf(first).left, 0f)
        carry(onTheRight)
        frame(60)
        assertEquals("they lie the other way round while it is held", 0f, placeOf(second).left, 0f)
        assertFalse(split.secondLeads)
        release()
        rest()
        assertTrue(split.secondLeads)
        assertEquals(listOf(b.id, a.id), shown())
        assertSame(first, of(a.id))
        assertSame(second, of(b.id))
        assertFalse("what is let go is what one goes on with", split.secondActive)
    }

    /** A third notebook takes the place of the one it is laid on; what was written there is kept. */
    @Test
    fun aThirdNotebookTakesTheHalfItIsLaidOn() {
        open(SplitViewState()) {
            val c = notebook("Chemie", PaperTemplate.DOTTED)
            runBlocking { app.library.openTab(c.id) }
        }
        act { open(b.id) }
        rest()
        write(of(b.id)!!, line(200f)) { frame() }
        waitUntil(message = "written") { frame(); count(of(b.id)!!) == 1 }
        val stays = of(a.id)!!
        hold("Chemie")
        carry(onTheRight)
        frame(60)
        assertEquals("it is only covered", 2, canvases().size)
        assertEquals(b.id, split.secondDocId)
        release()
        rest()
        assertSame(stays, left())
        assertEquals("Chemie", runBlocking { app.library.getDocument(split.secondDocId!!)!!.title })
        waitUntil(message = "saved and closed") { frame(); !app.pageStore.isDocumentOpen(b.id) }
        act { own = put(b.id, SplitSide.END, own) }
        rest()
        assertEquals("what was written is there", 1, count(of(b.id)!!))
    }

    @Test
    fun heldWithoutMovingItOpensTheMenu() {
        open(SplitViewState())
        hold("Vokabeln")
        assertFalse("one can still pull it", menuIsOpen())
        release()
        rest()
        assertTrue(menuIsOpen())
        assertFalse(split.isSplit)
        assertEquals("a held tab is not tapped", emptyList<String>(), switched)
        compose.onNodeWithText("Links öffnen").performClick()
        rest()
        assertEquals(listOf(b.id, a.id), shown())
        assertFalse(menuIsOpen())
    }

    @Test
    fun aTapSwitchesAsEver() {
        open(SplitViewState())
        val tab = placeOfTab("Vokabeln").center
        touch(MotionEvent.ACTION_DOWN, tab.x, tab.y)
        frame(3)
        touch(MotionEvent.ACTION_UP, tab.x, tab.y)
        rest()
        assertEquals(listOf(b.id), switched)
        assertFalse(split.isSplit)
    }

    @Test
    fun aPenLiftsToo() {
        open(SplitViewState())
        hold("Vokabeln", MotionEvent.TOOL_TYPE_STYLUS)
        carry(onTheLeft, tool = MotionEvent.TOOL_TYPE_STYLUS)
        frame(60)
        release(MotionEvent.TOOL_TYPE_STYLUS)
        rest()
        assertEquals(listOf(b.id, a.id), shown())
        assertEquals("on its way over the page it has not written", 0, count(of(a.id)!!))
    }

    /** A mouse needs no long press: it pulls. */
    @Test
    fun aMousePullsTheTabOffAtOnce() {
        open(SplitViewState())
        val from = placeOfTab("Vokabeln").center
        startAt(from)
        touch(MotionEvent.ACTION_DOWN, from.x, from.y, MotionEvent.TOOL_TYPE_MOUSE)
        frame()
        carry(onTheRight, tool = MotionEvent.TOOL_TYPE_MOUSE)
        frame(60)
        assertEquals(634, of(a.id)!!.width)
        release(MotionEvent.TOOL_TYPE_MOUSE)
        rest()
        assertEquals(listOf(a.id, b.id), shown())
    }

    /** In the bar a held tab changes its place among the others, and the library keeps that. */
    @Test
    fun theOrderOfTheTabs() {
        open(SplitViewState()) {
            val c = notebook("Chemie", PaperTemplate.DOTTED)
            runBlocking { app.library.openTab(c.id) }
        }
        val before = order()
        assertEquals(3, before.size)
        hold("Chemie")
        carry(Offset(placeOfTab("Mechanik").left + 6f, inTheBar.y))
        frame(20)
        release()
        waitUntil(message = "stored") { frame(); order() == listOf(before[2], before[0], before[1]) }
        rest()
        assertTrue(placeOfTab("Chemie").left < placeOfTab("Mechanik").left)
        assertFalse(split.isSplit)
        // taken away in the middle of it, everything stays
        hold("Vokabeln")
        carry(Offset(placeOfTab("Chemie").left + 6f, inTheBar.y))
        frame(5)
        touch(MotionEvent.ACTION_CANCEL, at.x, at.y)
        rest()
        assertEquals(listOf(before[2], before[0], before[1]), order())
        assertTrue(placeOfTab("Chemie").left < placeOfTab("Mechanik").left)
    }

    /** The two names of the halves change places like all other tabs, and the halves go with them. */
    @Test
    fun oneNameIsPulledOverTheOther() {
        open(SplitViewState())
        act { open(b.id) }
        rest()
        val before = order()
        val first = placeOfTab("Mechanik")
        val second = placeOfTab("Vokabeln")
        hold("Mechanik")
        carry(second.center - Offset(12f, 0f))
        frame(5)
        assertFalse("not yet past the middle", split.secondLeads)
        val ticks = felt.size
        carry(second.center + Offset(20f, 0f), steps = 4)
        frame(30)
        assertTrue(split.secondLeads)
        assertEquals("one tick", ticks + 1, felt.size)
        assertTrue(placeOfTab("Vokabeln").left <= first.left + 1f)
        // and back again
        carry(first.center - Offset(20f, 0f), steps = 8)
        frame(30)
        assertFalse(split.secondLeads)
        carry(second.center + Offset(20f, 0f), steps = 8)
        release()
        rest()
        assertEquals(listOf(b.id, a.id), shown())
        assertEquals("the tabs keep the order they have", before, order())
        // taken away in the middle of it, everything is as it was
        hold("Mechanik")
        carry(first.center - Offset(20f, 0f), steps = 8)
        frame(30)
        assertFalse(split.secondLeads)
        touch(MotionEvent.ACTION_CANCEL, at.x, at.y)
        rest()
        assertEquals(listOf(b.id, a.id), shown())
    }

    /** Many tabs: a finger that does not wait moves the strip, and at its ends a held tab does. */
    @Test
    @Config(qualifiers = "de-w840dp-h700dp-land-mdpi")
    fun theStripStillScrolls() {
        open(SplitViewState()) {
            for (title in listOf("Chemie", "Geschichte", "Physik Praktikum", "Informatik", "Deutsch", "Religion")) {
                val doc = notebook(title, PaperTemplate.RULED)
                runBlocking { app.library.openTab(doc.id) }
            }
        }
        val before = placeOfTab("Mechanik").left
        val from = placeOfTab("Chemie").center
        startAt(from)
        touch(MotionEvent.ACTION_DOWN, from.x, from.y)
        frame()
        carry(from - Offset(160f, 0f), steps = 10)
        release()
        frame(40)
        assertTrue("$before", tabs("Mechanik").let { it == null || it.left < before - 100f })
        assertTrue(felt.isEmpty())
        assertFalse(split.isSplit)
    }

    private fun tabs(title: String) = compose.onAllNodes(hasText(title)).fetchSemanticsNodes().firstOrNull()?.boundsInRoot

    /** Whoever cannot drag asks for the half by name. */
    @Test
    fun screenReadersOpenATabInAHalf() {
        open(SplitViewState())
        fun actions(title: String) = tab(title).fetchSemanticsNode().config.getOrNull(SemanticsActions.CustomActions).orEmpty()
        assertEquals(listOf("Links öffnen", "Rechts öffnen"), actions("Vokabeln").map { it.label })
        compose.runOnUiThread { assertTrue(actions("Vokabeln").first().action()) }
        rest()
        assertEquals(listOf(b.id, a.id), shown())
        // where it lies already nothing is offered that would do nothing
        assertEquals(listOf("Nach rechts legen"), actions("Vokabeln").map { it.label })
        assertEquals(listOf("Nach links legen"), actions("Mechanik").map { it.label })
        assertNotNull(tab("Mechanik").fetchSemanticsNode().config.getOrNull(SemanticsActions.OnLongClick))
    }

    @Test
    @Config(qualifiers = "de-w800dp-h1280dp-port-mdpi")
    fun uprightTheHalvesLieAboveAndBelow() {
        open(SplitViewState())
        val first = of(a.id)!!
        hold("Vokabeln")
        carry(Offset(400f, 300f))
        frame(60)
        assertEquals("the page has gone down", 646f, placeOf(first).top, 1f)
        carry(Offset(400f, 1000f))
        frame(60)
        assertEquals(0f, placeOf(first).top, 0f)
        release()
        rest()
        assertEquals(listOf(a.id, b.id), shown())
        assertEquals(646f, placeOf(of(b.id)!!).top, 1f)
        assertEquals(listOf("Nach oben legen"), tab("Vokabeln").fetchSemanticsNode().config.getOrNull(SemanticsActions.CustomActions).orEmpty().map { it.label })
    }

    /** Without room for two notebooks a tab has its menu, at once, and stays where it is. */
    @Test
    @Config(qualifiers = "de-w700dp-h500dp-land-mdpi")
    fun inASmallWindowNothingIsLifted() {
        open(SplitViewState())
        hold("Vokabeln")
        assertTrue(menuIsOpen())
        carry(Offset(500f, 300f))
        release()
        rest()
        assertFalse(split.isSplit)
        assertNull(split.offer)
        assertEquals(0, compose.onAllNodes(hasText("Links öffnen")).fetchSemanticsNodes().size)
        assertEquals(1, canvases().size)
    }

    /** The only tab there is decides nothing by being moved. */
    @Test
    fun theOnlyTabIsNotLifted() {
        open(SplitViewState()) { runBlocking { app.library.closeTab(b.id) } }
        hold("Mechanik")
        assertTrue(menuIsOpen())
        release()
        rest()
        compose.onNodeWithText("Zweites Heft dazu").performClick()
        rest()
        assertEquals(SplitSide.END, split.choosing)
    }

    /** What is still on its way when the editor is touched is there at once: nobody writes under a sheet. */
    @Test
    fun aTouchFindsTheSheetWhereItBelongs() {
        open(SplitViewState())
        hold("Vokabeln")
        carry(onTheRight)
        frame(60)
        release()
        frame(3)
        assertNotNull("the half waits for its card", split.offer)
        touch(MotionEvent.ACTION_DOWN, 300f, 500f, MotionEvent.TOOL_TYPE_STYLUS)
        frame()
        touch(MotionEvent.ACTION_UP, 300f, 500f, MotionEvent.TOOL_TYPE_STYLUS)
        assertNull(split.offer)
        rest()
        assertEquals(listOf(a.id, b.id), shown())
    }

    /** One card at a time: a second finger that rests on another tab lifts nothing, and lets nothing go. */
    @Test
    fun aSecondFingerLiftsNothing() {
        open(SplitViewState()) { notebook("Chemie", PaperTemplate.DOTTED).also { runBlocking { app.library.openTab(it.id) } } }
        val places = linkedMapOf<Int, Offset>()
        var begun = 0L
        fun send(action: Int, id: Int) {
            val ids = places.keys.toList()
            if (action == MotionEvent.ACTION_DOWN) begun = SystemClock.uptimeMillis()
            val props = Array(ids.size) { i -> MotionEvent.PointerProperties().apply { this.id = ids[i]; toolType = MotionEvent.TOOL_TYPE_FINGER } }
            val coords = Array(ids.size) { i -> MotionEvent.PointerCoords().apply { places.getValue(ids[i]).let { x = it.x; y = it.y }; pressure = 0.5f; size = 0.05f } }
            val masked = action or (ids.indexOf(id) shl MotionEvent.ACTION_POINTER_INDEX_SHIFT)
            val e = MotionEvent.obtain(begun, SystemClock.uptimeMillis(), masked, ids.size, props, coords, 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
            compose.runOnUiThread { window.dispatchTouchEvent(e) }
            e.recycle()
        }
        fun step(count: Int) = repeat(count) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
            frame()
        }
        fun go(id: Int, to: Offset) {
            val from = places.getValue(id)
            for (i in 1..16) {
                places[id] = from + (to - from) * (i / 16f)
                send(MotionEvent.ACTION_MOVE, id)
                step(1)
            }
        }
        places[0] = placeOfTab("Vokabeln").center
        send(MotionEvent.ACTION_DOWN, 0)
        step(44)
        places[1] = placeOfTab("Chemie").center
        send(MotionEvent.ACTION_POINTER_DOWN, 1)
        step(44)
        go(0, onTheRight)
        step(20)
        assertEquals("the first one is the one that is held", b.id, split.offer?.docId)
        go(1, onTheLeft)
        step(20)
        assertEquals("and stays it", b.id, split.offer?.docId)
        assertEquals(SplitSide.END, split.offer?.side)
        send(MotionEvent.ACTION_POINTER_UP, 1)
        places.remove(1)
        step(10)
        assertFalse("the second finger has nothing to let go", split.isSplit)
        send(MotionEvent.ACTION_UP, 0)
        rest()
        assertEquals(listOf(a.id, b.id), shown())
    }

    /** Somebody writes: the tab goes home, the pen goes on. */
    @Test
    fun thePenTakesPrecedenceOverAHeldTab() {
        open(SplitViewState())
        hold("Vokabeln")
        carry(onTheRight)
        frame(60)
        val page = of(a.id)!!
        val from = page.controller.run { slots[0].let { Offset(toScreenX(it, 120f), toScreenY(it, 300f)) } }
        val down = SystemClock.uptimeMillis()
        fun pen(action: Int, dx: Float) {
            val props = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_STYLUS })
            val coords = arrayOf(MotionEvent.PointerCoords().apply { x = from.x + dx; y = from.y; pressure = 0.5f; size = 0.05f })
            val e = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, 1, props, coords, 0, 0, 1f, 1f, 0, 0, android.view.InputDevice.SOURCE_STYLUS, 0)
            compose.runOnUiThread { page.dispatchTouchEvent(e) }
            e.recycle()
            frame()
        }
        pen(MotionEvent.ACTION_DOWN, 0f)
        for (i in 1..6) pen(MotionEvent.ACTION_MOVE, i * 15f)
        frame(4)
        assertNull(split.offer)
        pen(MotionEvent.ACTION_UP, 90f)
        release()
        rest()
        assertFalse(split.isSplit)
        assertEquals(1, count(of(a.id)!!))
        waitUntil(message = "the page has the window again once the pen has rested") { frame(); of(a.id)!!.width == 1280 }
    }
}

/** Animations are switched off: everything is where it goes, at once. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = Devices.TABLET)
internal class SplitTabsWithoutMotionE2ETest : SplitTouchBase(motion = 0f) {
    @Test
    fun aTabLaidIntoAHalf() {
        open(SplitViewState())
        hold("Vokabeln")
        carry(Offset(960f, 420f))
        frame(24)
        assertEquals(634, of(a.id)!!.width)
        release()
        rest()
        assertEquals(listOf(a.id, b.id), canvases().map { it.controller.docId })
        assertNull(split.offer)
    }
}
