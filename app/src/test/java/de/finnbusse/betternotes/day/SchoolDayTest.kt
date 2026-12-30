package de.finnbusse.betternotes.day

import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import de.finnbusse.betternotes.BetterNotesApp
import de.finnbusse.betternotes.core.Count
import de.finnbusse.betternotes.core.data.DocumentFiles
import de.finnbusse.betternotes.core.data.safety.DatabaseCopies
import de.finnbusse.betternotes.core.model.AppSettings
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.core.model.Tool
import de.finnbusse.betternotes.core.model.ToolState
import de.finnbusse.betternotes.feature.editor.canvas.CanvasHostView
import de.finnbusse.betternotes.feature.editor.canvas.PrintedPages
import de.finnbusse.betternotes.feature.editor.canvas.SetSquareShape
import de.finnbusse.betternotes.feature.pdf.PdfFixtures
import de.finnbusse.betternotes.feature.settings.backup.ServerBackup
import de.finnbusse.betternotes.feature.settings.backup.TabletCopy
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.random.Random

/**
 * What a day at school costs the tablet, in counts: they are the same on every machine and every time.
 * A budget that was planned has only its number; where it is another one, the reason is beside it.
 */
@RunWith(VirtualTimeRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "en-w924dp-h1480dp-port-xhdpi")
class SchoolDayTest {
    private val random = Random(1)

    /** Half of a lesson of writing, a page and some of another. The budgets are half of those of a lesson, too. */
    @Test
    fun a_lesson() = Tablet(MORNING).use { tablet ->
        val pen = tablet.pen
        val doc = tablet.notebook("Physik")
        tablet.launch()
        val canvas = tablet.open(doc)
        VirtualDay.advance(10_000)

        var lines = 0
        val began = VirtualDay.now
        val before = tablet.costs()
        while (pen.strokes < STROKES_OF_A_LESSON / 2) {
            pen.line(canvas, random, Pen.LINES[lines % LINES_OF_A_PAGE])
            lines++
            if (lines % LINES_OF_A_PAGE == 0) {
                VirtualDay.doing { tablet.app.pages.addPage(doc) }
                canvas.controller.scrollToPage(lines / LINES_OF_A_PAGE)
                VirtualDay.advance(3_000)
            }
        }
        val lesson = tablet.costs() - before
        val minutes = (VirtualDay.now - began) / MINUTE
        tablet.back()
        VirtualDay.advance(2 * MINUTE)
        val afterwards = tablet.costs() - before
        val area = canvas.width.toDouble() * canvas.height
        Budget("Half a lesson of writing, ${pen.strokes} strokes in $lines lines").apply {
            atMost("ink on the disk after the pen has left the paper, ms", pen.longestUnsafe, 200)
            atMost("saves of page files", lesson[Count.SAVE], 110, "a stroke waits five seconds for the page file at most: a line that takes longer has two or three of them")
            atMost("bytes of page files and logs", lesson.pageBytes, 4_000_000)
            atMost("forced writes of them", lesson.forced, pen.strokes + 5 * lesson[Count.SAVE])
            atLeast("forced writes of them", lesson.forced, pen.strokes, "every stroke has its own")
            atMost("descriptions of the notebook", lesson.ownFiles[DocumentFiles.DESCRIPTION] ?: 0, 1 + lines / LINES_OF_A_PAGE + minutes / 5, "one with each page that is new, and every five minutes")
            atMost("other files of the app itself", lesson.ownFiles.filterKeys { it != DocumentFiles.DESCRIPTION }.values.sum(), minutes / 20, "an earlier state of a page every twenty minutes")
            atMost("commits of the database", lesson.commits, lesson[Count.SAVE] + 5)
            atMost("the pages are drawn anew", lesson[Count.DRAW_PAGES], 3 * pen.strokes)
            atMost("the pages are drawn anew while nobody touches them", pen.redrawnAtRest, 0)
            atMost("percent of the canvas that is drawn in a frame of a stroke", 100 * pen.strokePixels / pen.strokeFrames / area, 3)
            atMost("percent of the canvas that is drawn for a stroke, all its frames together", 100.0 * pen.strokePixels / pen.strokes / area, 7)
            atMost("the window is drawn", lesson.frames, 10 * pen.strokes)
            atMost("compositions", lesson.compositions, lesson[Count.SAVE] + 5)
            atMost("tiles", lesson[Count.TILE], pen.touchedTiles)
            atMost("lines read while the page is open", lesson[Count.LINE], 0)
            atMost("lines read after it was closed", afterwards[Count.LINE], 1.2 * lines)
            atMost("small pictures of the pages", lesson[Count.THUMBNAIL], 0)
            check()
        }
        assertTrue("every line can be found", afterwards[Count.LINE] >= lines)
        tablet.checkInk()
    }

    /** A word with everything that follows the pen: ink, and what is gone when the pen has left. */
    @Test
    fun a_word_with_each_tool() = Tablet(MORNING).use { tablet ->
        val doc = tablet.notebook("Physik")
        tablet.launch()
        val canvas = tablet.open(doc)
        val area = canvas.width.toDouble() * canvas.height
        val budget = Budget("A word with each tool")
        for ((i, tool) in listOf(Tool.PEN, Tool.HIGHLIGHTER, Tool.SHAPE, Tool.LASER, Tool.LASSO).withIndex()) {
            canvas.controller.selectTool(tool)
            VirtualDay.advance(10_000)
            val before = tablet.costs()
            tablet.pen.word(canvas, random, Pen.LINES[2 * i], ink = tool != Tool.LASER && tool != Tool.LASSO)
            VirtualDay.advance(3_000)
            val word = tablet.costs() - before
            val percent = 100 * word[Count.OVERLAY_PIXELS] / word[Count.DRAW_OVERLAY].toDouble() / area
            if (tool == Tool.LASSO) {
                budget.atMost("$tool: percent of the canvas that is drawn in a frame", percent, 5, "its line lies around all that is caught")
            } else {
                budget.atMost("$tool: percent of the canvas that is drawn in a frame", percent, 3)
            }
            budget.atLeast("$tool: is drawn", word[Count.DRAW_OVERLAY], 20)
        }
        budget.check()
    }

    /** A worksheet whose text is marked, that is looked through and then lies there: what it takes to know its printed lines. */
    @Test
    fun a_worksheet() = Tablet(MORNING).use { tablet ->
        val doc = tablet.worksheet("Arbeitsblatt", pages = 4, PdfFixtures.copy(PrintedPages.PDF).readBytes())
        tablet.launch()
        val canvas = tablet.open(doc)
        val controller = canvas.controller
        val budget = Budget("A worksheet")
        fun costs(what: () -> Unit): Costs {
            val before = tablet.costs()
            what()
            return tablet.costs() - before
        }
        fun leaf(waitMs: Long) {
            for (page in listOf(1, 2, 3, 0)) {
                controller.scrollToPage(page, animate = false)
                VirtualDay.advance(waitMs)
            }
        }

        val written = costs {
            leaf(5_000)
            tablet.pen.line(canvas, random, Pen.LINES[21], words = 2)
        }
        budget.atMost("the PDF is read for the pen", written[Count.PRINT_READ], 0)
        controller.selectTool(Tool.HIGHLIGHTER)
        val seen = costs { VirtualDay.advance(5_000) }
        budget.atMost("the PDF is read for the highlighter", seen[Count.PRINT_READ], 1)
        budget.atLeast("it is read", seen[Count.PRINT_READ], 1)

        val rows = PrintedPages.rows(PrintedPages.WORKSHEET).filter { it.r - it.l > 200 }.take(12)
        val pixels = tablet.pen.strokePixels
        val frames = tablet.pen.strokeFrames
        val marked = costs {
            for (row in rows) {
                tablet.pen.mark(canvas, row.l, row.r, row.middle)
                VirtualDay.advance(3_000)
            }
        }
        val percent = 100 * (tablet.pen.strokePixels - pixels) / (tablet.pen.strokeFrames - frames) / (canvas.width.toDouble() * canvas.height)
        budget.atMost("the PDF is read while something is marked", marked[Count.PRINT_READ], 0)
        budget.atMost("percent of the canvas that is drawn in a frame of a mark", percent, 3)
        budget.atMost("the pages are drawn anew for ${rows.size} marks", marked[Count.DRAW_PAGES], 3 * rows.size)

        VirtualDay.advance(2 * MINUTE)
        val rest = costs { VirtualDay.advance(10 * MINUTE) }
        budget.atMost("ten minutes in which nobody touches it: frames", rest.frames, 0)
        budget.atMost("ten minutes in which nobody touches it: wakes up", rest.wakeUps, 1, "three minutes after something was written the index looks once for pages that were left")
        budget.atMost("the PDF is read when its pages are turned over", costs { leaf(200); VirtualDay.advance(5_000) }[Count.PRINT_READ], 0)
        budget.atMost("something is read beside the pen", tablet.besideThePen, 0)
        budget.check()

        val marks = PrintedPages.marks(controller.slots[0].engine!!.handle)
        assertEquals(rows.size, marks.size)
        for ((row, mark) in rows.zip(marks)) {
            assertEquals("a mark has the height of its line", row.t, mark.top, 0.1f)
            assertEquals("a mark has the height of its line", row.b, mark.bottom, 0.1f)
        }
    }

    /**
     * A straight line of five centimetres where something lies on the page: along the set square, across
     * its glass, over the axes of a graph. Each costs what the same line costs on the empty page.
     */
    @Test
    fun a_line_where_something_lies() = Tablet(MORNING).use { tablet ->
        val doc = tablet.notebook("Physik")
        tablet.launch()
        val canvas = tablet.open(doc)
        val controller = canvas.controller
        val area = canvas.width.toDouble() * canvas.height
        val budget = Budget("A line where something lies")
        val mm = SetSquareShape.PT_PER_MM
        /** From ([x], [y]) on; how much of the canvas one frame draws and all of them together. */
        fun line(what: String, x: Float, y: Float, dx: Float, dy: Float, perFrame: Double, whole: Double, because: String = ""): Pair<Double, Double> {
            VirtualDay.advance(5_000)
            val before = tablet.costs()
            val drawn = tablet.pen.straight(canvas, x, y, x + dx, y + dy, ms = 800)
            VirtualDay.advance(3_000)
            val line = tablet.costs() - before
            val frame = 100 * drawn[Count.OVERLAY_PIXELS] / drawn[Count.DRAW_OVERLAY].toDouble() / area
            val all = 100 * line[Count.OVERLAY_PIXELS] / area
            budget.atMost("$what: percent of the canvas that is drawn in a frame", frame, perFrame)
            budget.atMost("$what: percent of the canvas for the line and all that follows", all, whole, because)
            budget.atMost("$what: compositions while the pen draws", drawn.compositions, 0)
            budget.atMost("$what: compositions with what follows", line.compositions, 2, because = "the first one lets undo be tapped")
            budget.atLeast("$what: is drawn", drawn[Count.DRAW_OVERLAY], 10)
            return frame to all
        }
        val scaleOfPage = controller.viewport.scale
        val xOfPage = controller.viewport.tx
        val level = line("nothing", 100f, 700f, 50 * mm, 0f, perFrame = 3.0, whole = 60.0)
        val slanted = line("nothing, slanted", 100f, 700f, 35 * mm, -35 * mm, perFrame = 3.0, whole = 60.0)

        controller.setSquare.set(true)
        tablet.wait("the set square") { controller.setSquare.square != null }
        VirtualDay.advance(5_000)
        val (x, y) = controller.setSquare.square!!.pose
        val fades = "the millimetres it was drawn over fade"
        line("along its long edge", x - 25 * mm, y + 1.5f * mm, 50 * mm, 0f, level.first * 1.1, level.second * 4, fades)
        line("along its left edge", x - 61 * mm, y - 21 * mm, 35 * mm, -35 * mm, slanted.first * 1.1, slanted.second * 4, fades)
        line("across the glass", x - 25 * mm, y - 20 * mm, 50 * mm, 0f, level.first * 1.1, level.second * 1.1)
        controller.setSquare.putAway()

        controller.scope.launch { controller.graphDesk.start(barBottom = 0f, isNarrow = false) }
        tablet.wait("the keyboard of a graph") { controller.graphs.session != null }
        VirtualDay.advance(5_000)
        val graph = controller.graphs.session!!
        // beside the keyboard the page is larger, and so is a line on it: it is measured at the size of the others
        controller.viewport.run {
            val y = controller.pageTop(controller.slots[0]) + graph.originY
            ty += (scale - scaleOfPage) * y
            scale = scaleOfPage
            tx = xOfPage
        }
        controller.onViewportChanged()
        controller.onViewportSettled()
        VirtualDay.advance(5_000)
        line("over the axes", graph.originX - 25 * mm, graph.originY - 20f, 50 * mm, 0f, level.first * 1.1, level.second * 1.1)
        budget.check()
    }

    /** What is on the screen while somebody listens, thinks or is somewhere else. */
    @Test
    fun nobody_touches_it() = Tablet(MORNING).use { tablet ->
        val app = tablet.app
        val first = tablet.notebook("Physik", pages = 3)
        tablet.notebook("Mathe", pages = 3)
        val budget = Budget("Ten minutes in which nobody touches the tablet")

        fun rest(state: String, wakeUps: Int = 0, frames: Int = 0, because: String = "") {
            VirtualDay.advance(2 * MINUTE)
            val before = tablet.costs()
            VirtualDay.advance(10 * MINUTE)
            val spent = tablet.costs() - before
            budget.atMost("$state: wakes up", spent.wakeUps, wakeUps, because)
            budget.atMost("$state: frames", spent.frames, frames, if (frames > 0) because else "")
            budget.atMost("$state: the canvas is drawn", spent[Count.DRAW_PAGES] + spent[Count.DRAW_OVERLAY], 0)
            budget.atMost("$state: bytes and commits", spent.pageBytes + spent[Count.ARCHIVE_BYTES] + spent[Count.SENT_BYTES] + spent.commits, 0)
        }

        tablet.launch()
        rest("the library", wakeUps = 40, frames = 10, because = "\"5 min ago\" is ten times something else in ten minutes: a timer, and three frames until it is there")
        // The first time on a day the home screen gets its pictures.
        tablet.cover()
        VirtualDay.advance(2 * MINUTE)
        tablet.uncover()
        VirtualDay.advance(2 * MINUTE)
        val shown = tablet.costs()
        tablet.cover()
        VirtualDay.advance(10 * MINUTE)
        val covered = tablet.costs() - shown
        budget.atMost("the display goes off and nothing has changed: wakes up", covered.wakeUps, 4, "the window goes, the app learns of it, the index looks, the library is let go of")
        budget.atMost("the display goes off and nothing has changed: bytes and commits", covered.pageBytes + covered[Count.ARCHIVE_BYTES] + covered[Count.SENT_BYTES] + covered.commits, 0)
        tablet.uncover()
        val canvas = tablet.open(first)
        val controller = canvas.controller
        tablet.pen.line(canvas, random, Pen.LINES[0])
        val index = "three minutes after something was written the index looks once for pages that were left"
        rest("a page", wakeUps = 1, because = index)

        tablet.pen.hover(canvas, 300f, 300f)
        VirtualDay.advance(100)
        val before = tablet.costs()
        repeat(100) {
            tablet.pen.hover(canvas, 300f, 300f)
            VirtualDay.advance(Tablet.FRAME_MS)
        }
        budget.atMost("the pen is held above the page and does not move: frames", (tablet.costs() - before).frames, 0)
        tablet.pen.hoverAway(canvas)

        controller.setSquare.set(true)
        tablet.wait("the set square") { controller.setSquare.square != null }
        rest("a page with the set square on it")
        controller.scope.launch { controller.graphDesk.start(barBottom = 0f, isNarrow = false) }
        tablet.wait("the keyboard of a graph") { controller.graphs.session != null }
        rest("a graph and its keyboard")
        controller.graphs.cancel()
        controller.setSquare.putAway()
        val slot = controller.slots[0]
        controller.makeRoom.look(controller.toScreenX(slot, 300f), controller.toScreenY(slot, 20f))
        tablet.wait("a gap") { controller.makeRoom.canOpen }
        controller.makeRoom.open()
        rest("the line of making room")
        assertTrue(controller.makeRoom.grip.isShown)
        controller.makeRoom.close()

        controller.selectAllOnCurrentPage()
        assertTrue(controller.selection.value != null)
        rest("a selection")
        controller.clearSelection()

        controller.selectTool(Tool.TEXT)
        tablet.pen.tap(canvas, 300f, 780f)
        assertTrue(controller.textEdit.value != null)
        rest("a text box", wakeUps = 2_400, frames = 1_200, because = "the caret of the system blinks twice a second")
        controller.finishTextEditing()
        controller.selectTool(Tool.PEN)

        tablet.press("More")
        tablet.press("Adjust pages")
        tablet.press("Paper")
        rest("a sheet")
        tablet.dismiss()

        app.audio.startRecording(first, null)
        rest(
            "a recording of somebody who speaks", wakeUps = 36_600, frames = 12_001,
            because = "the time and the level twenty times a second: a timer and the frame, and once a second what was recorded is forced to the disk",
        )
        tablet.cover()
        rest("a recording with the display off", wakeUps = 600, because = "once a second what was recorded is forced to the disk")
        tablet.uncover()
        app.audio.stopRecording()
        VirtualDay.advance(1_000)
        val recording = VirtualDay.doing { app.db.recordingDao().getForDocument(first) }.single()
        app.audio.play(recording.id)
        VirtualDay.advance(5_000)
        app.audio.pause()
        rest("a recording that waits")
        app.audio.stopPlayback()

        tablet.press("More")
        tablet.press("Add a second notebook")
        rest("a half that asks for a second notebook", wakeUps = 1, because = index)
        tablet.press("Mathe")
        tablet.wait("two notebooks") { tablet.canvases.size == 2 }
        rest("two notebooks side by side", wakeUps = 1, because = index)

        // What was written and recorded goes into the copy on the tablet, an hour after the last one.
        tablet.cover()
        VirtualDay.advance(HOUR)
        tablet.uncover()
        controller.selectTool(Tool.LASER)
        tablet.pen.tap(canvas, 300f, 300f)
        VirtualDay.advance(300)
        tablet.cover()
        rest("the display is off and the laser was on the page")
        budget.check()
    }

    /**
     * From half past seven to half past seven: eight lessons with the display going off in between, a
     * worksheet, a recording, photos, a whiteboard, lessons without Wi-Fi, a process that is killed
     * while somebody writes, an evening with little battery and a night at the charger. The tablet has
     * been in use before: there are copies of everything.
     */
    @Test
    fun a_day() = Tablet(MORNING - 12 * HOUR).use { tablet ->
        val pen = tablet.pen
        val subjects = listOf("Physik", "Mathe", "Deutsch", "Englisch", "Biologie", "Geschichte", "Kunst", "Chemie").map { tablet.notebook(it, pages = 2) }
        val worksheet = tablet.worksheet("Arbeitsblatt", pages = 3)
        val whiteboard = tablet.notebook("Mindmap", type = DocumentType.WHITEBOARD)
        tablet.notebook("Klasse 9", pages = 3)
        tablet.power(80, charging = true)
        tablet.launch()
        tablet.cover()
        VirtualDay.advance(MORNING - VirtualDay.now)
        tablet.power(100, charging = false)
        tablet.forget()

        val changes = HashMap<String, ArrayList<Long>>()
        fun change(doc: String, by: () -> Unit) {
            changes.getOrPut(doc) { ArrayList() } += VirtualDay.now
            by()
            changes.getValue(doc) += VirtualDay.now
        }
        var lines = 0
        fun write(canvas: CanvasHostView, doc: String, top: Float, left: Float = Pen.LEFT) = change(doc) {
            pen.line(canvas, random, top, left, words = 2, listen = 2 * MINUTE..4 * MINUTE)
            lines++
        }
        var withWidget = 0
        fun leave() {
            tablet.cover()
            if (tablet.hasWidget) withWidget++
        }
        val before = tablet.costs()

        for (lesson in 1..8) {
            VirtualDay.advance(MORNING + 30 * MINUTE + (lesson - 1) * 55 * MINUTE - VirtualDay.now)
            tablet.wifi(lesson !in setOf(2, 3, 6))
            val doc = if (lesson == 2) worksheet else subjects[lesson - 1]
            tablet.uncover()
            var canvas = tablet.open(doc)
            repeat(4) { i ->
                if (lesson == 4 && i == 3) tablet.app.audio.startRecording(doc, null)
                write(canvas, doc, Pen.LINES[4 + lesson + i])
                if (i == 1 || i == 3) {
                    leave()
                    VirtualDay.advance(random.nextLong(10_000, 5 * MINUTE))
                    tablet.checkInk()
                    tablet.uncover()
                }
            }
            if (lesson == 4) {
                // It writes, and is gone: the last stroke is as old as ink may ever be before it is on the disk.
                change(doc) { pen.word(canvas, random, Pen.LINES[14]) }
                lines++
                VirtualDay.advance(200)
                tablet.kill()
                tablet.checkInk()
                canvas = tablet.open(doc)
                pen.checkInk(canvas)
            }
            if (lesson == 5) {
                change(doc) {
                    repeat(10) { i ->
                        canvas.controller.insertImage(Uri.fromFile(tablet.photo(i)))
                        VirtualDay.advance(3_000)
                    }
                }
                canvas.controller.clearSelection()
                VirtualDay.advance(500)
                tablet.back()
                canvas = tablet.open(whiteboard)
                val page = canvas.controller.slots.single()
                repeat(3) { write(canvas, whiteboard, canvas.controller.toPageY(page, 600f + it * 100), canvas.controller.toPageX(page, 200f)) }
            }
            tablet.back()
            leave()
            if (lesson == 5) tablet.placeWidget()
        }
        tablet.wifi(true)
        VirtualDay.advance(MORNING + 10 * HOUR + 30 * MINUTE - VirtualDay.now)
        tablet.power(25, charging = false)
        VirtualDay.advance(3 * HOUR + 30 * MINUTE)
        val onBattery = tablet.syncs
        val archives = tablet.archives
        val again = tablet.looks.values.sumOf { it - 1 }
        tablet.power(25, charging = true)
        VirtualDay.advance(10 * HOUR)

        tablet.checkInk()
        val day = tablet.costs() - before
        Budget("A day at school, ${pen.strokes} strokes").apply {
            atMost("ink on the disk after the pen has left the paper, ms", pen.longestUnsafe, 200)
            atMost("requests without a network", tablet.requestsWithoutNetwork, 0)
            atMost("requests to the server for a backup", day[Count.REQUEST].toDouble() / tablet.syncs, 11)
            val files = HashMap(day.ownFiles)
            atMost("copies of the database", files.remove(DatabaseCopies.INFO) ?: 0, 1)
            atMost("descriptions of a notebook", files.remove(DocumentFiles.DESCRIPTION) ?: 0, 36, "one with something new in it each time the app is left, and every five minutes")
            atMost("states of the backups", listOf(ServerBackup.STATE_FILE, TabletCopy.STATE_FILE).sumOf { files.remove(it) ?: 0 }, 140, "after each archive: it is not sent once more when the process ends")
            atMost("other files of the app itself", files.values.sum(), 70)
            atMost("backups to the server on battery", onBattery, 15, "one each time the tablet is covered in the network of the school: it may leave it the next minute")
            for ((forServer, name, inAnHour) in listOf(Triple(true, "uploads to the server", 3), Triple(false, "copies on the tablet", 1))) {
                val all = tablet.archives.filter { it.forServer == forServer }.groupBy { it.doc }
                atMost("$name of a notebook that has not changed since the last one", all.entries.sumOf { (doc, times) -> needless(times.map { it.at }, changes[doc].orEmpty()) }, 0)
                atMost("$name of the same notebook in an hour on battery", archives.filter { it.forServer == forServer }.groupBy { it.doc }.values.maxOf { mostInAnHour(it.map { archive -> archive.at }) }, inAnHour)
            }
            atMost("page files looked at again on battery although they have not changed", again, 0)
            atMost("looks at a page file that has not changed, with those at the charger", tablet.looks.values.max(), 2, "at the charger once more what nobody has read for 8 hours: damage has to be found while there are copies")
            atMost("lines of handwriting read", day[Count.LINE], 1.2 * lines)
            atMost("a widget is drawn when the app is left", tablet.widgetUpdates, withWidget)
            atMost("heavy work beside the pen", tablet.besideThePen, 0)
            atMost("heavy work outside of its turn", tablet.outOfTurn, 1, "after the process was killed the page that was being written on is looked at before anything else")
            check()
        }
        val morning = VirtualDay.doing { tablet.app.upkeep.state() }
        assertEquals("the server has everything", false, morning.server!!.changed)
        assertEquals("the copy on the tablet has everything", false, morning.copy!!.changed)
    }

    /** The settings outlive a tablet of these tests: the next one would have the laser in its hand that the one before has left. */
    @Test
    fun a_new_tablet_has_nothing_of_the_one_before() {
        Tablet(MORNING).use { tablet ->
            VirtualDay.doing {
                tablet.app.settings.update { it.copy(adaptInk = !it.adaptInk) }
                tablet.app.settings.updateToolState { it.copy(active = Tool.LASER) }
            }
        }
        ApplicationProvider.getApplicationContext<BetterNotesApp>().onCreate()
        Tablet(MORNING).use { tablet ->
            assertEquals(ToolState(), tablet.app.settings.toolState.value)
            assertEquals(AppSettings(stylusSeen = true, onboardingDone = true), tablet.app.settings.settings.value)
        }
    }

    /** How many of the archives made at [times] hold nothing that the one before did not hold. */
    private fun needless(times: List<Long>, changes: List<Long>) = times.indices.count { i -> changes.none { it in (if (i == 0) 0 else times[i - 1])..times[i] } }

    private fun mostInAnHour(times: List<Long>) = times.maxOf { from -> times.count { it - from in 0 until HOUR } }

    private companion object {
        /** A Wednesday, half past seven. */
        val MORNING = LocalDateTime.of(2026, 2, 25, 7, 30).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        const val MINUTE = 60_000L
        const val HOUR = 60 * MINUTE

        const val STROKES_OF_A_LESSON = 2_160
        const val LINES_OF_A_PAGE = 16
    }
}
