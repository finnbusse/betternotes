package de.finnbusse.betternotes.feature.window

import android.graphics.Bitmap
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.core.data.db.RecordingEntity
import de.finnbusse.betternotes.core.data.db.SearchKind
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.core.model.PageSpec
import de.finnbusse.betternotes.core.model.PaperColors
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.core.data.PdfBackground
import de.finnbusse.betternotes.core.model.TextPayload
import de.finnbusse.betternotes.feature.pdf.PdfOutlineItem
import de.finnbusse.betternotes.feature.widget.WidgetTestLibrary
import de.finnbusse.betternotes.testing.Backdrops
import de.finnbusse.betternotes.testing.HandwrittenPage
import de.finnbusse.betternotes.testing.RealInk
import java.io.File
import kotlin.math.sin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking

/**
 * What a pupil has on his tablet in the middle of the school year: the notebooks of
 * [WidgetTestLibrary], folders in folders, tags, one notebook that is written full, one with a single
 * page, one with a title that has no room anywhere, recordings, and things that were thrown away.
 * Everything is dated from now on backwards.
 */
internal class PupilsLibrary(private val app: AppContainer) {
    private val shelf = WidgetTestLibrary(app)
    private val shift = System.currentTimeMillis() - WidgetTestLibrary.NOW

    fun id(title: String): String = shelf.id(title)
    fun folder(name: String): String = shelf.folders.getValue(name)
    fun pages(title: String) = runBlocking { app.pages.getPages(id(title)) }

    fun fill() {
        shelf.seed()
        Backdrops.fakePdf(
            app,
            Backdrops.FakePdf(listOf(PdfOutlineItem("Geometrische Optik", 0, 0), PdfOutlineItem("Reflexion", 2, 1), PdfOutlineItem("Brechung und Totalreflexion", 9, 1), PdfOutlineItem("Linsen", 21, 0), PdfOutlineItem("Wellenoptik", 40, 0))) { _, page, canvas ->
                Backdrops.printedPage(canvas, bar = page % 9 == 0)
            },
        )
        shelf.folder(LANGUAGES, 7)
        shelf.folder(FINALS, 2)
        shelf.folder(EMPTY, 1)
        runBlocking {
            shelf.folders[INNER] = app.library.createFolder(INNER, shelf.folders.getValue("Physik"), 5).id
            shelf.folders[OLD] = app.library.createFolder(OLD, shelf.folders.getValue("Physik"), 0).id
        }
        physics()
        shelf.add("Kurvendiskussion", 300, pages = 3, cover = 6, template = PaperTemplate.RULED, folder = FINALS, ink = WidgetTestLibrary::integrals)
        shelf.add("Versuchsprotokolle", 700, pages = 8, last = 2, cover = 4, template = PaperTemplate.RULED, folder = INNER, ink = WidgetTestLibrary::freeFall)
        shelf.add("Vokabeln Unité 5", 1300, pages = 4, cover = 7, template = PaperTemplate.RULED_MARGIN, folder = LANGUAGES, ink = WidgetTestLibrary::vocabulary)
        shelf.add(SINGLE, 25, cover = 0, template = PaperTemplate.RULED, ink = ::painting)
        shelf.add(ENDLESS, 60, pages = 17, last = 3, cover = 2, template = PaperTemplate.RULED, ink = ::inflation)
        tags()
        found()
        date()
        thrownAway()
    }

    /** The notebook he works in: sixty ruled pages, most of the first ones written on. */
    private fun physics() {
        val id = shelf.add(PHYSICS, 2, pages = 60, cover = 4, pinned = true, template = PaperTemplate.RULED)
        val pages = runBlocking { app.pages.getPages(id) }
        for (i in 0 until 14) RealInk.fill(app, id, pages[i].id) { page ->
            when (i % 5) {
                0 -> HandwrittenPage.write(page)
                1 -> HandwrittenPage.write(page, HandwrittenPage.rows.filter { it > 12 } + HandwrittenPage.NEXT_PAGE)
                2 -> WidgetTestLibrary.freeFall(WidgetTestLibrary.Pen(page))
                3 -> HandwrittenPage.write(page, HandwrittenPage.rows.filter { it < 16 })
                else -> {
                    RealInk.text(page, 56f, 40f, 460f, 40f, TextPayload(text = "Energieerhaltung", fontSize = 24f))
                    HandwrittenPage.write(page, HandwrittenPage.rows.filter { it > 4 })
                }
            }
        }
        runBlocking {
            for (i in listOf(0, 3, 7)) app.pages.setBookmarked(pages[i].id, true)
            // A sheet the teacher gave out, between his own pages.
            app.pages.addPage(id, 2, PageSpec(595f, 842f, PaperTemplate.BLANK, PaperColors.WHITE), PdfBackground("blatt.pdf", 0))
            app.db.recordingDao().upsert(RecordingEntity("rec1", id, pages[0].id, "Stunde vom Montag", "rec1.m4a", System.currentTimeMillis() - 3 * DAY, 2_712_000, 21_000_000))
            app.db.recordingDao().upsert(RecordingEntity("rec2", id, pages[3].id, "Wiederholung Energieerhaltung vor der Klausur mit allen Fragen", "rec2.m4a", System.currentTimeMillis() - DAY, 754_000, 6_000_000))
        }
        for (name in listOf("rec1.m4a", "rec2.m4a")) app.files.audioFile(id, name).apply { parentFile!!.mkdirs() }.writeBytes(ByteArray(2_000))
    }

    /** A picture on page [index] of [title], as wide as half of the page. */
    fun picture(title: String, index: Int): String {
        val id = id(title)
        val page = pages(title)[index].id
        Backdrops.save(app, id, "versuch.png", Backdrops.worksheet().let { Bitmap.createScaledBitmap(it, 660, 460, true) })
        return page
    }

    private fun tags() = runBlocking {
        val exam = app.library.createTag("Klausur", 0)
        val finals = app.library.createTag("Abi 2027", 8)
        val summary = app.library.createTag("Zusammenfassung", 3)
        app.library.setDocumentTags(id(WidgetTestLibrary.ANALYSIS), listOf(exam.id, finals.id))
        app.library.setDocumentTags(id(PHYSICS), listOf(exam.id))
        app.library.setDocumentTags(id(ENDLESS), listOf(exam.id, finals.id, summary.id))
        app.library.setDocumentTags(id(WidgetTestLibrary.FORMULAS), listOf(summary.id))
    }

    /** What the search has read in the notebooks. */
    private fun found() = runBlocking {
        suspend fun text(title: String, page: Int, kind: String, words: String) = app.search.setPageText(id(title), app.pages.getPages(id(title))[page].id, kind, words)
        text(PHYSICS, 0, SearchKind.HANDWRITING, "Waagerechter Wurf: Die Energie bleibt erhalten, wenn man die Reibung vernachlässigt.")
        text(PHYSICS, 9, SearchKind.HANDWRITING, "Energie einer Feder, Spannenergie, Umwandlung in Bewegungsenergie")
        text(PHYSICS, 11, SearchKind.HANDWRITING, "Aufgabe 4: Wie viel Energie steckt in einem Güterzug?")
        text(WidgetTestLibrary.BIOLOGY, 4, SearchKind.HANDWRITING, "Zellatmung liefert Energie in Form von ATP")
        text(WidgetTestLibrary.SCRIPT, 12, SearchKind.PDF, "Die Energie des Lichts hängt nur von seiner Frequenz ab, nicht von der Helligkeit.")
        text(ENDLESS, 3, SearchKind.HANDWRITING, "Energiekrise und Inflation 1923")
    }

    /** [WidgetTestLibrary] counts from an evening of its own. */
    private fun date() = runBlocking {
        for (doc in app.library.observeDocuments().first()) {
            app.library.updateDocument(doc.copy(lastOpenedAt = doc.lastOpenedAt?.plus(shift), modifiedAt = doc.modifiedAt.let { if (it < WidgetTestLibrary.NOW + 1) it + shift else it }))
        }
    }

    private fun thrownAway() {
        val scan = shelf.add("Scan 12", null, DocumentType.PDF, pages = 2, cover = 5)
        val old = shelf.add("Alte Mitschrift", 9_000, pages = 3, cover = 8, ink = WidgetTestLibrary::shopping)
        runBlocking {
            app.library.trashDocuments(listOf(scan, old))
            app.library.updateDocument(app.library.getDocument(old)!!.copy(trashedAt = System.currentTimeMillis() - 3 * DAY))
            val biology = id(WidgetTestLibrary.BIOLOGY)
            val pages = app.pages.getPages(biology).map { it.id }
            RealInk.fill(app, biology, pages[1], RealInk::lectureNotes)
            RealInk.fill(app, biology, pages[2]) { HandwrittenPage.write(it) }
            app.db.recordingDao().upsert(RecordingEntity("rec3", biology, pages[1], "Vortrag Zellatmung", "rec3.m4a", System.currentTimeMillis() - 5 * DAY, 1_832_000))
            app.files.audioFile(biology, "rec3.m4a").apply { parentFile!!.mkdirs() }.writeBytes(ByteArray(100))
            app.pages.deletePages(biology, listOf(pages[1], pages[2], pages[7]))
            for (i in 5..8) if (i != 7) RealInk.fill(app, biology, pages[i]) { WidgetTestLibrary.cells(WidgetTestLibrary.Pen(it)) }
            app.trash.deleteRecording("rec3")
        }
    }

    /** Nine notebooks are open, the one he works in last. */
    fun openTabs() = runBlocking {
        for (title in TABS) app.library.openTab(id(title))
    }

    /** What page [index] of [title] looked like before: this morning and yesterday, each time with more of what [write] puts on it. */
    private fun earlierStates(title: String, index: Int, write: (page: Long, state: Int) -> Unit) {
        val doc = id(title)
        val page = pages(title)[index].id
        val now = System.currentTimeMillis()
        for ((state, ago) in listOf(26 * HOUR, 3 * HOUR, HOUR / 2).withIndex()) {
            val at = now - ago
            RealInk.fill(app, doc, page) {
                NativeEngine.selectAll(it, NativeEngine.KIND_ALL, FloatArray(4))
                NativeEngine.selectionDelete(it, FloatArray(4))
                write(it, state)
            }
            runBlocking { app.pageStore.awaitClosed() }
            val file = File(app.files.earlierDir(doc, page), "${at + 60_000}-$at.bnp").apply { parentFile!!.mkdirs() }
            app.files.pageFile(doc, page).copyTo(file, overwrite = true)
        }
    }

    /** The first page of [PHYSICS] while it is written. */
    fun earlierPages() = earlierStates(PHYSICS, 0) { page, state ->
        HandwrittenPage.write(page, listOf(HandwrittenPage.rows.filter { it < 9 }, HandwrittenPage.rows.filter { it < 20 }, HandwrittenPage.rows)[state])
    }

    /** The whiteboard while thoughts are added. */
    fun earlierBoards() = earlierStates(WidgetTestLibrary.IDEAS, 0) { page, state ->
        val pen = WidgetTestLibrary.Pen(page)
        WidgetTestLibrary.mindMap(pen)
        if (state > 0) pen.write("Lena fragt die Lehrer", -330f, 150f, 11f, INK, 1.5f)
        if (state > 1) pen.write("Umschlag: wer malt?", 150f, -190f, 11f, INK, 1.5f)
    }

    companion object {
        const val PHYSICS = "Physik LK"
        const val SINGLE = "Kunst: Bildanalyse"
        const val ENDLESS = "Geschichte: Die Weimarer Republik zwischen Krise und Stabilisierung 1919 bis 1933, Klausurvorbereitung Q2"
        const val LANGUAGES = "Sprachen"
        const val FINALS = "Abitur"
        const val EMPTY = "Seminararbeit"
        const val INNER = "Praktikum"
        const val OLD = "Mittelstufe"

        val TABS = listOf(
            WidgetTestLibrary.ANALYSIS, WidgetTestLibrary.BIOLOGY, "Deutsch: Woyzeck", "Englisch", WidgetTestLibrary.LONG,
            ENDLESS, WidgetTestLibrary.SCRIPT, WidgetTestLibrary.IDEAS, PHYSICS,
        )

        /** Art: the sketch of a painting. The letters of the test hand have no umlauts and lack some capitals. */
        private fun painting(p: WidgetTestLibrary.Pen) {
            p.write("Mensch am Meer", 60f, 74f, 14f, INK, 1.9f)
            p.write("Skizze: ein Mensch, sonst nichts.", 60f, 117f, 10.5f)
            val frame = listOf(70f to 146f, 400f to 146f, 400f to 306f, 70f to 306f, 70f to 146f)
            frame.zipWithNext { (x0, y0), (x1, y1) -> p.line(x0, y0, x1, y1, width = 1.8f) }
            p.line(70f, 262f, 400f, 260f, BLUE, 1.6f)
            p.curve(INK, 1.8f) { t -> 70f + 330f * t to 288f - 9f * sin(t * 5f) }
            p.line(186f, 252f, 186f, 280f, INK, 3.4f)
            p.arrow(470f, 210f, 410f, 210f, RED)
            p.write("fast nur Himmel", 412f, 194f, 10f, RED)
            p.write("Er ist winzig und steht allein.", 60f, 346f, 10.5f)
            p.write("Kein Halt, der Blick geht ins Leere.", 60f, 372f, 10.5f)
        }

        /** History: the notes of one lesson. */
        private fun inflation(p: WidgetTestLibrary.Pen) {
            p.write("Die Inflation", 60f, 74f, 14f, INK, 1.9f)
            listOf(
                "Frankreich besetzt das Industriegebiet.", "Die Arbeiter legen alles still.", "Der Staat druckt Geld, um sie zu bezahlen.",
                "Im Herbst kostet ein Brot Milliarden.", "Im Winter kommt das neue Geld.",
            ).forEachIndexed { i, text -> p.write(text, 60f, 117f + i * 25.5f, 10.5f) }
            p.mark(60f, 291f, 356f)
            p.write("Wer verliert: Alle, die gespart haben", 60f, 296f, 10.5f, RED, 1.6f)
            p.write("Folge: Kaum einer traut noch dem Staat.", 60f, 346f, 10.5f)
        }

        private const val INK = 0xFF1B2A6B.toInt()
        private const val BLUE = 0xFF1B4FD8.toInt()
        private const val RED = 0xFFD9483B.toInt()
        private const val HOUR = 3_600_000L
        private const val DAY = 24 * HOUR
    }
}
