package de.finnbusse.betternotes.feature.editor

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.runtime.saveable.SaveableStateRegistry
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.core.data.safety.DiskImage
import de.finnbusse.betternotes.core.data.safety.SafeLibrary
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.feature.editor.canvas.CanvasEditorController
import de.finnbusse.betternotes.feature.editor.canvas.MakeRoom
import de.finnbusse.betternotes.feature.editor.canvas.RoomCommit
import de.finnbusse.betternotes.feature.editor.canvas.RoomStage
import de.finnbusse.betternotes.feature.editor.graph.AxisEnd
import de.finnbusse.betternotes.feature.editor.graph.GraphLine
import de.finnbusse.betternotes.feature.editor.graph.KnobValue
import de.finnbusse.betternotes.feature.editor.graph.press
import de.finnbusse.betternotes.feature.editor.graph.seen
import de.finnbusse.betternotes.testing.HandwrittenPage
import de.finnbusse.betternotes.testing.HandwrittenPage.STEP
import de.finnbusse.betternotes.testing.TestApp
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.util.concurrent.CountDownLatch

/**
 * The process ends without another word while one of the three tools is at work, and starts again on
 * what lay on the disk at that moment: every step is there whole or not at all.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = Application::class, qualifiers = "de-w1280dp-h800dp-land-xhdpi")
internal class WiredProcessDeathE2ETest : WiredEditorBase() {
    private val library by lazy { SafeLibrary() }
    private val disk = TestDisk()

    /** The app whose editor is on the screen, with what it had put aside for being restored; null between two processes. */
    private var shown by mutableStateOf<Pair<AppContainer, SaveableStateRegistry>?>(null)

    @After
    fun tearDown() {
        disk.beforeSave = {}
        disk.logged = {}
        disk.saved = {}
        shown = null
        compose.waitForIdle()
        library.close()
    }

    /** The first process: "Mechanik" is written on and open. */
    private fun begin(which: List<Int>): Pair<CanvasEditorController, Map<Int, LongArray>> {
        disk.under(library.app)
        library.start()
        setUp(container = library.app)
        val rows = writtenNotebook(3, which)
        runBlocking { assertTrue(app.pageStore.flushAll()) }
        compose.setContent {
            shown?.let { (container, registry) ->
                CompositionLocalProvider(LocalSaveableStateRegistry provides registry) {
                    TestApp(container) { EditorScreen(a.id, null, onBack = {}, onSwitchDocument = {}) }
                }
            }
        }
        open(null)
        return left().controller to rows
    }

    private fun open(restored: Map<String, List<Any?>>?) {
        app = library.app
        shown = app to SaveableStateRegistry(restored) { true }
        waitForCanvases(1)
        rest()
    }

    /** What is on the disk at this moment is all that is left of the process. */
    private fun image(name: String) = DiskImage(library.context, File(library.context.cacheDir, "killed-$name")).take()

    /** The process that is on the screen goes, and another one starts on [image]. */
    private fun start(image: DiskImage) {
        // nothing of the old one may still write when the files are put back
        val old = canvases().map { it.controller }
        shown = null
        compose.waitForIdle()
        waitUntil(message = "the end") { old.all { it.makeRoom.isIdle } }
        library.restart { image.put() }
        app = library.app
    }

    /** The files the pages have, in their order. */
    private fun ids() = library.pageIds(a.id)

    /** When each stroke of a page was written: that is what tells them apart on whichever page they are. */
    private fun times(pageId: String): List<Long> = runBlocking { app.pageStore.withPage(a.id, pageId) { page -> ids(page.handle).map { NativeEngine.elementTime(page.handle, it) } } }

    // ---------------------------------------------------------------- one step on one page

    @Test
    fun aGraphIsInTheLogWholeOrNotAtAll() {
        val (c, _) = begin(HandwrittenPage.rows.filter { it < 20 })
        c.view(0, HandwrittenPage.line(6))
        shapes(c)
        click("Koordinatensystem")
        waitUntil(message = "the keyboard") { c.graphs.session != null }
        rest()
        wholeOrNothing(c) { tapKey("Fertig") }
    }

    @Test
    fun linesThatMovedAreInTheLogAllOrNone() {
        val (c, _) = begin(HandwrittenPage.rows.filter { it < 20 })
        c.view(0, HandwrittenPage.line(6))
        openRoom(c, HandwrittenPage.line(8) + 7.8f)
        wholeOrNothing(c) { pullRoom(c, 2 * STEP) }
    }

    /**
     * The process ends before the page file is saved again after [step]. Whatever the log has of it
     * then, also when only a part of it was written: the page is as before the step, or as after it.
     */
    private fun wholeOrNothing(c: CanvasEditorController, step: () -> Unit) {
        val folder = File(library.context.cacheDir, "cut").apply { mkdirs() }
        val id = c.slots[0].id
        fun copy(name: String): File = runBlocking {
            assertTrue(app.pageStore.flushAll())
            app.files.pageFile(a.id, id).copyTo(File(folder, "$name.bnp"))
        }
        val before = copy("before")
        // nothing is saved from here on
        val held = CountDownLatch(1)
        disk.beforeSave = { held.await() }
        val handle = page(c).handle
        val dirty = NativeEngine.pageRevision(handle)
        val logs = java.util.concurrent.atomic.AtomicInteger()
        disk.logged = { if (it == handle && NativeEngine.pageRevision(handle) != dirty) logs.incrementAndGet() }
        step()
        val at = image("at-once")
        waitUntil(message = "it is in the log") { logs.get() > 0 }
        val safe = image("logged")
        val file = safe.of(app.files.pageFile(a.id, id))!!
        val log = safe.of(app.files.pageLogFile(a.id, id))!!.readBytes()
        assertTrue(NativeEngine.pageFilesAlike(before.path, file.path))
        disk.beforeSave = {}
        held.countDown()
        rest()
        val after = copy("after")
        assertFalse(NativeEngine.pageFilesAlike(before.path, after.path))

        var whole = 0
        val cuts = (0..log.size step maxOf(1, log.size / 400)) + log.size
        for (length in cuts) {
            val cut = File(folder, "$length").apply { mkdirs() }
            val page = file.copyTo(File(cut, "page.bnp"))
            File(cut, "page.bnp.log").writeBytes(log.copyOf(length))
            val opened = NativeEngine.pageOpen(page.path)
            NativeEngine.pageSave(opened)
            NativeEngine.pageClose(opened)
            val is0 = NativeEngine.pageFilesAlike(before.path, page.path)
            val is1 = NativeEngine.pageFilesAlike(after.path, page.path)
            assertTrue("$length of ${log.size} bytes: neither before nor after", is0 || is1)
            if (is1) whole++ else assertEquals("$length of ${log.size} bytes: once it is there it stays", 0, whole)
            cut.deleteRecursively()
        }
        assertTrue("all of the log is all of the step", whole >= 1)

        // and the app itself starts on it
        for ((name, image) in listOf("at once" to at, "logged" to safe)) {
            start(image)
            runBlocking { assertTrue(app.pageStore.flushAll()) }
            val now = app.files.pageFile(a.id, id)
            val done = NativeEngine.pageFilesAlike(after.path, now.path)
            assertTrue(name, done || (name == "at once" && NativeEngine.pageFilesAlike(before.path, now.path)))
            assertTrue("$name: nothing to report", app.integrity.pending.value.isEmpty())
        }
        open(null)
        val saved = copy("shown")
        assertTrue("the editor shows it", NativeEngine.pageFilesAlike(after.path, saved.path))
        assertFalse(left().controller.history.canUndo)
        assertEquals(3, left().controller.slots.size)
    }

    // ---------------------------------------------------------------- a new page

    /** The disk after every single write of it, and at every [RoomStage]. */
    private inner class Moments(private val c: CanvasEditorController) {
        private val source = page(c).handle
        private val all = ArrayList<Pair<String, DiskImage>>()
        private var numbers = 0

        private fun moment(name: String) = synchronized(all) { all += name to image("${numbers++}") }
        private fun name(page: Long) = if (page == source) "the old page" else "the new page"

        /** What was to be found on the disk while [act] was done, until all of it was there. */
        fun during(act: () -> Unit): List<Pair<String, DiskImage>> {
            rest()
            runBlocking { assertTrue(app.pageStore.flushAll()) }
            all.clear()
            commit(c).fault = { stage -> synchronized(disk.turn) { moment("$stage") } }
            disk.logged = { moment("log of ${name(it)}") }
            disk.saved = { moment("save of ${name(it)}") }
            act()
            rest()
            runBlocking {
                app.pageStore.awaitMoved()
                assertTrue(app.pageStore.flushAll())
            }
            synchronized(disk.turn) {
                disk.logged = {}
                disk.saved = {}
            }
            commit(c).fault = null
            moment("the end")
            return all.toList()
        }
    }

    /** The app starts on each of [moments]: the lines are on their old page or on the new one, and once they are [over] they stay there. */
    private fun startOnAll(
        what: String, moments: List<Pair<String, DiskImage>>, pages: List<String>, lines: List<Long>, heading: List<Long>,
        over: Boolean, mayBeEmpty: Boolean = false,
    ): List<String> {
        val wrong = ArrayList<String>()
        var arrived = false
        for ((i, moment) in moments.withIndex()) {
            val (name, image) = moment
            start(image)
            val at = "$what, $i, $name"
            val now = ids()
            val new = now - pages.toSet()
            val there = new.flatMap(::times)
            val all = (times(pages[0]) + there).sorted()
            if (now.size != now.toSet().size || new.size > 1 || now - new.toSet() != pages) wrong += "$at: the pages are $now, they were $pages"
            if (!all.containsAll(lines)) wrong += "$at: ${(lines - all.toSet()).size} strokes are lost"
            if (all.size != lines.size) wrong += "$at: ${all.size - lines.size} strokes more than there were"
            if (new.isNotEmpty() && there.isEmpty() && !mayBeEmpty) wrong += "$at: a page nobody wrote on"
            if (times(pages[1]) != heading) wrong += "$at: the page behind has changed"
            if (app.integrity.pending.value.isNotEmpty()) wrong += "$at: it reports ${app.integrity.pending.value}"
            if (runBlocking { app.trash.refresh(); app.trash.items.value }.isNotEmpty()) wrong += "$at: something is in the trash"
            val done = there.isNotEmpty() == over
            if (arrived && !done) wrong += "$at: it was done, and is not any more"
            arrived = done
        }
        if (!arrived) wrong += "$what: it was not done in the end"
        return wrong
    }

    @Test
    fun whileANewPageIsMadeNoPageAndNoLineIsEverThereTwice() {
        val (c, rows) = begin(HandwrittenPage.rows)
        c.view(0, HandwrittenPage.line(12))
        rest()
        val pages = ids()
        val lines = times(pages[0]).sorted()
        assertEquals("each stroke has a time of its own", rows.values.sumOf { it.size }, lines.toSet().size)
        val heading = times(pages[1])
        val moments = Moments(c)
        val writes = listOf("log of the old page", "save of the new page", "save of the old page")

        openRoom(c, HandwrittenPage.line(18) + 7.8f)
        val made = moments.during { pullRoom(c, 3 * STEP) }
        assertEquals(4, c.slots.size)
        assertTrue("$made", made.map { it.first }.containsAll(RoomStage.entries.map { it.name } + writes))

        val takenBack = moments.during { c.undo() }
        assertEquals(3, c.slots.size)
        assertTrue("$takenBack", takenBack.map { it.first }.containsAll(listOf("log of the old page", "log of the new page", "save of the old page")))

        val madeAgain = moments.during { c.redo() }
        assertEquals(4, c.slots.size)

        // something is written on the new page and taken back: that can still be brought back, so the page stays
        val slot = c.slots[1]
        c.view(1)
        val moved = everything(c, 1)
        pen(left(), c.toScreenX(slot, 380f), c.toScreenY(slot, 300f), c.toScreenX(slot, 480f), c.toScreenY(slot, 310f))
        rest()
        assertEquals(moved + 1, everything(c, 1))
        c.undo()
        assertEquals(moved, everything(c, 1))
        val takenOff = moments.during { c.undo() }
        assertEquals(4, c.slots.size)
        assertEquals(0, everything(c, 1))
        val putBack = moments.during { c.redo() }
        assertEquals(rows.values.sumOf { it.size }, everything(c) + everything(c, 1))
        assertTrue("$putBack", putBack.map { it.first }.containsAll(writes))

        val wrong = startOnAll("made", made, pages, lines, heading, over = true) +
            startOnAll("taken back", takenBack, pages, lines, heading, over = false) +
            startOnAll("made again", madeAgain, pages, lines, heading, over = true) +
            startOnAll("taken off a page that stays", takenOff, pages, lines, heading, over = false, mayBeEmpty = true) +
            startOnAll("put back on it", putBack, pages, lines, heading, over = true, mayBeEmpty = true)
        assertEquals(wrong.joinToString("\n"), 0, wrong.size)

        // the editor on the last one
        open(null)
        assertEquals(4, left().controller.slots.size)
        assertFalse(left().controller.history.canUndo)
    }

    /** The disk is full after one of the two pages was written: the app starts on what is there then, and on what is there later. */
    @Test
    fun whenOnlyOneOfTheTwoPagesCouldBeWrittenNothingIsLostOrThereTwice() {
        val (c, rows) = begin(HandwrittenPage.rows)
        c.view(0, HandwrittenPage.line(12))
        rest()
        val pages = ids()
        val lines = times(pages[0]).sorted()
        val heading = times(pages[1])
        val source = page(c).handle
        fun onFullDisk(name: String, full: (Long) -> Boolean, act: () -> Unit): List<List<Pair<String, DiskImage>>> {
            runBlocking { assertTrue(app.pageStore.flushAll()) }
            disk.full = full
            act()
            rest()
            assertTrue("$name: a note says what is on its way", app.files.arrivals.read().isNotEmpty())
            val then = listOf(name to image("$name, full"))
            disk.full = { false }
            runBlocking { c.flush() }
            assertTrue("$name: nothing is on its way any more", app.files.arrivals.read().isEmpty())
            return listOf(then, listOf("$name, with room again" to image("$name, later")))
        }
        openRoom(c, HandwrittenPage.line(18) + 7.8f)
        val made = onFullDisk("made", { it == source }) { pullRoom(c, 3 * STEP) }
        assertEquals("the lines are where they went", 4, c.slots.size)
        assertEquals(rows.values.sumOf { it.size }, everything(c) + everything(c, 1))
        // a stroke that was taken back there keeps the page
        val slot = c.slots[1]
        c.view(1)
        pen(left(), c.toScreenX(slot, 380f), c.toScreenY(slot, 300f), c.toScreenX(slot, 480f), c.toScreenY(slot, 310f))
        rest()
        c.undo()
        val takenOff = onFullDisk("taken off", { it != source }) { c.undo() }
        assertEquals(0, everything(c, 1))
        val putBack = onFullDisk("put back", { it == source }) { c.redo() }
        val wrong = startOnAll("made", made[0], pages, lines, heading, over = false) + startOnAll("made", made[1], pages, lines, heading, over = true) +
            startOnAll("taken off", takenOff[0], pages, lines, heading, over = false, mayBeEmpty = true) +
            startOnAll("taken off", takenOff[1], pages, lines, heading, over = false, mayBeEmpty = true) +
            startOnAll("put back", putBack[0], pages, lines, heading, over = false, mayBeEmpty = true) +
            startOnAll("put back", putBack[1], pages, lines, heading, over = true)
        assertEquals(wrong.joinToString("\n"), 0, wrong.size)
    }

    private fun commit(c: CanvasEditorController): RoomCommit = MakeRoom::class.java.getDeclaredField("commit").apply { isAccessible = true }.get(c.makeRoom) as RoomCommit

    // ---------------------------------------------------------------- the notebook is open again

    @Test
    fun restoredWithTheNotebookOpenThereIsNoGlassOnThePage() {
        val (c, _) = begin(HandwrittenPage.rows)
        c.view(1, 100f, scale = 2.1f)
        val heading = everything(c, 1)
        laySetSquare(c)
        draw(left(), c.along(Edge.LONG, -30f, 30f))
        rest()
        assertTrue(c.setSquare.isOn)
        assertEquals("the line along its edge is there", heading + 1, everything(restore(c), 1))
    }

    @Test
    fun restoredWhileLinesHungOnTheFingerTheyLieWhereTheyLay() {
        val (c, _) = begin(HandwrittenPage.rows)
        c.view(0, HandwrittenPage.line(12), scale = 1.9f)
        val was = picture(page(c).handle)
        openRoom(c, HandwrittenPage.line(18) + 7.8f)
        pullRoom(c, 1.6f * STEP, lift = false)
        assertTrue(c.makeRoom.grip.isShown)
        assertEquals("what was not let go of was not moved", was, picture(page(restore(c)).handle))
    }

    /** The same lines with the cursor and the values where they were, at the same place, and without a word about it. */
    @Test
    fun restoredWhileAGraphWasBuiltOneTypesOn() {
        val (c, _) = begin(HandwrittenPage.rows.filter { it < 12 })
        c.view(0, HandwrittenPage.line(2))
        val before = c.viewport.run { listOf(scale, tx, ty) }
        openGraph(c)
        val session = c.graphs.session!!
        compose.runOnUiThread {
            session.press("a x² − 3").addFunction()
            session.press("0 , 5 x")
            session.moveCursor(-1)
            session.setRange(AxisEnd.RIGHT, 3)
        }
        rest()
        val was = picture(page(c).handle)
        val kept = c.graphDesk.kept()!!.toList()
        val again = processEnds(c)
        waitUntil(message = "the graph is back") { again.graphs.session != null }
        rest()
        assertEquals(kept, again.graphDesk.kept()!!.toList())
        assertEquals("what was not inserted is not there", was, picture(page(again).handle))
        compose.onNodeWithText("Graph verworfen").assertDoesNotExist()
        // typed on at the same place
        again.graphs.session!!.press("7")
        assertEquals("0,57x", seen((again.graphs.session!!.lines[1] as GraphLine.Function).formula))
        tapKey("Abbrechen")
        rest()
        val at = again.viewport.run { listOf(scale, tx, ty) }
        for (i in before.indices) assertEquals("where it was before all of this, $before and $at", before[i], at[i], if (i == 0) 0.001f else 3f)
    }

    @Test
    fun restoredWhileAFinishedGraphWasOpenThePageHasItAsItWas() {
        val (c, _) = begin(HandwrittenPage.rows.filter { it < 20 })
        c.view(0, HandwrittenPage.line(10))
        insert(c, "a x² + 1")
        val was = picture(page(c).handle)
        val spot = c.knobs.spotsOf(c.slots[0]).single()
        compose.runOnUiThread { c.graphDesk.finished.open(KnobValue(c.slots[0].id, 'a', spot.askX, spot.askY)) }
        waitUntil(message = "the graph is open") { c.graphs.session != null }
        rest()
        compose.runOnUiThread { c.graphs.session!!.press("2") }
        rest()
        val typed = c.graphs.session!!.saved()
        val again = processEnds(c)
        waitUntil(message = "the graph is open again") { again.graphs.session != null }
        rest()
        assertEquals("the page has nothing of the change", was, picture(page(again).handle))
        assertEquals("the graph has all of it", typed, again.graphs.session!!.saved())
        assertFalse("and nothing was a step", again.history.canUndo)
        tapKey("Fertig")
        rest()
        assertEquals(2f, NativeEngine.plotKnobs(page(again).handle).also { assertEquals("it is there once", 11, it.size) }[1], 0f)
    }

    @Test
    fun restoredWhileAKnobWasHeldItStandsWhereItStood() {
        val (c, _) = begin(HandwrittenPage.rows.filter { it < 20 })
        c.view(0, HandwrittenPage.line(10))
        insert(c, "a x² + 1")
        val spot = c.knobs.spotsOf(c.slots[0]).single()
        c.view(0, spot.y - 60f)
        rest()
        // the hand that has written may still lie there
        pause()
        val was = picture(page(c).handle)
        val x = c.toScreenX(c.slots[0], spot.x)
        val y = c.toScreenY(c.slots[0], spot.y)
        draw(c.host!!, List(24) { x - it * 4 * c.density to y } + List(10) { x - 92 * c.density to y }, FINGER, lift = false)
        assertTrue(c.knobs.isPulled)
        val again = restore(c)
        assertEquals("what was not let go of was not moved", was, picture(page(again).handle))
        assertEquals(1f, NativeEngine.plotKnobs(page(again).handle)[1], 0f)
        assertTrue(app.integrity.pending.value.isEmpty())
    }

    /** Opens the axes, types a function and makes it ink. */
    private fun insert(c: CanvasEditorController, typed: String) {
        openGraph(c)
        compose.runOnUiThread { c.graphs.session!!.press(typed) }
        rest()
        tapKey("Fertig")
        rest()
    }

    /** The system ends the process in the background and brings the notebook back. */
    private fun processEnds(c: CanvasEditorController): CanvasEditorController {
        // the place is noted a moment after the view has come to rest
        waitUntil(message = "the place is noted") { runBlocking { app.library.getDocument(a.id)!!.viewState }?.isNotEmpty() == true }
        val kept = shown!!.second.performSave()
        runBlocking { c.flush() }
        val image = image("in-the-background")
        start(image)
        open(kept)
        return left().controller
    }

    private fun restore(c: CanvasEditorController): CanvasEditorController {
        val index = c.viewport.centerPage()
        val seen = c.viewport.run { listOf(scale, tx, ty) }
        val again = processEnds(c)
        assertFalse("no glass", again.setSquare.isOn)
        assertNull("nor one that goes", again.setSquare.square)
        assertFalse("no line", again.makeRoom.grip.isShown)
        assertNull("no graph", again.graphs.session)
        // a page with sliders has somebody who waits for a finger
        assertTrue("nothing lies on the page", again.guests.isEmpty || again.knobs.spotsOf(again.slots[0]).isNotEmpty() && !again.knobs.isHeld)
        assertEquals("no keyboard", 0, compose.onAllNodesWithContentDescription("Fertig").fetchSemanticsNodes().size)
        assertEquals("the page that was seen", index, again.viewport.centerPage())
        val at = again.viewport.run { listOf(scale, tx, ty) }
        for (i in seen.indices) assertEquals("where it was, $seen and $at", seen[i], at[i], if (i == 0) 0.001f else 3f)
        return again
    }
}
