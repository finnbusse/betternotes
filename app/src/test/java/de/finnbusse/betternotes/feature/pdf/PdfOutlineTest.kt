package de.finnbusse.betternotes.feature.pdf

import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.data.db.PageEntity
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.testing.testContainer
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.file.Files

@RunWith(AndroidJUnit4::class)
class PdfOutlineTest {
    private fun page(index: Int, asset: String?, pdfPage: Int = 0) =
        PageEntity("p$index", "d", index, 595f, 842f, PaperTemplate.BLANK, -1, 24f, asset, pdfPage, createdAt = 0, modifiedAt = 0)

    private fun item(title: String, page: Int, level: Int = 0) = PdfOutlineItem(title, page, level)

    @Test
    fun outlineMapsOntoPagePositions() {
        // A notebook page in front, then the PDF in its original order.
        val pages = listOf(page(0, null)) + (0 until 4).map { page(it + 1, "a.pdf", it) }
        val toc = tableOfContents(mapOf("a.pdf" to listOf(item("Intro", 0), item("Sub", 1, 1), item("Chapter 2", 3))), pages)
        assertEquals(listOf(TocEntry("Intro", 0, 1), TocEntry("Sub", 1, 2), TocEntry("Chapter 2", 0, 4)), toc)
    }

    @Test
    fun reorderedAndDeletedPagesAreFollowed() {
        // PDF pages 3, 0, 2 remain (1 was deleted), in a new order.
        val pages = listOf(page(0, "a.pdf", 3), page(1, "a.pdf", 0), page(2, "a.pdf", 2))
        val toc = tableOfContents(
            mapOf("a.pdf" to listOf(item("Intro", 0), item("Gone", 1), item("Chapter 2", 3), item("After the end", 7))),
            pages,
        )
        // "Gone" points at the next remaining PDF page (2); nothing is left of "After the end".
        assertEquals(listOf(TocEntry("Intro", 0, 1), TocEntry("Gone", 0, 2), TocEntry("Chapter 2", 0, 0)), toc)
    }

    @Test
    fun aSectionWithNoPagesLeftIsDropped() {
        // Chapter 2 (PDF pages 2-3, with a subsection) was deleted completely; chapter 3 starts at 4.
        val outline = listOf(item("Chapter 1", 0), item("Chapter 2", 2), item("2.1", 3, 1), item("Chapter 3", 4), item("3.1", 4, 1))
        val pages = listOf(page(0, "a.pdf", 0), page(1, "a.pdf", 1), page(2, "a.pdf", 4), page(3, "a.pdf", 5))
        assertEquals(
            listOf(TocEntry("Chapter 1", 0, 0), TocEntry("Chapter 3", 0, 2), TocEntry("3.1", 1, 2)),
            tableOfContents(mapOf("a.pdf" to outline), pages),
        )
        // A chapter that only lost its first pages starts at what is left of it.
        val partly = listOf(page(0, "a.pdf", 0), page(1, "a.pdf", 3), page(2, "a.pdf", 4))
        assertEquals(
            listOf(TocEntry("Chapter 1", 0, 0), TocEntry("Chapter 2", 0, 1), TocEntry("2.1", 1, 1), TocEntry("Chapter 3", 0, 2), TocEntry("3.1", 1, 2)),
            tableOfContents(mapOf("a.pdf" to outline), partly),
        )
    }

    @Test
    fun severalPdfsBlankTitlesAndDeepLevels() {
        val pages = listOf(page(0, "b.pdf", 0), page(1, "a.pdf", 0), page(2, "b.pdf", 1))
        val toc = tableOfContents(
            mapOf(
                "a.pdf" to listOf(item("A", 0)),
                "b.pdf" to listOf(item("  ", 0), item(" B1 ", 0, 9), item("B2", 1)),
                "unused.pdf" to listOf(item("X", 0)),
            ),
            pages,
        )
        assertEquals(listOf(TocEntry("B1", MAX_TOC_LEVEL, 0), TocEntry("B2", 0, 2), TocEntry("A", 0, 1)), toc)
        assertTrue(tableOfContents(emptyMap(), pages).isEmpty())
        assertTrue(tableOfContents(mapOf("a.pdf" to listOf(item("A", 0))), listOf(page(0, null))).isEmpty())
    }

    @Test
    fun currentSectionIsTheDeepestStartedOne() {
        val toc = listOf(TocEntry("Intro", 0, 1), TocEntry("Sub", 1, 1), TocEntry("Chapter 2", 0, 4))
        assertEquals(-1, currentTocEntry(toc, 0))
        assertEquals(1, currentTocEntry(toc, 1))
        assertEquals(1, currentTocEntry(toc, 3))
        assertEquals(2, currentTocEntry(toc, 9))
        assertEquals(-1, currentTocEntry(emptyList(), 3))
    }

    @Test
    fun pageSourceReadsAndCachesTheOutline() = runBlocking {
        val app = testContainer()
        val dir = Files.createTempDirectory("bn-outline").toFile()
        val file = PdfFixtures.copy("fixture.pdf", File(dir, "in").apply { mkdirs() })
        val result = DefaultPdfImporter(app).importAsDocument(Uri.fromFile(file), null) as ImportResult.Success
        val pages = app.pages.getPages(result.docId)
        val asset = pages.first().pdfAsset!!
        val outline = app.pdfSource.outline(result.docId, asset)
        assertEquals(listOf("Intro", "Sub", "Chapter 2"), outline.map { it.title })
        // Cached: still answered after the file is gone.
        app.files.assetFile(result.docId, asset).delete()
        assertEquals(outline, app.pdfSource.outline(result.docId, asset))
        assertTrue(app.pdfSource.outline(result.docId, "missing.pdf").isEmpty())
        assertEquals(3, tableOfContents(mapOf(asset to outline), pages).size)
    }

    @Test
    fun printFileNames() {
        assertEquals("Skript Mathe.pdf", PdfPrintAdapter.printFileName(" Skript Mathe "))
        assertEquals("a_b.pdf", PdfPrintAdapter.printFileName("a/b"))
        assertEquals("BetterNotes.pdf", PdfPrintAdapter.printFileName(""))
        assertEquals("Report.PDF", PdfPrintAdapter.printFileName("Report.PDF"))
    }
}
