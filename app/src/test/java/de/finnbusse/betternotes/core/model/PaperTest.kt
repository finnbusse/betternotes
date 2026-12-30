package de.finnbusse.betternotes.core.model

import de.finnbusse.betternotes.core.data.db.DocumentEntity
import de.finnbusse.betternotes.core.data.db.PageEntity
import de.finnbusse.betternotes.core.data.isImported
import de.finnbusse.betternotes.core.data.paper
import de.finnbusse.betternotes.core.data.paperAt
import de.finnbusse.betternotes.core.data.withPaper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class PaperTest {
    @Test
    fun aPatternWithItsMarginIsEveryTemplateExactlyOnce() {
        assertEquals(PaperTemplate.entries.toSet(), PaperPattern.entries.flatMap { listOf(it.template(true), it.template(false)) }.toSet())
        for (template in PaperTemplate.entries) assertEquals(template, template.pattern.template(template.withMargin))
        assertEquals(listOf(PaperPattern.SQUARED, PaperPattern.LINED), PaperPattern.entries.filter { it.hasMargin })
        assertEquals(listOf(PaperPattern.BLANK, PaperPattern.MILLIMETRE), PaperPattern.entries.filterNot { it.hasDistance })
        // With and without a margin the lines are equally far apart.
        for (template in PaperTemplate.entries) assertEquals(template.pattern.distance, template.defaultSpacing, 0f)
    }

    @Test
    fun theOwnDistanceOfAPatternIsOneOfItsSuggestions() {
        for (pattern in PaperPattern.entries.filter { it.hasDistance }) {
            assertEquals(pattern.name, 1, pattern.suggestions.count { it == pattern.distance })
            assertEquals(pattern.suggestions.sorted(), pattern.suggestions)
        }
        assertEquals(listOf("7", "9", "11"), PaperPattern.LINED.suggestions.map { Lengths.millimetres(it, Locale.GERMANY) })
        assertEquals(listOf("1,6", "2", "2,4"), PaperPattern.MUSIC.suggestions.map { Lengths.millimetres(it, Locale.GERMANY) })
    }

    @Test
    fun lengthsAreUnderstoodAsPeopleWriteThem() {
        val sevenAndAHalf = 7.5f * 72f / 25.4f
        for (text in listOf("7,5", "7.5", " 7,5 mm", "7.5MM", "0,75 cm", "0.75cm", ",75 cm", "٧٫٥".replace('٫', ','))) {
            assertEquals(text, sevenAndAHalf, Lengths.parse(text)!!, 1e-4f)
        }
        assertEquals(21.26f, Lengths.parse("0,75 cm")!!, 0.001f)
        assertEquals(18f, Lengths.parse("0.25 in")!!, 0f)
        assertEquals(18f, Lengths.parse("0.25\"")!!, 0f)
        assertEquals(12f, Lengths.parse("12 pt")!!, 0f)
        assertEquals(Lengths.ofMillimetres(15f), Lengths.parse("15mm")!!, 0f)
        assertEquals(Lengths.ofMillimetres(7f), Lengths.parse("7,")!!, 0f)
        assertEquals(0f, Lengths.parse("0")!!, 0f)
        for (text in listOf("", " ", ",", "abc", "-3", "1e9", "7,5,5", "7 m", "7 5", "9".repeat(60))) assertNull(text, Lengths.parse(text))
    }

    @Test
    fun lengthsAreShownWithoutNeedlessZeros() {
        fun shown(text: String, locale: Locale = Locale.GERMANY) = Lengths.millimetres(Lengths.parse(text)!!, locale)
        assertEquals("7,5", shown("7,50"))
        assertEquals("6,25", shown("6,25"))
        assertEquals("6,35", shown("0,25 in"))
        assertEquals("9", Lengths.millimetres(PaperTemplate.RULED.defaultSpacing, Locale.GERMANY))
        assertEquals("1189", shown("1189"))
        assertEquals("7.5", shown("7,5", Locale.US))
        // What is shown can be typed again, in every language.
        for (locale in listOf(Locale.GERMANY, Locale.US, Locale.forLanguageTag("ar-EG"), Locale.forLanguageTag("fa"))) {
            val read = Lengths.parse(shown("7,25", locale).replace('٫', ','))
            assertTrue("$locale", Lengths.same(Lengths.parse("7,25")!!, read!!))
        }
    }

    @Test
    fun lengthsAreTheSameWhenTheyReadTheSame() {
        assertTrue(Lengths.same(25.5f, Lengths.ofMillimetres(9f)))
        assertTrue(Lengths.same(17f, Lengths.ofMillimetres(6f)))
        assertFalse(Lengths.same(Lengths.ofMillimetres(7.5f), Lengths.ofMillimetres(7.51f)))
    }

    @Test
    fun aSizeIsKnownUprightAndLying() {
        for (size in PaperSize.entries) {
            assertEquals(size, PaperSize.of(size.width, size.height))
            assertEquals(size, PaperSize.of(size.height, size.width))
            assertEquals(size, PaperSize.nearest(size.height, size.width))
        }
        // As a PDF says it, and as somebody types it.
        assertEquals(PaperSize.A4, PaperSize.of(595.28f, 841.89f))
        assertEquals(PaperSize.A4, PaperSize.of(Lengths.parse("210")!!, Lengths.parse("297")!!))
        val own = Lengths.ofMillimetres(200f) to Lengths.ofMillimetres(260f)
        assertNull(PaperSize.of(own.first, own.second))
        assertEquals(PaperSize.LETTER, PaperSize.nearest(own.first, own.second))
        assertEquals(PaperSize.A3, PaperSize.nearest(3370f, 2384f))
    }

    @Test
    fun thePaletteHasALightAndADarkSide() {
        assertEquals(PaperColors.all, PaperColors.light + PaperColors.dark)
        assertEquals(listOf(PaperColors.SLATE, PaperColors.INK), PaperColors.dark)
    }

    @Test
    fun anotherPatternKeepsTheSheetAndItsColour() {
        val sheet = PageSpec(420f, 595f, PaperTemplate.RULED_MARGIN, PaperColors.SAND, 40f)
        assertEquals(PageSpec(420f, 595f, PaperTemplate.GRID_MARGIN, PaperColors.SAND, PaperPattern.SQUARED.distance), sheet.with(PaperPattern.SQUARED))
        assertEquals(PageSpec(420f, 595f, PaperTemplate.GRID, PaperColors.SAND, 20f), sheet.with(PaperPattern.SQUARED, margin = false, distance = 20f))
        assertNull(OwnSheet("ab12", 0, 612f, 792f).spec().with(PaperPattern.LINED).own)
    }

    // ------------------------------------------------------------------ pages

    private fun page(position: Int, spec: PageSpec, pdf: String? = null, index: Int = 0) = PageEntity(
        "p$position", "d", position, spec.width, spec.height, spec.template, spec.paperColor, spec.spacing, pdf, index, createdAt = 0, modifiedAt = 0,
    )

    @Test
    fun theNameOfItsPdfTellsAnOwnPaperFromAnImport() {
        val letter = OwnSheet("0af3", 1, 612f, 792f)
        val own = page(0, letter.spec(), OwnPaper.asset("0af3"), 1)
        assertFalse(own.isImported)
        assertEquals(letter.spec(), own.paper())
        for (name in listOf("pdf-0af3.pdf", "share-paper-0af3.pdf", "paper-.pdf", "paper-../x.pdf", "paper-0af3.pdf.tmp", "Paper-0af3.pdf")) {
            assertTrue(name, page(0, letter.spec(), name).isImported)
            assertNull(name, OwnPaper.of(name))
        }
        assertFalse(page(0, letter.spec()).isImported)
    }

    @Test
    fun aNewPageHasThePaperOfTheOneBeforeIt() {
        val standard = PageSpec(595f, 842f, PaperTemplate.DOTTED, PaperColors.SKY)
        val squares = PageSpec(420f, 595f, PaperTemplate.GRID, PaperColors.SAND, 21f)
        val import = PageSpec(720f, 540f, PaperTemplate.BLANK, PaperColors.WHITE)
        val letter = OwnSheet("0af3", 0, 612f, 792f).spec()

        assertEquals(standard, emptyList<PageEntity>().paperAt(0, standard))
        assertEquals(standard, listOf(page(0, squares)).paperAt(0, standard))
        assertEquals(squares, listOf(page(0, squares)).paperAt(1, standard))
        assertEquals(squares, listOf(page(0, squares)).paperAt(Int.MAX_VALUE, standard))
        assertEquals(letter, listOf(page(0, squares), page(1, letter, "paper-0af3.pdf")).paperAt(2, standard))

        // Behind an import: the paper before it, as large as the import; an own paper has its size.
        assertEquals(standard.copy(width = 720f, height = 540f), listOf(page(0, import, "pdf-1.pdf")).paperAt(1, standard))
        assertEquals(squares.copy(width = 720f, height = 540f), listOf(page(0, squares), page(1, import, "pdf-1.pdf"), page(2, import, "pdf-1.pdf", 1)).paperAt(3, standard))
        assertEquals(letter, listOf(page(0, letter, "paper-0af3.pdf"), page(1, import, "pdf-1.pdf")).paperAt(2, standard))
    }

    @Test
    fun aDocumentNotesThePaperOfNewPages() {
        val document = DocumentEntity("d", null, DocumentType.NOTEBOOK, "", 0, 0, 0, null)
        val spec = PageSpec(420f, 595f, PaperTemplate.GRID_MARGIN, PaperColors.SLATE, 21f)
        assertEquals(spec, document.withPaper(spec).paper())
    }
}
