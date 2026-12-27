package de.finnbusse.betternotes.feature.editor.canvas

import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.core.data.PageRepository
import de.finnbusse.betternotes.core.data.TrashStep
import de.finnbusse.betternotes.core.data.TrashStore
import de.finnbusse.betternotes.core.data.db.PageEntity
import de.finnbusse.betternotes.core.engine.EnginePage
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.engine.PageStore
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.core.model.PageSpec
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.testing.HandwrittenPage
import de.finnbusse.betternotes.testing.RealInk
import de.finnbusse.betternotes.testing.testContainer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.IOException

/**
 * Lines that go to a new page, with real pages, files and database: whatever fails and whenever the
 * app ends, each of them is on one of the two pages, and one undo is enough for everything.
 */
@RunWith(AndroidJUnit4::class)
class RoomCommitTest {
    private val app: AppContainer = testContainer()
    private val disk = Disk()
    private val store = PageStore(app.files, app.db.pageDao(), app.db.documentDao(), app.scope, engine = disk, integrity = app.integrity, earlier = app.earlierStates)
    private val trash = TrashStore(app.db, app.files, store, earlier = app.earlierStates)
    private val repository = PageRepository(app.db, app.files, store, integrity = app.integrity, trash = trash)
    private val held = ArrayList<EnginePage>()

    private val docId = runBlocking { app.library.createDocument(DocumentType.NOTEBOOK, "Physik").id }
    private val sourceId = runBlocking { repository.getFirstPage(docId)!!.id }
    private val nextId = runBlocking { repository.addPage(docId, 1, RULED).id }
    private val source = open(sourceId)
    private val rows = HandwrittenPage.write(source.handle)

    /** What the canvas does: it holds every page of the document it shows. */
    private val pages = object : RoomPages {
        val rows = RoomRows(docId, repository, trash, app.integrity)
        var noRow = false
        var noRemoval = false
        val said = ArrayList<String>()

        override suspend fun addBehind(pageId: String, id: String): PageEntity = if (noRow) throw IOException("full") else rows.addBehind(pageId, id)
        override suspend fun remove(pageId: String, untouched: () -> Boolean) = if (noRemoval) throw IOException("full") else rows.remove(pageId, untouched)
        override suspend fun whereIs(pageId: String): RoomPlace = rows.whereIs(pageId)
        override suspend fun leaveOut(pageId: String, copies: LongArray) = rows.leaveOut(pageId, copies)
        override fun copied(target: EnginePage, copies: LongArray) {
            said += "copied"
            assertTrue(copies.all { NativeEngine.elementTime(target.handle, it) != 0L })
        }
        override fun changed(page: EnginePage, dirty: FloatArray) {
            said += if (page.pageId == sourceId) "source" else "target"
            assertTrue(dirty[1] < dirty[3])
        }
        override fun passed(from: EnginePage, left: FloatArray, to: EnginePage, came: FloatArray) {
            changed(to, came)
            changed(from, left)
        }
        override suspend fun taken(pageId: String) {
            open(pageId)
        }
    }
    private val commit = RoomCommit(docId, store, pages, app.files.arrivals)

    init {
        runBlocking {
            store.markChanged(source)
            assertTrue(store.flush(sourceId))
        }
    }

    @After
    fun tearDown() {
        disk.full = { false }
        held.forEach(store::release)
        runBlocking { store.awaitClosed() }
        app.scope.cancel()
        app.db.close()
    }

    private fun open(pageId: String): EnginePage = store.acquire(docId, pageId).also { held += it }

    // ---------------------------------------------------------------- the pages

    private fun ids(vararg of: Int): LongArray = of.flatMap { rows.getValue(it).asList() }.toLongArray()
    private fun count(page: EnginePage): Int = NativeEngine.pageElementCount(page.handle, NativeEngine.KIND_ALL)
    private fun count(vararg of: Int): Int = of.sumOf { rows.getValue(it).size }
    private val everything = rows.values.sumOf { it.size }

    private fun order(): List<String> = runBlocking { order(docId) }
    private suspend fun order(docId: String): List<String> = repository.getPages(docId).map { it.id }
    private fun newPage(): String? = (order() - sourceId - nextId).singleOrNull()

    /** The elements in the file of a page, or in its log, as the app finds them when it starts. */
    private fun onDisk(pageId: String): Int {
        val file = app.files.pageFile(docId, pageId)
        val folder = copyOfTheDisk(file)
        val handle = NativeEngine.pageOpen(File(folder, file.name).path)
        return NativeEngine.pageElementCount(handle, NativeEngine.KIND_ALL).also { NativeEngine.pageClose(handle) }
    }

    /**
     * The files of a page as they are at one moment. The engine goes on writing and puts a new log in
     * the place of the old one, so only a copy during which no file came, went or changed is a state
     * the disk really had.
     */
    private fun copyOfTheDisk(file: File): File {
        fun files() = file.parentFile!!.listFiles { f -> f.name.startsWith(file.name) }.orEmpty().sortedBy { it.name }
        fun state() = files().map { Triple(it.name, it.length(), it.lastModified()) }
        repeat(400) {
            val before = state()
            val folder = File(app.context.cacheDir, "disk-${System.nanoTime()}").apply { mkdirs() }
            val whole = runCatching { files().forEach { it.copyTo(File(folder, it.name)) } }
            val gone = whole.exceptionOrNull()
            if (gone != null && gone !is IOException) throw gone
            if (gone == null && state() == before) return folder
            folder.deleteRecursively()
            Thread.sleep(5)
        }
        error("the files of ${file.name} never stand still")
    }

    private fun bounds(page: EnginePage, ids: LongArray): FloatArray {
        val out = FloatArray(4)
        assertEquals(ids.size, NativeEngine.selectIds(page.handle, ids, out))
        NativeEngine.selectionBounds(page.handle, out)
        NativeEngine.selectionClear(page.handle, FloatArray(4))
        return out
    }

    /** Every element that is on [page], with its place. */
    private fun picture(page: EnginePage): String = buildString {
        val out = FloatArray(4)
        val all = NativeEngine.spreadPlan(page.handle, Float.NaN, Float.NEGATIVE_INFINITY, FloatArray(NativeEngine.SPREAD_HEADER))
        assertEquals(count(page), all.size)
        for (id in all) {
            assertEquals(1, NativeEngine.selectIds(page.handle, longArrayOf(id), out))
            NativeEngine.selectionBounds(page.handle, out)
            append(id).append(out.contentToString())
        }
        NativeEngine.selectionClear(page.handle, out)
    }

    /** Three more lines above row 20: the last two rows go to a new page. */
    private fun pull(goes: LongArray = ids(27, 28), moved: (RoomStep) -> Unit = {}): RoomStep? = runBlocking {
        var step: RoomStep? = null
        val done = commit.overflow(source, ids(20, 21, 22, 23, 25, 26), 3 * HandwrittenPage.STEP, goes, 24 * HandwrittenPage.STEP) {
            step = it
            moved(it)
        }
        assertEquals(done == RoomResult.DONE, step != null)
        step
    }

    // ---------------------------------------------------------------- it works

    @Test
    fun whatNoLongerFitsStandsOnANewPageBehind() {
        var turn = ""
        commit.fault = { stage -> turn += "$stage " + if (stage < RoomStage.SOURCE_CHANGED) "${count(source)} " else "" }
        val step = pull()!!
        assertEquals("PAGE_ADDED $everything COPIED $everything TARGET_SAVED $everything SOURCE_CHANGED ", turn)
        assertEquals(listOf(sourceId, step.target, nextId), order())
        val target = open(step.target!!)
        assertEquals(count(27, 28), count(target))
        assertEquals(everything - count(27, 28), count(source))
        // Row 27 stood on the printed line 27 and stands on line 3 now, at the same place of it.
        val there = bounds(target, step.copies)
        assertEquals("what the canvas is told", listOf("copied", "target", "source"), pages.said)
        runBlocking { assertTrue(commit.undo(step)) }
        val here = bounds(source, ids(27, 28))
        assertArrayEquals(floatArrayOf(here[0], here[1] - 24 * HandwrittenPage.STEP, here[2], here[3] - 24 * HandwrittenPage.STEP), there, 0.05f)
        val (paper, new) = runBlocking { repository.getPage(sourceId)!! to pull().let { repository.getPage(newPage()!!)!! } }
        assertEquals(listOf(paper.width, paper.height, paper.template, paper.paperColor, paper.spacing), listOf(new.width, new.height, new.template, new.paperColor, new.spacing))
    }

    /** Pages of an import come one after the other: the new page still stands behind the one its lines came from. */
    @Test
    fun theNewPageStandsBehindItsPageWhilePagesAreInserted() = runBlocking {
        val import = launch(Dispatchers.IO) { while (isActive) repository.addPage(docId, 0, RULED) }
        var apart = 0
        repeat(40) { i ->
            pages.addBehind(sourceId, "new$i")
            val order = order(docId)
            if (order.indexOf("new$i") != order.indexOf(sourceId) + 1) apart++
        }
        import.cancelAndJoin()
        assertEquals(0, apart)
    }

    // ---------------------------------------------------------------- it fails

    @Test
    fun whateverCannotBeWrittenLeavesThePageAsItWas() {
        val before = picture(source)
        val newest = { !NativeEngine.pageIsDirty(source.handle) }
        val ways = linkedMapOf<String, () -> Unit>(
            "no row" to { pages.noRow = true },
            "the new page cannot be opened" to { disk.closed = true },
            "the new page cannot be saved" to { disk.full = { it != source.handle } },
            "the app ends the attempt at the first save, storage is back afterwards" to { var left = 1; disk.full = { it != source.handle && left-- > 0 } },
        )
        for ((name, fail) in ways) {
            fail()
            assertNull(name, pull())
            pages.noRow = false
            disk.closed = false
            disk.full = { false }
            assertEquals(name, before, picture(source))
            assertTrue(name, newest())
            assertEquals(name, listOf(sourceId, nextId), order())
            assertTrue("$name: nothing to report", app.integrity.pending.value.isEmpty())
            assertTrue("$name: nothing in the trash", runBlocking { trash.refresh() }.let { trash.items.value.isEmpty() })
        }
        assertNull("all of the lines are gone already", pull(longArrayOf(4711, 4712)))
        assertEquals(listOf(sourceId, nextId), order())
        assertEquals(before, picture(source))
        assertNotNull("and then it works", pull())
    }

    @Test
    fun aNewPageThatCannotBeTakenBackIsEmpty() {
        pages.noRemoval = true
        disk.full = { it != source.handle }
        assertNull(pull())
        assertEquals(everything, count(source))
        assertEquals(3, order().size)
        disk.full = { false }
        val left = open(newPage()!!)
        assertEquals("no line is there twice", 0, count(left))
        assertFalse("it is written on like any other", left.discarded)
    }

    /** Another canvas shows the new page at once, and somebody writes there before the lines have come. */
    @Test
    fun whatIsWrittenOnANewPageThatIsNotToBeStays() {
        val before = picture(source)
        for (at in listOf(RoomStage.PAGE_ADDED, RoomStage.COPIED)) {
            commit.fault = {
                if (it == at) {
                    line(open(newPage()!!), 400f)
                    disk.full = { page -> page != source.handle }
                }
            }
            assertNull("$at", pull())
            commit.fault = null
            assertEquals("$at", before, picture(source))
            val new = newPage()!!
            val target = open(new)
            assertEquals("$at: the line, and none of the copies", 1, count(target))
            assertFalse("$at: it is written on like any other", target.discarded)
            disk.full = { false }
            assertTrue(runBlocking { store.flush(new) })
            assertEquals("$at: on the disk", 1, onDisk(new))
            assertTrue("$at: nothing in the trash", runBlocking { trash.refresh() }.let { trash.items.value.isEmpty() })
            runBlocking { commit.settle() }
            assertTrue("$at: nothing is on its way", app.files.arrivals.read().isEmpty())
            runBlocking {
                repository.deletePages(docId, listOf(new))
                trash.deleteForever(trash.items.value)
            }
        }
    }

    // ---------------------------------------------------------------- the app ends

    @Test
    fun aLineIsAlwaysOnOneOfThePagesWhenTheAppEnds() {
        for (stage in RoomStage.entries) {
            commit.fault = { if (it == stage) throw PowerCut() }
            assertThrows(PowerCut::class.java) { pull() }
            commit.fault = null
            // What lies on the disk at this moment, and what does when its last writes went through.
            repeat(2) { look ->
                val new = newPage()
                val there = if (new == null) 0 else onDisk(new)
                val here = onDisk(sourceId)
                if (stage < RoomStage.SOURCE_CHANGED) assertEquals("$stage: nothing has left", everything, here)
                assertTrue("$stage: $here and $there", here == everything || (here == everything - count(27, 28) && there == count(27, 28)))
                if (look == 0) runBlocking { store.awaitMoved() }
            }
            // The next start: the same page again, as if nothing had been.
            runBlocking {
                if (stage == RoomStage.SOURCE_CHANGED) assertTrue(NativeEngine.undo(source.handle, FloatArray(4)))
                newPage()?.let { repository.deletePages(docId, listOf(it)) }
                store.markChanged(source)
                assertTrue(store.flush(sourceId))
            }
            assertEquals(everything, count(source))
        }
    }

    // ---------------------------------------------------------------- undo

    @Test
    fun oneUndoBringsBackEverythingAndThePageCount() {
        val before = picture(source)
        val step = pull()!!
        val after = picture(source)
        val first = step.target!!
        assertEquals(listOf(sourceId, first), step.pages)
        runBlocking { assertTrue(commit.undo(step)) }
        assertEquals(before, picture(source))
        assertEquals(listOf(sourceId, nextId), order())
        assertTrue("nothing in the trash either", runBlocking { trash.refresh() }.let { trash.items.value.isEmpty() })
        assertEquals(listOf(sourceId), step.pages)
        assertEquals(everything, onDisk(sourceId))

        // Redo makes another page for them.
        runBlocking { assertEquals(RoomResult.DONE, commit.redo(step)) }
        assertEquals(after, picture(source))
        val again = step.target!!
        assertEquals(listOf(sourceId, again, nextId), order())
        assertEquals(count(27, 28), count(open(again)))
        runBlocking { assertTrue(commit.undo(step)) }
        assertEquals(before, picture(source))
        assertEquals(listOf(sourceId, nextId), order())
    }

    @Test
    fun aNewPageThatWasWrittenOnStays() {
        val before = picture(source)
        val step = pull()!!
        val target = open(step.target!!)
        RealInk.line(target.handle, NativeEngine.BRUSH_BALLPOINT, 0xFF1F1F1F.toInt(), 1.2f, 60f, 400f, 300f, 400f)
        store.markChanged(target)
        val both = picture(target)
        // Undo of the step alone: the lines are back once, what was written there since stays.
        runBlocking { assertTrue(commit.undo(step)) }
        assertEquals(before, picture(source))
        assertEquals(1, count(target))
        assertEquals(listOf(sourceId, target.pageId, nextId), order())
        // Redo brings them to this page again.
        runBlocking { assertEquals(RoomResult.DONE, commit.redo(step)) }
        assertEquals(everything - count(27, 28), count(source))
        assertEquals(count(27, 28) + 1, count(target))
        assertEquals(3, order().size)
        assertTrue(both.isNotEmpty())
    }

    /** Somebody writes on the new page while undo waits for the disk, or in the moment the page goes. */
    @Test
    fun aNewPageThatIsWrittenOnWhileItGoesStays() {
        val before = picture(source)
        for (moment in 0..2) {
            val step = pull()!!
            val target = open(step.target!!)
            when (moment) {
                0 -> disk.saving = { page ->
                    if (page == source.handle) {
                        disk.saving = {}
                        line(target, 400f)
                    }
                }
                1 -> trash.fault = { if (it == TrashStep.DESCRIBED) line(target, 400f) }
                else -> trash.fault = { if (it == TrashStep.ROWS_GONE) line(target, 400f) }
            }
            runBlocking { assertTrue(commit.undo(step)) }
            trash.fault = null
            disk.saving = {}
            assertEquals("moment $moment", before, picture(source))
            assertEquals("moment $moment", listOf(sourceId, target.pageId, nextId), order())
            assertEquals("moment $moment", 1, count(target))
            assertFalse("moment $moment", target.discarded)
            assertTrue(runBlocking { store.flush(target.pageId) })
            assertEquals("moment $moment, on the disk", 1, onDisk(target.pageId))
            assertTrue("nothing in the trash", runBlocking { trash.refresh() }.let { trash.items.value.isEmpty() })
            runBlocking { assertEquals(RoomResult.DONE, commit.redo(step)) }
            assertEquals("moment $moment, and the lines go to it again", count(27, 28) + 1, count(target))
            assertEquals(everything - count(27, 28), count(source))
            runBlocking {
                assertTrue(commit.undo(step))
                repository.deletePages(docId, listOf(target.pageId))
                trash.deleteForever(trash.items.value)
            }
        }
    }

    @Test
    fun whatWasWrittenAndTakenBackThereCanStillBeRedone() {
        val step = pull()!!
        val target = open(step.target!!)
        val dirty = FloatArray(4)
        RealInk.line(target.handle, NativeEngine.BRUSH_BALLPOINT, 0xFF1F1F1F.toInt(), 1.2f, 60f, 400f, 300f, 400f)
        val both = picture(target)
        assertTrue(NativeEngine.undo(target.handle, dirty))
        runBlocking { assertTrue(commit.undo(step)) }
        assertEquals(everything, count(source))
        assertEquals("the page waits for it", listOf(sourceId, target.pageId, nextId), order())
        assertEquals(0, count(target))
        runBlocking { assertEquals(RoomResult.DONE, commit.redo(step)) }
        assertTrue(NativeEngine.redo(target.handle, dirty))
        assertEquals(both, picture(target))
        assertEquals(everything - count(27, 28), count(source))
    }

    @Test
    fun undoWithoutTheNewPageBringsTheLinesBackAllTheSame() {
        val before = picture(source)
        val step = pull()!!
        val gone = step.target!!
        runBlocking { repository.deletePages(docId, listOf(gone)) }
        assertFalse(commit.isAtHand(step))
        runBlocking {
            commit.find(step)
            assertTrue(commit.undo(step))
        }
        assertEquals(before, picture(source))
        assertEquals(listOf(sourceId, nextId), order())
    }

    @Test
    fun aPageThatCannotBeSavedKeepsTheCopiesItGaveBack() {
        val step = pull()!!
        val target = step.target!!
        disk.full = { it == source.handle }
        disk.noLogs = true
        runBlocking { assertTrue(commit.undo(step)) }
        assertEquals(everything, count(source))
        assertTrue("the page stays until the lines are on the disk", target in order())
        disk.full = { false }
        disk.noLogs = false
    }

    @Test
    fun aRedoThatCannotBeWrittenChangesNothing() {
        val before = picture(source)
        val step = pull()!!
        runBlocking { assertTrue(commit.undo(step)) }
        disk.full = { it != source.handle }
        runBlocking { assertEquals(RoomResult.NOT_WRITTEN, commit.redo(step)) }
        disk.full = { false }
        assertEquals(before, picture(source))
        assertEquals(listOf(sourceId, nextId), order())
        assertTrue(app.integrity.pending.value.isEmpty())
        runBlocking { assertEquals("and it can be tried again", RoomResult.DONE, commit.redo(step)) }
        assertEquals(3, order().size)
    }

    /** Writes a line at the height [y] of [page], as the pen does while something is being saved. */
    private fun line(page: EnginePage, y: Float) {
        RealInk.line(page.handle, NativeEngine.BRUSH_BALLPOINT, 0xFF1F1F1F.toInt(), 1.2f, 60f, y, 300f, y)
        store.markChanged(page)
    }

    /** While redo writes the new page the pen is on the page already: then that is what counts. */
    @Test
    fun thePenIsFasterThanRedo() {
        val step = pull()!!
        runBlocking { assertTrue(commit.undo(step)) }
        val before = picture(source)
        for (at in listOf(RoomStage.PAGE_ADDED, RoomStage.COPIED, RoomStage.TARGET_SAVED)) {
            commit.fault = { if (it == at) line(source, 100f) }
            assertEquals("$at", RoomResult.OVER, runBlocking { commit.redo(step) })
            commit.fault = null
            assertEquals("$at", everything + 1, count(source))
            assertEquals("no page is left behind", listOf(sourceId, nextId), order())
            assertTrue("the line of the pen is what undo finds", NativeEngine.undo(source.handle, FloatArray(4)))
            assertEquals(before, picture(source))
        }
    }

    /** The same when the new page has stayed, because something else is on it. */
    @Test
    fun redoOnBothPagesOrOnNone() {
        val step = pull()!!
        val target = open(step.target!!)
        line(target, 400f)
        assertTrue(NativeEngine.undo(target.handle, FloatArray(4)))
        runBlocking { assertTrue(commit.undo(step)) }
        line(source, 100f)
        assertEquals(RoomResult.OVER, runBlocking { commit.redo(step) })
        assertEquals(everything + 1, count(source))
        assertEquals("not on both", 0, count(target))
    }

    /** What is erased while the new page is written does not come back there. */
    @Test
    fun whatIsErasedMeanwhileStaysErased() {
        val out = FloatArray(4)
        for (at in listOf(RoomStage.PAGE_ADDED, RoomStage.COPIED, RoomStage.TARGET_SAVED)) {
            for (row in listOf(27, 20)) {
                val gone = ids(row)[0]
                commit.fault = {
                    if (it == at) {
                        assertTrue(NativeEngine.spreadApply(source.handle, LongArray(0), 0f, longArrayOf(gone), out))
                        store.markChanged(source)
                    }
                }
                val step = pull()!!
                commit.fault = null
                val target = open(step.target!!)
                assertEquals("$at, row $row", everything - 1, count(source) + count(target))
                assertEquals(count(27, 28) - (if (row == 27) 1 else 0), count(target))
                runBlocking {
                    store.awaitMoved()
                    store.flush(target.pageId)
                    store.flush(sourceId)
                }
                assertEquals("on the disk", everything - 1, onDisk(sourceId) + onDisk(target.pageId))
                runBlocking { assertTrue(commit.undo(step)) }
                assertEquals(everything - 1, count(source))
                assertEquals(listOf(sourceId, nextId), order())
                assertTrue(NativeEngine.undo(source.handle, out))
                assertEquals("undo of the eraser", everything, count(source))
            }
        }
        // all of them: there is nothing to move
        commit.fault = {
            if (it == RoomStage.COPIED) NativeEngine.spreadApply(source.handle, LongArray(0), 0f, ids(27, 28), out)
        }
        assertNull(pull())
        assertEquals(everything - count(27, 28), count(source))
        assertEquals(listOf(sourceId, nextId), order())
    }

    @Test
    fun aPageThatIsNotOpenAnyMoreIsLeftAlone() {
        val step = pull()!!
        held.forEach(store::release)
        held.clear()
        runBlocking {
            store.awaitClosed()
            assertFalse(commit.undo(step))
            assertEquals(RoomResult.OVER, commit.redo(step))
        }
        assertEquals(everything - count(27, 28), onDisk(sourceId))
    }

    @Test
    fun behindAPageOfAPdfComesABlankOne() = runBlocking {
        val pdf = repository.addPage(docId, 2, RULED.copy(width = 500f, height = 700f))
        app.db.pageDao().update(listOf(pdf.copy(pdfAsset = "a.pdf", pdfPageIndex = 0)))
        val new = pages.addBehind(pdf.id, "a new one")
        assertEquals("a new one", new.id)
        assertEquals(listOf(500f, 700f, PaperTemplate.BLANK, null), listOf(new.width, new.height, new.template, new.pdfAsset))
        assertEquals(order().indexOf(pdf.id) + 1, order().indexOf(new.id))
    }

    // ---------------------------------------------------------------- what was selected goes to a page that is there

    /** Rows 20 and 21 go to the next page: a little to the right, and higher. */
    private val way = floatArrayOf(1f, 0f, 0f, 1f, 30f, -40f)
    private val going get() = ids(20, 21)

    private fun move(target: EnginePage, moved: (RoomStep) -> Unit = {}): Pair<RoomResult, RoomStep?> = runBlocking {
        var step: RoomStep? = null
        val result = commit.move(source, target, going, way) {
            step = it
            moved(it)
        }
        assertEquals(result == RoomResult.DONE, step != null)
        result to step
    }

    /** What the disk has of the elements [of] the page they are on, and of their copies on the next one, whatever was there [before]. */
    private fun assertSomewhere(message: String, before: Int) {
        val here = onDisk(sourceId)
        val there = onDisk(nextId) - before
        assertTrue("$message: $here and $there", here == everything && there in listOf(0, count(20, 21)) || here == everything - count(20, 21) && there == count(20, 21))
    }

    @Test
    fun whatIsPulledToAnotherPageLiesThereAndComesBack() {
        val next = open(nextId)
        line(next, 700f)
        val before = picture(source)
        val (own, from) = picture(next) to bounds(source, going)
        val times = going.map { NativeEngine.elementTime(source.handle, it) }
        val (result, step) = move(next)
        assertEquals(RoomResult.DONE, result)
        assertEquals("what the canvas is told", listOf("copied", "target", "source"), pages.said)
        assertEquals(everything - count(20, 21), count(source))
        assertEquals(1 + count(20, 21), count(next))
        assertArrayEquals(floatArrayOf(from[0] + 30f, from[1] - 40f, from[2] + 30f, from[3] - 40f), bounds(next, step!!.copies), 0.05f)
        assertEquals("they were written when they were", times, step.copies.map { NativeEngine.elementTime(next.handle, it) })
        assertEquals("on the disk", everything - count(20, 21) to 1 + count(20, 21), onDisk(sourceId) to onDisk(nextId))
        assertTrue("nothing is on its way", app.files.arrivals.read().isEmpty())
        val (after, there) = picture(source) to picture(next)
        repeat(2) {
            assertTrue(runBlocking { commit.undo(step) })
            assertEquals(before to own, picture(source) to picture(next))
            assertEquals(RoomResult.DONE, runBlocking { commit.redo(step) })
            assertEquals(after to there, picture(source) to picture(next))
        }
        assertEquals(listOf(sourceId, nextId), order())
        assertTrue(app.integrity.pending.value.isEmpty())
    }

    /** It was not made for them, and may be a page somebody has just added. */
    @Test
    fun anEmptyPageTheyWerePulledToStaysWithoutThem() {
        val next = open(nextId)
        val step = move(next).second!!
        assertTrue(runBlocking { commit.undo(step) })
        assertEquals(everything to 0, count(source) to count(next))
        assertEquals(listOf(sourceId, nextId), order())
        assertEquals(RoomResult.DONE, runBlocking { commit.redo(step) })
        assertTrue(runBlocking { commit.undo(step) })
        runBlocking { repository.deletePages(docId, listOf(nextId)) }
        assertFalse(commit.isAtHand(step))
        val result = runBlocking {
            commit.find(step)
            commit.redo(step)
        }
        assertEquals("the page is gone, and no other one comes for them", RoomResult.OVER, result)
        assertEquals(listOf(sourceId), order())
        assertEquals(everything, count(source))
    }

    @Test
    fun whateverCannotBeWrittenLeavesBothPagesAsTheyWere() {
        val next = open(nextId)
        line(next, 700f)
        assertTrue(runBlocking { store.flush(nextId) })
        val before = picture(source) to picture(next)
        for (full in listOf<(Long) -> Boolean>({ it == next.handle }, { true })) {
            disk.full = full
            disk.noLogs = true
            assertEquals(RoomResult.NOT_WRITTEN, move(next).first)
            disk.full = { false }
            disk.noLogs = false
            assertEquals(before, picture(source) to picture(next))
            assertEquals(listOf(sourceId, nextId), order())
            runBlocking { commit.settle() }
            assertTrue("nothing is on its way", app.files.arrivals.read().isEmpty())
            assertEquals(everything to 1, onDisk(sourceId) to onDisk(nextId))
        }
        assertEquals("and then it works", RoomResult.DONE, move(next).first)
    }

    /**
     * What went there before has not left its own page on the disk: only the note says which of the two is the
     * copy. Nothing else comes to that page before it is out of the way, and nothing is said in place of it.
     */
    @Test
    fun theNoteOfWhatCameBeforeIsNotLost() {
        val next = open(nextId)
        commit.fault = {
            if (it == RoomStage.TARGET_SAVED) {
                disk.full = { true }
                disk.noLogs = true
            }
        }
        assertEquals(RoomResult.DONE, move(next).first)
        commit.fault = null
        runBlocking { store.awaitMoved() }
        val note = app.files.arrivals.read().getValue(nextId)
        assertEquals("the rows are on both pages", everything to count(20, 21), onDisk(sourceId) to onDisk(nextId))
        val more = ids(22)
        fun again() = runBlocking { commit.move(source, next, more, way) {} }
        assertEquals("the other half does it", RoomResult.NOT_WRITTEN, runBlocking { RoomCommit(docId, store, pages, app.files.arrivals).move(source, next, more, way) {} })
        assertEquals(RoomResult.NOT_WRITTEN, again())
        assertEquals(mapOf(nextId to note), app.files.arrivals.read())
        assertEquals(everything - count(20, 21) to count(20, 21), count(source) to count(next))
        disk.full = { false }
        disk.noLogs = false
        assertEquals(RoomResult.DONE, again())
        assertTrue("nothing is on its way", app.files.arrivals.read().isEmpty())
        assertEquals(everything - count(20, 21, 22) to count(20, 21, 22), onDisk(sourceId) to onDisk(nextId))
    }

    @Test
    fun whatIsPulledIsAlwaysOnOneOfThePagesWhenTheAppEnds() {
        val next = open(nextId)
        line(next, 700f)
        assertTrue(runBlocking { store.flush(nextId) })
        for (stage in RoomStage.entries.filter { it > RoomStage.PAGE_ADDED }) {
            commit.fault = { if (it == stage) throw PowerCut() }
            assertThrows(PowerCut::class.java) { move(next) }
            commit.fault = null
            assertSomewhere("$stage", before = 1)
            assertTrue("$stage: the next start knows of it", app.files.arrivals.read().getValue(nextId).let { it.stays && it.from == sourceId && it.others.size == 1 })
            runBlocking { store.awaitMoved() }
            assertSomewhere("$stage, a moment later", before = 1)
            if (stage < RoomStage.SOURCE_CHANGED) assertEquals("$stage: nothing has left", everything, onDisk(sourceId))
            runBlocking {
                if (stage == RoomStage.SOURCE_CHANGED) assertTrue(NativeEngine.undo(source.handle, FloatArray(4)))
                assertTrue(NativeEngine.undo(next.handle, FloatArray(4)))
                listOf(source, next).forEach(store::markChanged)
                assertTrue(store.flush(sourceId) && store.flush(nextId))
                app.files.arrivals.settled(nextId)
            }
            assertEquals(everything to 1, count(source) to count(next))
        }
    }

    /** There, back and there again: what the disk has before and after every single write. */
    @Test
    fun noWriteLeavesThemOnNeitherPage() {
        val next = open(nextId)
        line(next, 700f)
        assertTrue(runBlocking { store.flush(nextId) })
        var writes = 0
        val look = { _: Long -> writes++; assertSomewhere("write $writes", before = 1) }
        disk.saving = look
        disk.logging = look
        disk.written = look
        val step = move(next).second!!
        val once = writes
        assertTrue("$once writes", once > 3)
        assertTrue(runBlocking { commit.undo(step) })
        assertEquals(RoomResult.DONE, runBlocking { commit.redo(step) })
        runBlocking { store.awaitMoved() }
        assertTrue(writes > 2 * once)
        disk.saving = {}
        disk.logging = {}
        disk.written = {}
    }

    /** The eraser takes one of them on its page while the other page is written; and the pen writes on that one. */
    @Test
    fun bothPagesCanBeUsedMeanwhile() {
        val next = open(nextId)
        for (at in listOf(RoomStage.COPIED, RoomStage.TARGET_SAVED)) {
            commit.fault = {
                if (it == at) {
                    assertTrue(NativeEngine.spreadApply(source.handle, LongArray(0), 0f, longArrayOf(going[0]), FloatArray(4)))
                    store.markChanged(source)
                    line(next, 700f)
                }
            }
            val step = move(next).second!!
            commit.fault = null
            assertEquals("$at", everything - count(20, 21), count(source))
            assertEquals("$at", count(20, 21) - 1 + 1, count(next))
            assertTrue(runBlocking { commit.undo(step) })
            assertEquals("$at: what was erased stays erased", everything - 1, count(source))
            assertEquals("$at: what was written there stays", 1, count(next))
            assertTrue(NativeEngine.undo(source.handle, FloatArray(4)))
            assertTrue(NativeEngine.spreadApply(next.handle, LongArray(0), 0f, NativeEngine.elementIds(next.handle), FloatArray(4)))
            assertEquals(everything to 0, count(source) to count(next))
        }
    }

    private class PowerCut : Error()

    private companion object {
        val RULED = PageSpec(595f, 842f, PaperTemplate.RULED, 0xFFFFFFFF.toInt())
    }

    /** The real engine on a disk that can be full. */
    private class Disk : PageStore.Engine {
        @Volatile var full: (Long) -> Boolean = { false }
        @Volatile var closed = false
        @Volatile var noLogs = false
        @Volatile var saving: (Long) -> Unit = {}
        @Volatile var logging: (Long) -> Unit = {}
        @Volatile var written: (Long) -> Unit = {}

        override fun open(path: String): Long = if (closed) throw IOException("cannot be read") else NativeEngine.pageOpen(path)
        override fun close(handle: Long) = NativeEngine.pageClose(handle)
        override fun save(handle: Long): Boolean {
            saving(handle)
            return if (full(handle)) throw IllegalStateException("no space left") else NativeEngine.pageSave(handle).also { written(handle) }
        }
        override fun isDirty(handle: Long): Boolean = NativeEngine.pageIsDirty(handle)
        override fun health(handle: Long): Int = NativeEngine.pageHealth(handle)
        override fun resetDamaged(handle: Long): Boolean = NativeEngine.pageResetDamaged(handle)
        override fun log(handle: Long, sync: Boolean) = if (noLogs) throw IllegalStateException("no space left") else {
            logging(handle)
            NativeEngine.pageLog(handle, sync).also { written(handle) }
        }
        override fun draft(handle: Long, id: Long, payload: String?, height: Float) = NativeEngine.pageDraft(handle, id, payload, height)
        override fun recovery(handle: Long): Int = NativeEngine.pageRecovery(handle)
        override fun moveBegin(handle: Long) = NativeEngine.pageMoveBegin(handle)
        override fun moveEnd(handle: Long) = NativeEngine.pageMoveEnd(handle)
        override fun moveDone(handle: Long) = NativeEngine.pageMoveDone(handle)
    }
}
