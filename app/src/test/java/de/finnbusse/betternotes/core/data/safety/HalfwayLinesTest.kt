package de.finnbusse.betternotes.core.data.safety

import android.app.Application
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.DocumentType
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.Serializable
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File

/** What a start does with lines that were between two pages when the app ended (`docs/DATA-SAFETY.md`, "Lines that move between pages"). */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class)
class HalfwayLinesTest {
    private val library = SafeLibrary()
    private val app get() = library.app
    private lateinit var doc: String
    private lateinit var from: String
    private lateinit var to: String
    private val file get() = File(library.docs, ArrivalNotes.FILE_NAME)

    @After
    fun tearDown() = library.close()

    /** Four lines on the first page; copies of the last two are on the second one, with [more] lines of its own. */
    private fun prepare(more: Int = 0) = runBlocking {
        library.start()
        doc = app.library.createDocument(DocumentType.NOTEBOOK, "Mathe").id
        app.pages.addPage(doc)
        val (first, second) = library.pageIds(doc)
        from = first
        to = second
        // each of them has a time of its own
        repeat(4) { library.ink(doc, from, 100f + 40 * it); Thread.sleep(3) }
        repeat(more) { library.ink(doc, to, 500f + 40 * it); Thread.sleep(3) }
        val going = lines(from).takeLast(2)
        app.pageStore.withPage(doc, from) { a ->
            app.pageStore.withPage(doc, to) { b ->
                val copies = NativeEngine.pageCopyElements(a.handle, going.toLongArray(), b.handle, floatArrayOf(1f, 0f, 0f, 1f, 0f, -80f), FloatArray(4))
                assertEquals(2, copies.size)
                app.pageStore.markChanged(b)
            }
        }
        assertTrue(app.pageStore.flushAll())
        app.files.arrivals.coming(to, ArrivalNotes.Note(doc, from, going))
    }

    private fun lines(id: String): List<Long> = runBlocking { app.pageStore.withPage(doc, id) { NativeEngine.elementIds(it.handle).toList() } }
    private fun times(id: String): List<Long> = runBlocking { app.pageStore.withPage(doc, id) { page -> NativeEngine.elementIds(page.handle).map { NativeEngine.elementTime(page.handle, it) } } }
    private fun erase(id: String, what: List<Long>) = runBlocking {
        app.pageStore.withPage(doc, id) { NativeEngine.spreadApply(it.handle, LongArray(0), 0f, what.toLongArray(), FloatArray(4)); app.pageStore.markChanged(it) }
        assertTrue(app.pageStore.flushAll())
    }

    @Test
    fun aPageThatHasOnlyCopiesGoes() {
        prepare()
        val before = lines(from)
        library.restart()
        assertEquals(listOf(from), library.pageIds(doc))
        assertEquals(before, lines(from))
        assertFalse("nothing is on its way any more", file.exists())
        assertEquals("nothing of it is in the trash", 0, runBlocking { app.trash.refresh(); app.trash.items.value.size })
        library.restart()
        assertEquals(before, lines(from))
        assertTrue(app.integrity.pending.value.isEmpty())
    }

    @Test
    fun whatElseIsWrittenOnThePageStays() {
        prepare(more = 3)
        val own = times(to).filter { it !in times(from) }
        assertEquals(3, own.size)
        library.restart()
        assertEquals(4, lines(from).size)
        assertEquals(own, times(to))
        assertFalse(file.exists())
    }

    /** A duplicate keeps the time of what it was made from: only the note tells it from a copy. */
    @Test
    fun aDuplicateThatWasThereBeforeStays() {
        prepare()
        val note = app.files.arrivals.read().getValue(to)
        val duplicate = lines(to).last()
        app.files.arrivals.coming(to, note.copy(others = listOf(duplicate)))
        library.restart()
        assertEquals(4, lines(from).size)
        assertEquals(listOf(duplicate), lines(to))
        assertFalse(file.exists())
    }

    /** What was selected was pulled there: the page was one of the notebook before, and is one afterwards. */
    @Test
    fun aPageThatWasThereBeforeStaysWithoutTheCopies() {
        prepare()
        val note = app.files.arrivals.read().getValue(to)
        app.files.arrivals.coming(to, note.copy(stays = true))
        val before = lines(from)
        library.restart()
        assertEquals(listOf(from, to), library.pageIds(doc))
        assertEquals(before to emptyList<Long>(), lines(from) to lines(to))
        assertFalse("nothing is on its way any more", file.exists())
    }

    /** The file as 1.3 reads it. */
    @Serializable
    private data class NoteBefore(val document: String, val from: String, val ids: List<Long>, val others: List<Long> = emptyList())

    @Serializable
    private data class ContentBefore(val pages: Map<String, NoteBefore> = emptyMap())

    private fun readBefore() = SafetyFile.read(file, ContentBefore.serializer())!!.pages

    /** 1.3 deletes a page for good that has nothing without the lines of a note. So it hears only of those that were made for them. */
    @Test
    fun theVersionBeforeIsToldNothingOfAPageThatStays() {
        prepare()
        val note = app.files.arrivals.read().getValue(to)
        assertEquals("a page that was made for them", note.ids, readBefore().getValue(to).ids)
        app.files.arrivals.coming("another", note)
        app.files.arrivals.coming(to, note.copy(stays = true))
        assertEquals(setOf("another"), readBefore().keys)
        assertEquals(mapOf("another" to note, to to note.copy(stays = true)), app.files.arrivals.read())
        app.files.arrivals.settled("another")
        assertEquals(emptyMap<String, NoteBefore>(), readBefore())
        assertEquals(setOf(to), app.files.arrivals.read().keys)
        app.files.arrivals.coming(to, note)
        assertEquals("one note for each page", mapOf(to to note), app.files.arrivals.read())
        app.files.arrivals.settled(to)
        assertFalse(file.exists())
        assertNull(app.files.arrivals.read()[to])
    }

    @Test
    fun linesThatHaveArrivedStay() {
        prepare()
        val going = app.files.arrivals.read().getValue(to).ids
        erase(from, going)
        library.restart()
        assertEquals(listOf(2, 2), listOf(lines(from).size, lines(to).size))
        assertFalse(file.exists())
    }

    /** One of them is still where it was: only that one is there twice. */
    @Test
    fun onlyWhatIsStillOnItsPageIsACopyOnTheOther() {
        prepare()
        val going = app.files.arrivals.read().getValue(to).ids
        val (stays, left) = going.map { id -> runBlocking { app.pageStore.withPage(doc, from) { NativeEngine.elementTime(it.handle, id) } } }
        erase(from, going.takeLast(1))
        library.restart()
        assertEquals(3, lines(from).size)
        assertTrue(stays in times(from))
        assertEquals(listOf(left), times(to))
    }

    /** Nobody knows what is on it: nothing is taken from the other page, and the next start looks again. */
    @Test
    fun aPageThatCannotBeReadDecidesNothing() {
        prepare()
        lateinit var whole: ByteArray
        lateinit var earlier: ByteArray
        val path = library.pageFile(doc, from)
        val previous = File(path.path + ".prev")
        library.restart {
            whole = path.readBytes()
            earlier = previous.readBytes()
            path.writeBytes(ByteArray(whole.size) { 7 })
            previous.writeBytes(ByteArray(earlier.size) { 7 })
        }
        assertEquals(2, lines(to).size)
        assertTrue("it waits", file.exists())
        library.restart {
            path.writeBytes(whole)
            previous.writeBytes(earlier)
        }
        assertEquals(listOf(from), library.pageIds(doc))
        assertEquals(4, lines(from).size)
        assertFalse(file.exists())
    }

    @Test
    fun aPageThatIsGoneHasNothingOnItsWay() {
        prepare()
        runBlocking { app.pages.deletePages(doc, listOf(to)) }
        library.restart()
        assertEquals(4, lines(from).size)
        assertFalse(file.exists())
        // the page they come from: the copies are all there is
        app.files.arrivals.coming(from, ArrivalNotes.Note(doc, "gone", listOf(1)))
        library.restart()
        assertEquals(4, lines(from).size)
        assertFalse(file.exists())
    }

    @Test
    fun aNoteOfSeveralPagesIsReadLineByLineAndANoteNobodyCanReadIsNone() {
        prepare()
        val note = app.files.arrivals.read().getValue(to)
        app.files.arrivals.coming("other", ArrivalNotes.Note(doc, from, listOf(9)))
        assertEquals(setOf(to, "other"), ArrivalNotes(library.docs).read().keys)
        app.files.arrivals.settled("other")
        app.files.arrivals.settled("nobody")
        assertEquals(mapOf(to to note), ArrivalNotes(library.docs).read())
        assertArrayEquals(longArrayOf(note.ids[0], note.ids[1]), note.ids.toLongArray())
        library.restart { file.writeText("{") }
        assertEquals("nothing is taken away without it", listOf(4, 2), listOf(lines(from).size, lines(to).size))
        app.files.arrivals.coming(to, note)
        library.restart()
        assertEquals(listOf(from), library.pageIds(doc))
    }
}
