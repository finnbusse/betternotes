package de.finnbusse.betternotes.feature.editor.graph

import android.app.Application
import android.widget.EditText
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.data.StateRestored
import de.finnbusse.betternotes.core.data.safety.DiskImage
import de.finnbusse.betternotes.core.data.safety.SafeLibrary
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.core.model.EraserMode
import de.finnbusse.betternotes.core.model.PageSpec
import de.finnbusse.betternotes.core.model.PaperColors
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.core.model.TextPayload
import de.finnbusse.betternotes.core.model.Tool
import de.finnbusse.betternotes.feature.editor.canvas.CanvasHarness
import de.finnbusse.betternotes.feature.editor.canvas.SharedPages
import de.finnbusse.betternotes.feature.editor.canvas.resetSettings
import de.finnbusse.betternotes.feature.editor.canvas.trace
import de.finnbusse.betternotes.feature.editor.canvas.waitUntil
import de.finnbusse.betternotes.feature.editor.canvas.warmUpNativeGraphics
import de.finnbusse.betternotes.feature.editor.chrome.PageActions
import de.finnbusse.betternotes.feature.settings.backup.BackupManager
import de.finnbusse.betternotes.feature.settings.backup.RestoreResult
import de.finnbusse.betternotes.testing.RealInk
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.Duration
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowChoreographer

/** One half is in the middle of something, and something happens to its page: whatever was on the page is on it afterwards, once, and what the app keeps is what is seen. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = Application::class, qualifiers = "de-w1280dp-h800dp-land-mdpi")
internal class MeanwhileTest {
    private lateinit var library: SafeLibrary
    private val app get() = library.app
    private lateinit var docId: String
    private lateinit var pageId: String
    private val panes = ArrayList<CanvasHarness>()
    private val h get() = panes[0]
    private val o get() = panes[1]
    private val told = StringBuilder()

    private data class Sheet(val times: List<Long>, val texts: List<String>, val notes: List<String>) {
        /** What nothing of all this may take away: the handwriting, a graph, a text. */
        val hand get() = times.filter { it in HAND }.sorted()
    }

    private fun sheet(docId: String, id: String): Sheet = runBlocking {
        app.pageStore.withPage(docId, id, allowReadOnly = true) { ep ->
            val page = ep.handle
            val knobs = NativeEngine.plotKnobs(page).toList().chunked(11)
            for (k in knobs) if (NativeEngine.plotAt(page, KnobSpot.read(k.toFloatArray()).single().askX, KnobSpot.read(k.toFloatArray()).single().askY, 0f, FloatArray(11)) == null) told.append(" (unread ${k[0].toInt().toChar()} at ${k.drop(2)})")
            Sheet(
                NativeEngine.elementIds(page).map { NativeEngine.elementTime(page, it) },
                knobs.filter { it[0] == 'a'.code.toFloat() }.mapNotNull { k ->
                    val spot = KnobSpot.read(k.toFloatArray()).single()
                    NativeEngine.plotAt(page, spot.askX, spot.askY, 0f, FloatArray(11))
                },
                Regex("\"text\\\\*\":\\\\*\"([^\"\\\\]*)").findAll(NativeEngine.elementsJson(page, NativeEngine.KIND_TEXT)).map { it.groupValues[1] }.toList(),
            )
        }
    }

    private fun all(docId: String = this.docId): List<Pair<String, Sheet>> = library.pageIds(docId).map { it to sheet(docId, it) }

    /** What is not the same: of a page with a graph most is, and a list of all of it says nothing. */
    private fun difference(before: List<Pair<String, Sheet>>, after: List<Pair<String, Sheet>>): List<String> {
        val pages = before.map { it.first }
        if (pages != after.map { it.first }) return listOf("the pages $pages are ${after.map { it.first }}")
        return before.zip(after).filter { (a, b) -> a != b }.map { (a, b) ->
            val (was, now) = a.second to b.second
            "page ${pages.indexOf(a.first)}: ${was.times.size} elements are ${now.times.size}, gone ${was.times - now.times.toSet()}, new ${now.times - was.times.toSet()}, " +
                "graphs ${was.texts} are ${now.texts}, texts ${was.notes} are ${now.notes}"
        }
    }

    private fun open() {
        repeat(2) {
            ShadowChoreographer.setPaused(false)
            panes += CanvasHarness(app, docId)
            ShadowChoreographer.setPaused(true)
            ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        }
        panes.forEach { it.controller.input.classifier.touchSlop = 8f; rest() }
    }

    private fun rest() {
        panes.forEach { it.advance(300) }
        waitUntil(message = "the pages rest") {
            panes.forEach { p -> p.advance(16); p.renderPages() }
            panes.all { p -> p.controller.isRenderIdle && p.controller.makeRoom.isIdle && (!p.controller.knobs.showsInk || p.controller.knobs.isPulled) }
        }
        panes.forEach { it.advance(700) }
    }

    /** Without waiting for what is held. */
    private fun pass(ms: Long = 500) {
        for (i in 0 until ms / 16) panes.forEach { it.advance(16) }
        Thread.sleep(60)
        panes.forEach { it.advance(16); it.idle() }
    }

    private fun view(p: CanvasHarness, page: Int, y: Float) = with(p.controller) {
        val slot = slots[page]
        animator.stop()
        viewport.scale = 1.3f
        viewport.tx = (viewport.width - 595f * 1.3f) / 2 - pageLeft(slot) * 1.3f
        viewport.ty = 60f - (pageTop(slot) + (y - 200f).coerceIn(0f, 380f)) * 1.3f
        onViewportChanged()
        onViewportSettled()
        waitUntil(message = "the page is there") { p.advance(16); slot.engine != null }
    }

    private fun spec(x: Float, y: Float) = """
        origin $x $y
        ticks 28.3465 28.3465
        units 1 1
        area ${x - 90.04f} ${y - 99.04f} ${x + 99.04f} ${y + 90.04f}
        let a 1.5
        let b -1
        axes ff1f1f1f 0.95
        graph ff1b4fd8 1.9 solid a*x^(2)-2
        graph ffc62828 1.9 solid b*x
        name ff1b4fd8 f a*x^(2)-2
        name ffc62828 g b*x
        slider ff1f1f1f 1.9 a -3 3 1 ${x + 220f} ${y - 60f}
        slider ff1f1f1f 1.9 b -3 3 1 ${x + 220f} ${y - 16f}
    """.trimIndent() + "\n"

    /** A notebook of three pages: handwriting, a graph and a text on the first, handwriting on the second. */
    private fun fresh() {
        docId = runBlocking {
            val doc = app.library.createDocument(DocumentType.NOTEBOOK, "Heft", spec = PageSpec(595f, 842f, PaperTemplate.RULED, PaperColors.WHITE))
            app.pages.addPage(doc.id, position = 1, spec = PageSpec(595f, 842f, PaperTemplate.RULED, PaperColors.WHITE))
            app.pages.addPage(doc.id, position = 2, spec = PageSpec(595f, 842f, PaperTemplate.RULED, PaperColors.WHITE))
            doc.id
        }
        val ids = library.pageIds(docId)
        pageId = ids[0]
        fun line(page: Long, y: Float, time: Long) {
            val s = NativeEngine.strokeBegin(page, NativeEngine.BRUSH_BALLPOINT, 0xFF1F1F1F.toInt(), 1.4f, 0.3f, 0, time)
            val pts = FloatArray(30 * 5) { i -> when (i % 5) { 0 -> 60f + i / 5 * 3; 1 -> y + (i / 5 % 4) * 3; 2 -> 0.5f; 4 -> i / 5 * 8f; else -> 0f } }
            NativeEngine.strokeAdd(s, pts, 30, null, 0)
            NativeEngine.strokeEnd(s, FloatArray(4))
        }
        RealInk.fill(app, docId, ids[0]) { p ->
            for (i in 0 until 12) line(p, 80f + 24f * i, HAND.first + i)
            RealInk.text(p, 330f, 90f, 160f, 30f, TextPayload(text = "Merksatz"))
        }
        // an earlier state without the graph
        runBlocking { app.earlierStates.keepPresent(docId, ids[0]) }
        RealInk.fill(app, docId, ids[0]) { p ->
            assertTrue(NativeEngine.plotCommit(p, spec(180f, 520f), 1000L, FloatArray(4)) > 0)
            for (i in 0 until 6) line(p, 650f + 24f * i, HAND.first + 20 + i)
        }
        RealInk.fill(app, docId, ids[1]) { p -> for (i in 0 until 10) line(p, 80f + 24f * i, HAND.first + 40 + i) }
        runBlocking { app.pageStore.flushAll() }
        open()
    }

    private fun end() {
        ShadowChoreographer.setPaused(false)
        val docs = panes.map { it.docId }.distinct()
        val pages = docs.flatMap { library.pageIds(it) }
        panes.forEach { it.close() }
        waitUntil(message = "the pages are given back") { panes.forEach { it.advance(16) }; pages.none { app.pageStore.isOpen(it) } }
        runBlocking { app.pageStore.awaitClosed() }
        panes.clear()
    }

    // ------------------------------------------------------------------------------ what one half is in the middle of

    private class State(val name: String, val begin: () -> Unit, val finish: () -> Unit)

    private fun frame(p: CanvasHarness, ms: Long = 16) {
        for (i in 0 until (ms + 15) / 16) {
            waitUntil(message = "pictures") { p.controller.knobs.isIdle }
            p.advance(16)
        }
        p.idle()
    }

    private fun states(): List<State> = listOf(
        State("a knob is held and pulled", {
            view(h, 0, 500f)
            rest()
            h.configure { it.copy(active = Tool.PEN) }
            val spot = h.controller.knobs.spotsOf(h.slot(0)).single { it.letter == 'a' }
            val y = h.sy(spot.y)
            var x = h.sx(spot.x)
            h.press(x, y)
            frame(h)
            repeat(3) { x += 3f; h.slide(x, y); frame(h) }
            repeat(6) { x -= 9f; h.slide(x, y); frame(h) }
            frame(h, 200)
            assertTrue("held", h.controller.knobs.isPulled)
        }, { h.lift() }),
        State("the graph is open and changed", {
            view(h, 0, 500f)
            rest()
            val spot = h.controller.knobs.spotsOf(h.slot(0)).single { it.letter == 'a' }
            assertTrue(h.controller.graphDesk.finished.open(KnobValue(h.slot().id, 'a', spot.askX, spot.askY)))
            frame(h, 100)
            h.controller.graphs.session!!.countSlider('a', 5)
            frame(h, 300)
            assertTrue(h.controller.graphs.session!!.isChanged)
        }, { if (h.controller.graphs.session != null && !h.controller.graphs.insert()) h.controller.graphs.cancel() }),
        State("a new graph is typed", {
            view(h, 0, 300f)
            rest()
            h.controller.scope.launch { h.controller.graphDesk.start(barBottom = 0f, isNarrow = false) }
            waitUntil(message = "the keyboard") { h.advance(16); h.controller.graphs.session != null }
            h.controller.graphs.session!!.press("0 , 5 x + 1")
            frame(h, 300)
        }, { if (h.controller.graphs.session != null && !h.controller.graphs.insert()) h.controller.graphs.cancel() }),
        State("lines hang on the finger", {
            view(h, 0, 200f)
            rest()
            val room = h.controller.makeRoom
            room.look(h.sx(300f), h.sy(210f))
            waitUntil(message = "the line is read") { h.advance(16); room.canOpen }
            assertTrue(room.open())
            rest()
            h.advance(400)
            var y = room.grip.y
            h.press(room.grip.x, y)
            frame(h)
            repeat(8) { y += 16f; h.slide(room.grip.x, y); frame(h) }
        }, { h.lift() }),
        State("lines are about to go to a new page", {
            view(h, 0, 200f)
            rest()
            val room = h.controller.makeRoom
            room.look(h.sx(300f), h.sy(210f))
            waitUntil(message = "the line is read") { h.advance(16); room.canOpen }
            assertTrue(room.open())
            rest()
            h.advance(400)
            var y = room.grip.y
            h.press(room.grip.x, y)
            frame(h)
            repeat(12) { y += 34f; h.slide(room.grip.x, y); frame(h) }
        }, { h.lift() }),
        State("a text is typed", {
            view(h, 0, 200f)
            rest()
            val id = NativeEngine.elementHit(h.handle, 400f, 100f, 4f, NativeEngine.KIND_TEXT)
            assertTrue(id != 0L)
            h.controller.textEditor.edit(h.slot(), id)
            pass(200)
            val field = (0 until h.view.childCount).map { h.view.getChildAt(it) }.filterIsInstance<EditText>().single()
            field.append(" und mehr")
            // so long that the box has handed it on
            pass(900)
        }, { h.controller.textEditor.finish() }),
    )

    // ------------------------------------------------------------------------------ what happens to the page

    /** @param copies how often what was on the page is there afterwards */
    private class Event(val name: String, val copies: Int, val isInTheOtherNotebook: Boolean = false, val happens: () -> Unit)

    private var target = ""

    private fun main(block: suspend () -> Unit) {
        var done: Result<Unit>? = null
        app.scope.launch(Dispatchers.Main.immediate) { done = runCatching { block() } }
        waitUntil(timeoutMs = 20_000, message = "it is done") { panes.forEach { it.advance(16) }; done != null }
        done!!.getOrThrow()
    }

    private fun events(): List<Event> = listOf(
        Event("nothing", 1) {},
        Event("the page is deleted and brought back", 1) {
            main {
                val gone = PageActions(app, docId).delete(listOf(pageId))
                panes.forEach { it.advance(400) }
                app.pages.restorePages(gone)
            }
        },
        Event("the page is deleted, looked for, and comes out of the trash", 1) {
            main { PageActions(app, docId).delete(listOf(pageId)) }
            waitUntil(message = "gone") { panes.all { p -> p.advance(16); p.controller.slot(pageId) == null } }
            pass()
            main { app.trash.refresh(); assertEquals(0, app.trash.restore(app.trash.items.value.filter { it.id == pageId }).failed) }
        },
        Event("the page moves to another notebook", 1, isInTheOtherNotebook = true) {
            main { target = app.library.createDocument(DocumentType.NOTEBOOK, "Anderes").id; PageActions(app, docId).transfer(listOf(pageId), target, move = true) }
        },
        Event("the page moves away and back", 1) {
            main {
                val to = app.library.createDocument(DocumentType.NOTEBOOK, "Anderes").id
                val transfer = PageActions(app, docId).transfer(listOf(pageId), to, move = true)
                panes.forEach { it.advance(200) }
                app.pages.undoTransfer(transfer)
            }
        },
        Event("the page is duplicated", 2) { main { PageActions(app, docId).duplicate(listOf(pageId)) } },
        Event("an earlier state comes back, and that is undone in the other half", 1) {
            main {
                SharedPages.finishTyping(docId, listOf(pageId))
                val state = app.pageHistory.of(docId, pageId).last()
                val done = app.pageHistory.restore(state)
                assertTrue("$done", done is StateRestored.Done)
            }
            pass()
            told.append(" [state: ${sheet(docId, pageId).let { "${it.hand.size}/${it.texts.size}" }}]")
            o.controller.undo()
            waitUntil(message = "undone") { panes.forEach { it.advance(16) }; sheet(docId, pageId).texts.isNotEmpty() }
        },
        Event("the paper gets another colour and format", 1) {
            main { PageActions(app, docId).changePaper(listOf(pageId), PageSpec(595f, 1200f, PaperTemplate.GRID, PaperColors.INK), resize = true) }
        },
        Event("the other half writes on it", 1) {
            view(o, 0, 300f)
            o.configure { it.copy(active = Tool.PEN) }
            o.stroke(trace(420f, 300f, 450f, 310f))
        },
        Event("the other half rubs out something of the graph", 1) {
            view(o, 0, 500f)
            o.configure { it.copy(active = Tool.ERASER, eraserMode = EraserMode.PIXEL, eraserRadius = 5f) }
            o.stroke(trace(120f, 520f, 240f, 530f))
        },
        Event("the other half moves everything", 1) {
            view(o, 0, 300f)
            o.controller.selectAllOnCurrentPage()
            pass(200)
            NativeEngine.selectionTransform(o.handle, floatArrayOf(1f, 0f, 0f, 1f, 8f, -30f), FloatArray(4))
            o.controller.applied(o.slot(), floatArrayOf(0f, 0f, 595f, 842f), 1)
            o.controller.clearSelection()
        },
        Event("the other half makes room above", 1) {
            view(o, 0, 100f)
            val room = o.controller.makeRoom
            room.look(o.sx(300f), o.sy(90f))
            val until = System.currentTimeMillis() + 3000
            while (!room.canOpen && System.currentTimeMillis() < until) { o.advance(16); Thread.sleep(5) }
            if (!room.canOpen || !room.open()) { told.append(" [no room]"); return@Event }
            pass(600)
            var y = room.grip.y
            o.press(room.grip.x, y)
            frame(o)
            repeat(8) { y += 12f; o.slide(room.grip.x, y); frame(o) }
            o.lift()
            pass(800)
            room.close()
        },
        Event("the notebook goes into the trash and comes back", 1) {
            main { app.library.trashDocuments(listOf(docId)); app.library.restoreDocuments(listOf(docId)) }
        },
        Event("a backup is made, and it is all in it", 1) {
            val bytes = ByteArrayOutputStream()
            main { BackupManager(app).exportTo(bytes) }
            backup = bytes.toByteArray()
        },
        Event("the window gets another size", 1) { panes.forEach { it.resize(700, 760) }; pass(800); panes.forEach { it.resize(1280, 800) } },
        Event("the other page is deleted for good", 1) {
            main {
                val other = library.pageIds(docId)[2]
                PageActions(app, docId).delete(listOf(other))
                app.trash.refresh()
                app.trash.deleteForever(app.trash.items.value.filter { it.id == other })
            }
        },
    )

    private var backup: ByteArray? = null

    // ------------------------------------------------------------------------------ all with all

    private fun check(state: State, event: Event, wanted: List<Long>, where: String) {
        val sheets = (all() + if (event.isInTheOtherNotebook) all(target) else emptyList()).map { it.second }
        val hand = sheets.flatMap { it.hand }.sorted()
        val first = wanted.filter { it < HAND.first + 40 }
        val expected = (wanted + List(event.copies - 1) { first }.flatten()).sorted()
        val problems = ArrayList<String>()
        if (hand != expected) problems += "handwriting: ${(expected.toSet() - hand.toSet()).size} lines gone, ${hand.size - hand.toSet().size} twice, ${hand.size} of ${expected.size}"
        told.append(" {" + sheets.joinToString { "${it.times.size}/${it.hand.size}/${it.texts.size}" } + "}")
        val graphs = sheets.flatMap { it.texts }.count { "a*x^(2)" in it }
        if (graphs != event.copies && "rubs out" !in event.name) problems += "graph: $graphs instead of ${event.copies}"
        val notes = sheets.flatMap { it.notes }.filter { "Merksatz" in it }
        if (notes.size != event.copies) problems += "text: $notes"
        if (state.name == "a text is typed" && notes.none { "und mehr" in it }) problems += "typed text is gone: $notes"
        if (problems.isNotEmpty()) throw AssertionError("$where: $problems")
    }

    private fun matrix(states: List<Int>) {
        warmUpNativeGraphics()
        SafeLibrary().use { l ->
            library = l
            l.start()
            resetSettings(app)
            val wrong = ArrayList<String>()
            for (s in states) for (e in events().indices) {
                val state = states()[s]
                val event = events()[e]
                val name = "$s/$e ${state.name}, ${event.name}"
                told.clear()
                backup = null
                try {
                    fresh()
                    val wanted = all().flatMap { it.second.hand }.sorted()
                    state.begin()
                    event.happens()
                    pass(700)
                    state.finish()
                    pass(700)
                    if (h.controller.graphs.session == null) rest() else pass(1000)
                    check(state, event, wanted, "seen")
                    // the app is ended now
                    val before = all()
                    val gone = if (event.isInTheOtherNotebook) all(target) else null
                    Thread.sleep(300)
                    pass(300)
                    runBlocking { app.pageStore.awaitMoved() }
                    val image = DiskImage(library.context, File(library.context.cacheDir, "ended")).take()
                    end()
                    library.restart { image.put() }
                    resetSettings(app)
                    assertEquals("after the end of the app", emptyList<String>(), difference(before, all()))
                    if (gone != null) assertEquals("after the end of the app", emptyList<String>(), difference(gone, all(target)))
                    check(state, event, wanted, "after the end of the app")
                    backup?.let { bytes ->
                        backup = null
                        assertTrue(runBlocking { BackupManager(app).restoreFrom(ByteArrayInputStream(bytes), bytes.size.toLong()) } is RestoreResult.Success)
                        check(state, event, wanted, "in the backup")
                    }
                } catch (t: Throwable) {
                    val message = t.message.orEmpty().take(700)
                    wrong += "$name$told: $message"
                    if (t !is AssertionError) t.printStackTrace(System.out)
                    if (panes.isNotEmpty()) runCatching { end() }.onFailure { panes.clear() }
                    library.restart()
                }
            }
            assertEquals(emptyList<String>(), wrong)
        }
        ShadowChoreographer.setPaused(false)
    }

    @Test fun whileAKnobIsHeld() = matrix(listOf(0))
    @Test fun whileAGraphIsOpen() = matrix(listOf(1))
    @Test fun whileAGraphIsTyped() = matrix(listOf(2))
    @Test fun whileLinesHangOnTheFinger() = matrix(listOf(3, 4))
    @Test fun whileATextIsTyped() = matrix(listOf(5))

    private companion object {
        /** The time of what is written by hand here. */
        val HAND = 5_000_000L..5_000_100L
    }
}
