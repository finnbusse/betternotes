package de.finnbusse.betternotes.feature.pdf

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files

/** What is kept of the printed lines of a PDF, and how often its file is read for them. */
class PdfTextRowsTest {
    private val dir: File = Files.createTempDirectory("bn-text-rows").toFile()
    private val asked = mutableListOf<List<Int>>()
    private var fails = false

    /** Every page has as many lines as its number says. */
    private val toolkit = object : PdfToolkit by NativePdfToolkit {
        override fun textRows(path: String, pages: List<Int>): List<List<PdfTextRow>> {
            asked += pages
            check(!fails)
            return pages.map { page -> List(page) { PdfTextRow(0f, 0f, 1f, 1f, floatArrayOf(0f, 1f)) } }
        }
    }
    private val rows = PdfTextRows({ File(dir, it) }, toolkit)
    private fun read(asset: String, vararg pages: Int) = runBlocking { rows.read(asset, pages.asList()) }

    @Test
    fun allPagesAreReadInOneGo() {
        File(dir, "a").writeText("%PDF-")
        assertTrue(read("a", 3, 1, 0))
        assertEquals(listOf(listOf(3, 1, 0)), asked)
        assertEquals(listOf(0, 1, null, 3), (0..3).map { rows.of("a", it)?.size })
        assertNull(rows.of("b", 1))
    }

    @Test
    fun aFileThatIsNotThereYetIsAskedAgain() {
        assertFalse(read("a", 1))
        assertNull(rows.of("a", 1))
        assertEquals(emptyList<List<Int>>(), asked)
        File(dir, "a").writeText("%PDF-")
        assertTrue(read("a", 1))
        assertEquals(1, rows.of("a", 1)?.size)
    }

    @Test
    fun aFileThatCannotBeReadHasNoLines() {
        File(dir, "a").writeText("something else")
        fails = true
        assertTrue(read("a", 1, 2))
        assertEquals(listOf(0, 0), listOf(1, 2).map { rows.of("a", it)?.size })
    }

    @Test
    fun aHugeFileIsLeftAlone() {
        RandomAccessFile(File(dir, "a"), "rw").use { it.setLength(PdfTextRows.LARGEST + 1) }
        assertTrue(read("a", 1))
        assertEquals(0, rows.of("a", 1)?.size)
        assertEquals(emptyList<List<Int>>(), asked)
    }
}
