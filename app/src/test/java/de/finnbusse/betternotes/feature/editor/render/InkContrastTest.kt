package de.finnbusse.betternotes.feature.editor.render

import de.finnbusse.betternotes.core.data.db.PageEntity
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.PaperColors
import de.finnbusse.betternotes.core.model.PaperTemplate
import org.junit.Assert.assertEquals
import org.junit.Test

/** Neutral ink/text that would vanish on its paper is drawn in the contrasting neutral. */
class InkContrastTest {
    private val black = 0xFF1F1F1F.toInt()
    private val white = 0xFFFFFFFF.toInt()
    private val red = 0xFFD93B30.toInt()
    private val blue = 0xFF2856C9.toInt()

    @Test
    fun darkOnDarkBecomesLight() {
        assertEquals(InkContrast.ON_DARK, InkContrast.forPaper(black, PaperColors.INK))
        assertEquals(InkContrast.ON_DARK, InkContrast.forPaper(0xFF000000.toInt(), PaperColors.SLATE))
        // alpha is kept
        assertEquals(0x80000000.toInt() or (InkContrast.ON_DARK and 0xFFFFFF), InkContrast.forPaper(0x80111111.toInt(), PaperColors.INK))
    }

    @Test
    fun lightOnLightBecomesDark() {
        assertEquals(InkContrast.ON_LIGHT, InkContrast.forPaper(white, PaperColors.WHITE))
        assertEquals(InkContrast.ON_LIGHT, InkContrast.forPaper(0xFFF0F0F0.toInt(), PaperColors.IVORY))
    }

    @Test
    fun everythingElseStaysAsChosen() {
        assertEquals(black, InkContrast.forPaper(black, PaperColors.WHITE))
        assertEquals(white, InkContrast.forPaper(white, PaperColors.INK))
        // coloured inks never change, not even dark ones on dark paper
        assertEquals(red, InkContrast.forPaper(red, PaperColors.INK))
        assertEquals(blue, InkContrast.forPaper(blue, PaperColors.INK))
        assertEquals(0xFF0B1F4A.toInt(), InkContrast.forPaper(0xFF0B1F4A.toInt(), PaperColors.INK))
        // a mid grey still reads on white
        assertEquals(0xFF8A8A8A.toInt(), InkContrast.forPaper(0xFF8A8A8A.toInt(), PaperColors.WHITE))
    }

    @Test
    fun defaultTextColourContrasts() {
        assertEquals(InkContrast.ON_DARK, InkContrast.textColor(PaperColors.INK))
        assertEquals(InkContrast.ON_LIGHT, InkContrast.textColor(PaperColors.WHITE))
    }

    @Test
    fun storedColoursAreShownByTheSameRuleAndOnlyWhenThereIsAPaper() {
        assertEquals(InkContrast.ON_DARK, InkContrast.shown(black, PaperColors.INK))
        assertEquals(black, InkContrast.shown(black, PaperColors.WHITE))
        assertEquals(red, InkContrast.shown(red, PaperColors.INK))
        // no paper given: exactly what is stored
        assertEquals(black, InkContrast.shown(black, InkContrast.AS_STORED))
        assertEquals(white, InkContrast.shown(white, InkContrast.AS_STORED))
        // showing what is shown changes nothing: a wet stroke and its tile have one colour
        for (paper in intArrayOf(PaperColors.WHITE, PaperColors.IVORY, PaperColors.SLATE, PaperColors.INK)) {
            for (v in 0..255) {
                val grey = 0xFF000000.toInt() or (v shl 16) or (v shl 8) or v
                val once = InkContrast.forPaper(grey, paper)
                assertEquals(once, InkContrast.forPaper(once, paper))
            }
        }
    }

    @Test
    fun engineFlagsCarryThePaper() {
        assertEquals(0, InkContrast.renderFlags(InkContrast.AS_STORED))
        val flags = InkContrast.renderFlags(PaperColors.INK)
        assertEquals(NativeEngine.RENDER_PAPER, flags and 0xFF)
        assertEquals(PaperColors.INK and 0xFFFFFF, flags ushr 8)
        // the bit of the selection is free next to it
        assertEquals(0, flags and NativeEngine.RENDER_SKIP_SELECTED)
        // black paper is a paper too
        assertEquals(NativeEngine.RENDER_PAPER, InkContrast.renderFlags(0xFF000000.toInt()))
    }

    @Test
    fun aPdfPageIsLightPaper() {
        val page = PageEntity(id = "p", docId = "d", position = 0, width = 595f, height = 842f, template = PaperTemplate.BLANK, paperColor = PaperColors.INK, spacing = 20f, createdAt = 0, modifiedAt = 0)
        assertEquals(PaperColors.INK, InkContrast.paperOf(page))
        assertEquals(PaperColors.WHITE, InkContrast.paperOf(page.copy(pdfAsset = "a.pdf")))
        // a paper is always opaque, so it is never mistaken for "as stored"
        assertEquals(0xFF000000.toInt(), InkContrast.paperOf(page.copy(paperColor = 0)))
    }

    @Test
    fun textIsJudgedAgainstWhatLiesUnderIt() {
        // nothing under it but the paper
        assertEquals(PaperColors.INK, InkContrast.under(0, PaperColors.INK))
        // an opaque fill hides the paper
        assertEquals(0xFFFFE14D.toInt(), InkContrast.under(0xFFFFE14D.toInt(), PaperColors.INK))
        // a translucent one is mixed with it
        assertEquals(0xFF808080.toInt(), InkContrast.under(0x80FFFFFF.toInt(), 0xFF000000.toInt()))
        assertEquals(InkContrast.AS_STORED, InkContrast.under(0xFFFFE14D.toInt(), InkContrast.AS_STORED))
    }
}
