package de.finnbusse.betternotes.feature.editor.graph

import android.app.Application
import androidx.compose.ui.geometry.Offset
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.data.safety.DiskImage
import de.finnbusse.betternotes.core.data.safety.SafeLibrary
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.core.model.EraserMode
import de.finnbusse.betternotes.core.model.LassoMode
import de.finnbusse.betternotes.core.model.PageSpec
import de.finnbusse.betternotes.core.model.PaperColors
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.core.model.Tool
import de.finnbusse.betternotes.feature.editor.canvas.CanvasHarness
import de.finnbusse.betternotes.feature.editor.canvas.Pt
import de.finnbusse.betternotes.feature.editor.canvas.resetSettings
import de.finnbusse.betternotes.feature.editor.canvas.trace
import de.finnbusse.betternotes.feature.editor.canvas.waitUntil
import de.finnbusse.betternotes.feature.editor.canvas.warmUpNativeGraphics
import de.finnbusse.betternotes.testing.HandwrittenPage
import de.finnbusse.betternotes.testing.RealInk
import java.io.File
import java.time.Duration
import kotlin.random.Random
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowChoreographer

/** Long days at random on one notebook with all tools, against a model: what every step leaves, and what undo has to bring back. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = Application::class, qualifiers = "de-w1280dp-h800dp-land-mdpi")
internal class LongDaysTest {
    /** What a page has. */
    private data class Snap(val id: String, val times: List<Long>, val ink: Int, val boxes: String, val knobs: List<Float>, val texts: List<String>)

    private class Day(val seed: Int, val library: SafeLibrary) {
        val rng = Random(seed)
        val app get() = library.app
        lateinit var docId: String
        val panes = ArrayList<CanvasHarness>()
        val told = ArrayList<String>()
        var past = ArrayList<List<Snap>>()
        var future = ArrayList<List<Snap>>()
        var now = emptyList<Snap>()

        /** Undo was asked for in the other half meanwhile. */
        var takenBack = false

        /** A stroke was written in the other half meanwhile: that is a step of its own. */
        var written = false

        fun log(what: String) {
            told += what
        }

        // ------------------------------------------------------------ what there is

        fun snap(): List<Snap> = library.pageIds(docId).map { id -> runBlocking { app.pageStore.withPage(docId, id, allowReadOnly = true) { snap(id, it.handle) } } }

        // ------------------------------------------------------------ the canvas

        fun open(second: Boolean) {
            ShadowChoreographer.setPaused(false)
            panes += CanvasHarness(app, docId, waitForPage = false)
            ShadowChoreographer.setPaused(true)
            ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
            if (second) {
                ShadowChoreographer.setPaused(false)
                panes += CanvasHarness(app, docId, waitForPage = false)
                ShadowChoreographer.setPaused(true)
            }
            // it is opened where it was left, which can be far from the first page
            waitUntil(message = "a page is there") { panes.all { p -> p.advance(16); p.controller.slots.any { it.engine != null } } }
            panes.forEach { it.controller.input.classifier.touchSlop = 8f; rest(it) }
        }

        fun close() {
            ShadowChoreographer.setPaused(false)
            val pages = library.pageIds(docId)
            panes.forEach { it.close() }
            waitUntil(message = "the pages are given back") { panes.forEach { it.advance(16) }; pages.none { app.pageStore.isOpen(it) } }
            runBlocking { app.pageStore.awaitClosed() }
            panes.clear()
        }

        fun rest(h: CanvasHarness) {
            h.advance(300)
            waitUntil(message = "the page rests") {
                panes.forEach { p ->
                    p.advance(16)
                    p.renderPages()
                }
                panes.all { p -> p.controller.isRenderIdle && p.controller.makeRoom.isIdle && (!p.controller.knobs.showsInk || p.controller.knobs.isPulled) }
            }
            h.idle()
            h.advance(1000)
        }

        fun view(h: CanvasHarness, page: Int, y: Float) = with(h.controller) {
            val slot = slots[page]
            animator.stop()
            viewport.scale = 1.3f
            viewport.tx = (viewport.width - 595f * 1.3f) / 2 - pageLeft(slot) * 1.3f
            viewport.ty = 60f - (pageTop(slot) + (y - 200f).coerceIn(0f, 380f)) * 1.3f
            onViewportChanged()
            onViewportSettled()
            waitUntil(message = "the page is there") { h.advance(16); slot.engine != null }
        }
    }

    companion object {
        private fun snap(id: String, page: Long): Snap {
            val knobs = NativeEngine.plotKnobs(page).toList()
            val texts = knobs.chunked(11).mapNotNull { k ->
                val spot = KnobSpot.read(k.toFloatArray()).single()
                NativeEngine.plotAt(page, spot.askX, spot.askY, 0f, FloatArray(11))
            }
            return Snap(
                id, NativeEngine.elementIds(page).map { NativeEngine.elementTime(page, it) },
                NativeEngine.exportOutlines(page, NativeEngine.LAYER_INK).contentHashCode() * 31 + NativeEngine.exportOutlines(page, NativeEngine.LAYER_HIGHLIGHT).contentHashCode(),
                NativeEngine.elementsJson(page, NativeEngine.KIND_ALL).replace(Regex(""""sel":(true|false),?"""), ""), knobs, texts,
            )
        }
    }

    // ---------------------------------------------------------------- one step

    private fun Day.pick(h: CanvasHarness) = rng.nextInt(h.controller.slots.size)

    /** Something was done with [h]: it is one step of undo, or nothing at all. */
    private fun Day.done(h: CanvasHarness, what: String, keepsTimes: Boolean = true, graphsToo: Boolean = false) {
        rest(h)
        val then = snap()
        log("$what -> ${then.map { "${it.id.take(4)}:${it.times.size}/${it.texts.size}" }}")
        if (then == now) {
            assertEquals("$what did nothing, redo stays", future.isNotEmpty(), future.isNotEmpty() && h.controller.canRedo.value)
            return
        }
        if (takenBack) {
            takenBack = false
            if (past.isNotEmpty() && then == past.last()) {
                future += now
                now = past.removeAt(past.lastIndex)
                return
            }
        }
        if (keepsTimes) {
            // the lines of a graph have one time all together, and what is pulled is drawn anew
            val often = now.flatMap { it.times }.groupingBy { it }.eachCount()
            val gone = (now.flatMap { it.times } - then.flatMap { it.times }.toSet()).filter { !graphsToo || often.getValue(it) < 4 }
            assertEquals("$what: nothing is gone", emptyList<Long>(), gone)
        }
        val was = now
        if (written) {
            written = false
            h.controller.undo()
            rest(h)
            val middle = snap()
            h.controller.redo()
            rest(h)
            assertSame("$what: brought back", then, snap())
            if (middle != was) {
                log("   two steps")
                assertEquals("$what: one stroke more", was.sumOf { it.times.size } + 1, middle.sumOf { it.times.size })
                assertEquals("$what: the stroke alone", emptySet<Long>(), was.flatMap { it.times }.toSet() - middle.flatMap { it.times }.toSet())
                assertEquals("$what: graphs", was.map { it.texts }, middle.map { it.texts })
                past += was
                now = middle
            }
        }
        past += now
        future.clear()
        now = then
        assertTrue("$what can be taken back", h.controller.canUndo.value)
        assertTrue("$what: nothing to bring back", !h.controller.canRedo.value)
        val other = panes[rng.nextInt(panes.size)]
        if (rng.nextInt(3) == 0) {
            undo(other)
            redo(other)
        }
    }

    private fun differences(a: List<Snap>, b: List<Snap>): String = buildString {
        if (a.map { it.id } != b.map { it.id }) append("pages ${a.map { it.id.take(4) }} / ${b.map { it.id.take(4) }}; ")
        for ((p, q) in a.zip(b)) if (p != q) {
            append("page ${p.id.take(4)}: ")
            if (p.times != q.times) append("times -${p.times.size - p.times.intersect(q.times.toSet()).size} +${q.times.size - q.times.intersect(p.times.toSet()).size} of ${p.times.size}/${q.times.size}; ")
            if (p.ink != q.ink) append("ink; ")
            if (p.boxes != q.boxes) append("boxes ${p.boxes.take(200)} / ${q.boxes.take(200)}; ")
            if (p.knobs != q.knobs) append("knobs ${p.knobs} / ${q.knobs}; ")
            if (p.texts != q.texts) append("texts ${p.texts} / ${q.texts}; ")
        }
    }

    private fun assertSame(what: String, expected: List<Snap>, actual: List<Snap>) {
        if (expected != actual) throw AssertionError("$what: ${differences(expected, actual)}")
    }

    private fun Day.undo(h: CanvasHarness) {
        if (past.isEmpty()) return
        assertTrue("undo is offered", h.controller.canUndo.value)
        h.controller.undo()
        rest(h)
        h.controller.animator.stop()
        future += now
        now = past.removeAt(past.lastIndex)
        log("undo")
        assertSame("undo", now, snap())
    }

    private fun Day.redo(h: CanvasHarness) {
        if (future.isEmpty()) return
        assertTrue("redo is offered", h.controller.canRedo.value)
        h.controller.redo()
        rest(h)
        h.controller.animator.stop()
        past += now
        now = future.removeAt(future.lastIndex)
        log("redo")
        // a page that is made again has another name
        val ids = library.pageIds(docId)
        val new = ids - now.map { it.id }.toSet()
        val old = now.map { it.id } - ids.toSet()
        if (ids.size == now.size && new.size == 1 && old.size == 1) {
            fun List<Snap>.named() = map { if (it.id == old[0]) it.copy(id = new[0]) else it }
            now = now.named()
            past.indices.forEach { past[it] = past[it].named() }
            future.indices.forEach { future[it] = future[it].named() }
        }
        assertSame("redo", now, snap())
    }

    // ---------------------------------------------------------------- what is done

    private fun Day.write(h: CanvasHarness) {
        val page = pick(h)
        val row = rng.nextInt(1, 28)
        val y = HandwrittenPage.line(row) - 5f
        view(h, page, y)
        h.configure { it.copy(active = Tool.PEN) }
        var x = 60f + rng.nextInt(300)
        repeat(rng.nextInt(1, 4)) {
            h.stroke(trace(x, y - 6, x + 6, y + 3, x + 12, y - 6, x + 20, y + 2), index = page)
            x += 26
            done(h, "write p$page r$row")
        }
    }

    private fun Day.erase(h: CanvasHarness) {
        val page = pick(h)
        val y = 60f + rng.nextInt(700)
        view(h, page, y)
        val mode = if (rng.nextBoolean()) EraserMode.PIXEL else EraserMode.STROKE
        h.configure { it.copy(active = Tool.ERASER, eraserMode = mode, eraserRadius = 6f) }
        val x = 60f + rng.nextInt(350)
        h.stroke(trace(x, y, x + 60, y + 10, x + 120, y - 10), index = page)
        done(h, "erase $mode p$page ${x.toInt()},${y.toInt()}", keepsTimes = false)
    }

    private fun Day.graph(h: CanvasHarness) {
        val page = pick(h)
        if (now[page].texts.size > 2) return
        val x = 160f
        val y = 160f + rng.nextInt(480)
        view(h, page, y)
        val a = (rng.nextInt(1, 25)) / 10f
        val spec = spec("$a", "-1", x, y)
        ControllerPlotCanvas(h.controller, h.slot(page).id, isPhone = false).insert(spec)
        done(h, "graph p$page y$y a$a")
    }

    private fun Day.pull(h: CanvasHarness, end: () -> Unit = { h.lift() }) {
        val page = (0 until h.controller.slots.size).filter { now[it].knobs.isNotEmpty() }.randomOrNull(rng) ?: return
        view(h, page, now[page].knobs[3])
        rest(h)
        h.configure { it.copy(active = Tool.PEN) }
        val spots = h.controller.knobs.spotsOf(h.slot(page))
        val spot = spots.filter { it.isPullable }.randomOrNull(rng) ?: return
        val x = h.sx(spot.x, page)
        val y = h.sy(spot.y, page)
        h.press(x, y)
        frame(h)
        var at = x
        val ticks = (rng.nextInt(-20, 21)) / 10f
        repeat(3) { at += 3f; h.slide(at, y); frame(h) }
        repeat(6) { at += ticks * GraphSession.CENTIMETRE * 1.3f / 6; h.slide(at, y); frame(h) }
        frame(h, 200)
        end()
        frame(h, 300)
        done(h, "pull p$page ${spot.letter} by $ticks", graphsToo = true)
    }

    private fun frame(h: CanvasHarness, ms: Long = 16) {
        for (i in 0 until (ms + 15) / 16) {
            waitUntil(message = "pictures of the graph") { h.controller.knobs.isIdle }
            h.advance(16)
        }
        waitUntil(message = "pictures of the graph") { h.controller.knobs.isIdle }
        h.idle()
    }

    private fun Day.room(h: CanvasHarness) {
        val page = pick(h)
        val y = 80f + rng.nextInt(650)
        view(h, page, y)
        rest(h)
        val room = h.controller.makeRoom
        room.look(h.sx(300f, page), h.sy(y, page))
        val until = System.currentTimeMillis() + 1500
        while (!room.canOpen && System.currentTimeMillis() < until) { h.idle(); Thread.sleep(5) }
        if (!room.canOpen || !room.open()) return log("no room p$page $y")
        rest(h)
        h.advance(400)
        val by = rng.nextInt(-3, 12) * 25.5f
        val x = room.grip.x
        var at = room.grip.y
        h.press(x, at)
        frame(h)
        val target = (at + by * 1.3f).coerceIn(70f, 740f)
        val step = (target - at) / 8
        repeat(8) { at += step; h.slide(x, at); frame(h) }
        h.lift()
        rest(h)
        waitUntil(message = "written") { h.advance(16); room.isIdle }
        room.close()
        val alive = now.sumOf { it.knobs.size / 11 }
        done(h, "room p$page y$y by $by")
        assertEquals("no graph is torn from its sliders", alive, now.sumOf { it.knobs.size / 11 })
    }

    private fun Day.lasso(h: CanvasHarness) {
        val page = pick(h)
        val y = 100f + rng.nextInt(550)
        val tall = 40f + rng.nextInt(160)
        view(h, page, y)
        rest(h)
        h.configure { it.copy(active = Tool.LASSO, lassoMode = LassoMode.RECTANGLE) }
        h.stroke(listOf(Pt(40f, y), Pt(200f, y + tall / 2), Pt(560f, y + tall)), index = page)
        rest(h)
        val s = h.controller.selectionState
        if (s.slot == null) return log("nothing selected p$page $y")
        val what = rng.nextInt(7)
        var keeps = true
        when (what) {
            0 -> h.controller.deleteSelection().also { keeps = false }
            1 -> h.controller.duplicateSelection()
            2 -> h.controller.recolorSelection(0xFFD9483B.toInt())
            3 -> {
                val b = s.bounds
                val x = (b[0] + b[2]) / 2
                val m = (b[1] + b[3]) / 2
                h.stroke(trace(x, m, x + rng.nextInt(-40, 40), m + rng.nextInt(-60, 60)), index = page)
            }
            4 -> {
                h.controller.cutSelection()
                done(h, "cut p$page $y+$tall", keepsTimes = false)
                val to = pick(h)
                view(h, to, 400f)
                h.controller.paste(Offset(h.sx(300f, to), h.sy(300f + rng.nextInt(200), to)))
            }
            5 -> h.controller.scaleSelectionStrokeWidth(1.5f)
            6 -> h.controller.reorderSelection(rng.nextBoolean())
        }
        done(h, "lasso $what p$page $y+$tall", keeps)
        h.controller.clearSelection()
        rest(h)
    }

    /** A finger holds a knob while the other window does something. */
    private fun Day.meanwhile(h: CanvasHarness) {
        val o = panes.firstOrNull { it !== h } ?: return
        val before = past.size
        pull(h) {
            val page = (0 until o.controller.slots.size).filter { now[it].knobs.isNotEmpty() }.random(rng)
            when (rng.nextInt(3)) {
                0 -> o.controller.undo().also { log("   undo in the other half"); takenBack = true }
                1 -> {
                    o.stroke(trace(60f, 60f, 100f, 70f), index = page)
                    log("   stroke in the other half")
                    written = true
                }
                2 -> {
                    o.controller.selectAllOnCurrentPage()
                    log("   select all in the other half")
                    o.controller.clearSelection()
                }
            }
            h.lift()
        }
        takenBack = false
        written = false
        log("   steps ${past.size - before}")
    }

    private fun Day.away() {
        val second = panes.size > 1
        close()
        past.clear()
        future.clear()
        assertSame("closed", now, snap())
        open(second)
        log("opened again")
        assertSame("opened again", now, snap())
    }

    private fun Day.killed() {
        val second = panes.size > 1
        // what is written down a moment after the last step
        Thread.sleep(400)
        panes.forEach { it.advance(400) }
        runBlocking { app.pageStore.awaitMoved() }
        val image = DiskImage(library.context, File(library.context.cacheDir, "killed")).take()
        close()
        library.restart(background = rng.nextBoolean()) { image.put() }
        resetSettings(app)
        assertSame("killed", now, snap())
        past.clear()
        future.clear()
        open(second)
        log("killed")
    }

    private fun Day.pages(h: CanvasHarness) {
        // a whiteboard has no overview of its pages
        if (runBlocking { app.library.getDocument(docId) }!!.type == DocumentType.WHITEBOARD) return
        if (now.size < 2 || rng.nextBoolean() && now.size < 6) {
            val at = rng.nextInt(now.size)
            val id = runBlocking { app.pageStore.flushAll(); app.pages.duplicatePage(now[at].id)!!.id }
            waitUntil(message = "page there") { panes.all { p -> p.advance(16); p.controller.slot(id) != null } }
            val then = snap()
            assertSame("the others", now, then.filter { it.id != id })
            assertEquals("the copy has it all", now[at].copy(id = id), then.single { it.id == id }.let { it.copy(boxes = now[at].boxes) })
            now = then
            log("duplicate p$at")
        } else {
            val gone = now[rng.nextInt(now.size)].id
            val order = now
            val deletion = runBlocking { app.pageStore.flushAll(); app.pages.deletePages(docId, listOf(gone)) }
            waitUntil(message = "page gone") { panes.all { p -> p.advance(16); p.controller.slot(gone) == null } }
            assertSame("deleted", order.filter { it.id != gone }, snap())
            if (rng.nextInt(3) == 0) write(h.also { now = snap(); past.clear(); future.clear() })
            val before = snap()
            runBlocking { app.pages.restorePages(deletion) }
            waitUntil(message = "page back") { panes.all { p -> p.advance(16); p.controller.slot(gone) != null } }
            val then = snap()
            assertSame("the others", before, then.filter { it.id != gone })
            assertEquals("back", order.single { it.id == gone }, then.single { it.id == gone })
            now = then
            log("deleted and back ${gone.take(4)}")
        }
        past.clear()
        future.clear()
        panes.forEach { rest(it) }
    }

    private fun spec(a: String, b: String, x: Float, y: Float) = """
        origin $x $y
        ticks 28.3465 28.3465
        units 1 1
        area ${x - 90.04f} ${y - 99.04f} ${x + 99.04f} ${y + 90.04f}
        let a $a
        let b $b
        axes ff1f1f1f 0.95
        graph ff1b4fd8 1.9 solid a*x^(2)-2
        graph ffc62828 1.9 solid b*x
        name ff1b4fd8 f a*x^(2)-2
        name ffc62828 g b*x
        slider ff1f1f1f 1.9 a -3 3 1 ${x + 220f} ${y - 60f}
        slider ff1f1f1f 1.9 b -3 3 1 ${x + 220f} ${y - 16f}
    """.trimIndent() + "\n"

    private fun day(seed: Int, steps: Int, second: Boolean) {
        warmUpNativeGraphics()
        SafeLibrary().use { library ->
            library.start()
            resetSettings(library.app)
            val day = Day(seed, library)
            with(day) {
                docId = runBlocking {
                    val doc = app.library.createDocument(DocumentType.NOTEBOOK, "Tag", spec = PageSpec(595f, 842f, PaperTemplate.RULED, PaperColors.WHITE))
                    app.pages.addPage(doc.id, position = 1, spec = PageSpec(595f, 842f, PaperTemplate.RULED, PaperColors.WHITE))
                    doc.id
                }
                RealInk.fill(app, docId, library.pageIds(docId)[0]) { HandwrittenPage.write(it, HandwrittenPage.rows.filter { r -> r < 14 }) }
            }
            day.goesBy(steps, second)
        }
    }

    private fun Day.goesBy(steps: Int, second: Boolean) {
        runBlocking { app.pageStore.flushAll() }
        now = snap()
        open(second)
        try {
            repeat(steps) {
                val h = panes[rng.nextInt(panes.size)]
                when (rng.nextInt(24)) {
                    in 0..2 -> write(h)
                    in 3..5 -> erase(h)
                    in 6..7 -> graph(h)
                    in 8..10 -> pull(h)
                    in 11..13 -> room(h)
                    in 14..16 -> lasso(h)
                    17 -> repeat(rng.nextInt(1, 6)) { undo(h) }
                    18 -> repeat(rng.nextInt(1, 4)) { redo(h) }
                    19 -> meanwhile(h)
                    20 -> away()
                    21 -> killed()
                    22 -> pages(h)
                    23 -> pull(h) { h.cancel() }
                }
            }
            away()
        } catch (e: Throwable) {
            println("DAY $seed\n" + told.joinToString("\n"))
            throw AssertionError("day $seed after ${told.size} steps, last ${told.takeLast(4)}: ${e.message}", e)
        } finally {
            runCatching { if (panes.isNotEmpty()) close() }
            ShadowChoreographer.setPaused(false)
        }
    }

    /** The library an older version has left is opened, changed with all the new tools, closed, ended, and read once more. */
    private fun oldLibrary(version: String) {
        warmUpNativeGraphics()
        SafeLibrary().use { library ->
            library.start()
            library.restart {
                val golden = File("src/test/resources/golden", version)
                val context = library.context
                val databases = library.database.parentFile!!
                databases.listFiles().orEmpty().forEach { it.deleteRecursively() }
                File(golden, "databases").copyRecursively(databases, overwrite = true)
                library.docs.deleteRecursively()
                File(golden, "files").listFiles().orEmpty().filter { it.name != "datastore" }.forEach { it.copyRecursively(File(context.filesDir, it.name), overwrite = true) }
            }
            resetSettings(library.app)
            val documents = runBlocking { library.app.db.safetyDao().getDocumentIds() }
            val failed = ArrayList<String>()
            for ((i, id) in documents.withIndex()) {
                val document = runBlocking { library.app.library.getDocument(id) } ?: continue
                if (document.trashedAt != null || library.pageIds(id).isEmpty()) continue
                val day = Day(version.hashCode() + i, library).apply { docId = id }
                runCatching { day.goesBy(18, second = i % 2 == 1) }.exceptionOrNull()?.let { failed += "$version ${document.type}: ${it.message}" }
            }
            assertEquals(emptyList<String>(), failed)
        }
    }

    @Test fun oldLibraries() {
        for (version in listOf("1.0", "1.2.3")) oldLibrary(version)
    }

    private fun days(seeds: IntRange, second: Boolean) {
        val failed = seeds.mapNotNull { seed -> runCatching { day(seed, steps = 40, second) }.exceptionOrNull() }
        if (failed.isNotEmpty()) throw AssertionError(failed.joinToString("\n\n") { it.message.orEmpty() }, failed.first())
    }

    @Test fun oneWindow() = days(31..34, second = false)

    @Test fun twoWindows() = days(121..126, second = true)
}
