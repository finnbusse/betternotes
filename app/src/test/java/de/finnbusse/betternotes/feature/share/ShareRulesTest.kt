package de.finnbusse.betternotes.feature.share

import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.data.db.DocumentEntity
import de.finnbusse.betternotes.core.data.db.PageEntity
import de.finnbusse.betternotes.core.data.newId
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.testing.testContainer
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Which place comes first, and what is believed of a name. */
@RunWith(AndroidJUnit4::class)
class ShareRulesTest {
    private fun document(title: String, opened: Long?, last: Int = 0, pages: Int = 5, type: DocumentType = DocumentType.NOTEBOOK, modified: Long = 0) =
        DocumentEntity(id = title, folderId = null, title = title, type = type, coverColor = 0, createdAt = 0, modifiedAt = modified, lastOpenedAt = opened, lastPageIndex = last, pageCount = pages)

    private fun likely(pictures: Int, vararg documents: DocumentEntity) = SharePlace.likely(documents.toList(), pictures, emptyList()).map {
        when (it) {
            is SharePlace.After -> "${it.document.title} after ${it.position}"
            is SharePlace.On -> "${it.document.title} on ${it.index}"
            SharePlace.NewNotebook -> "new"
        }
    }

    @Test
    fun theNotebookOpenedLastComesFirstWithThePageItWasLeftAt() {
        val maths = document("Mathe", opened = 200, last = 2)
        val physics = document("Physik", opened = 100, last = 1)
        assertEquals(listOf("Mathe after 3"), likely(0, physics, maths))
        assertEquals(listOf("Mathe after 3", "Mathe on 2"), likely(1, physics, maths))
        // Two on one page would cover each other.
        assertEquals(listOf("Mathe after 3"), likely(2, physics, maths))
    }

    @Test
    fun onAWhiteboardOnlyPicturesCanBeLaid() {
        val board = document("Ideen", opened = 300, type = DocumentType.WHITEBOARD, pages = 1)
        val maths = document("Mathe", opened = 200, last = 4)
        assertEquals(listOf("Ideen on 0", "Mathe after 5"), likely(3, board, maths))
        assertEquals(listOf("Mathe after 5"), likely(0, board, maths))
        assertEquals("a board nobody looks at now is none of the likely places", listOf("Mathe after 5", "Mathe on 4"), likely(1, board.copy(lastOpenedAt = 100), maths))
        assertEquals(emptyList<String>(), likely(0, board))
    }

    @Test
    fun aNotebookNobodyHasOpenedGoesOnAtItsEnd() {
        assertEquals(listOf("Neu after 5"), likely(0, document("Alt", opened = null, modified = 1), document("Neu", opened = null, modified = 2)))
        assertEquals(emptyList<String>(), likely(1))
        // A page that is gone by now, and a notebook without any.
        assertEquals(listOf("Mathe after 5"), likely(0, document("Mathe", opened = 1, last = 90)))
        assertEquals(listOf("Mathe after 0"), likely(1, document("Mathe", opened = 1, pages = 0)))
    }

    /** Pages of the PDFs [assets], null for one of paper. */
    private fun behind(document: DocumentEntity, vararg assets: String?): Int {
        val pages = assets.mapIndexed { i, asset -> PageEntity("$i", document.id, i, 595f, 842f, PaperTemplate.RULED, -1, spacing = 20f, pdfAsset = asset, createdAt = 0, modifiedAt = 0) }
        return (SharePlace.of(document.copy(pageCount = assets.size), pages) as SharePlace.After).position
    }

    @Test
    fun aSheetThatWasSharedStaysInOnePiece() {
        val one = newId()
        val other = newId()
        fun sheet(share: String, file: Int = 0) = "pdf-$share-$file.pdf"
        fun maths(last: Int) = document("Mathe", opened = 1, last = last)
        val pages = arrayOf(null, sheet(one), sheet(one), sheet(one, 1), sheet(other), null)
        assertEquals(1, behind(maths(0), *pages))
        assertEquals("behind all files of the share", listOf(4, 4, 4), (1..3).map { behind(maths(it), *pages) })
        assertEquals(5, behind(maths(4), *pages))
        assertEquals(6, behind(maths(5), *pages))
        assertEquals("to the end of the notebook", 2, behind(maths(0), sheet(one), sheet(one)))
        // A PDF that was imported is a book: the sheet belongs to the page that is open.
        val book = "pdf-${newId()}.pdf"
        assertEquals(2, behind(maths(1), book, book, book))
        // So is one a notebook was made of, but not before anybody has turned a page of it.
        val made = document(one, opened = 1)
        assertEquals(3, behind(made, sheet(one), sheet(one), sheet(one)))
        assertEquals(2, behind(made.copy(lastPageIndex = 1), sheet(one), sheet(one), sheet(one)))
    }

    @Test
    fun aNameIsOnlyShownAndCannotDisguiseItself() {
        assertEquals("Blatt 7.pdf", IncomingShare.cleanName("  Blatt\n7.pdf\u0000 "))
        // "right to left" turns the end of a name around.
        assertEquals("Blattfdp.exe", IncomingShare.cleanName("Blatt\u202Efdp.exe"))
        assertEquals("", IncomingShare.cleanName("\u200B\t"))
        val long = IncomingShare.cleanName("a" + "\uD83D\uDE00".repeat(300))
        assertTrue("${long.length}", long.length in 100..120)
        assertFalse("no half of a sign at the end", long.last().isHighSurrogate())
        assertEquals("betternotes.db", IncomingShare.cleanName("../../databases/betternotes.db"))
        assertEquals("Blatt.pdf", IncomingShare.cleanName("/storage/emulated/0/Blatt.pdf"))
        assertEquals("Aufgaben 3/4.pdf", IncomingShare.cleanName("Aufgaben 3/4.pdf"))
    }

    @Test
    fun onlyWhatNobodyCameBackToIsSweptAway() {
        val app = testContainer()
        val day = 24L * 60 * 60 * 1000
        val now = System.currentTimeMillis()
        fun folder(name: String, age: Long) = File(IncomingShare.folder(app), name).apply {
            mkdirs()
            File(this, "0").writeText("x")
            setLastModified(now - age)
        }
        folder("fresh", day / 2)
        folder("old", 2 * day)
        folder("kept", 2 * day)
        // The clock was set back since: a file from tomorrow would stay forever.
        folder("tomorrow", -2 * day)
        // Pictures that go on a page wait longer for somebody to open the notebook.
        fun note(name: String, age: Long) = folder(name, 0).let {
            PictureNote.write(it, "notebook", "page", listOf(File(it, "0")))
            it.setLastModified(now - age)
        }
        note("waiting", 20 * day)
        note("forgotten", 40 * day)
        IncomingShare.sweep(app, keep = setOf("kept"), now = now)
        assertEquals(listOf("fresh", "kept", "waiting"), IncomingShare.folder(app).list()!!.sorted())
        IncomingShare.folder(app).deleteRecursively()
    }
}
