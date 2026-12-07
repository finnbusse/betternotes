package de.finnbusse.betternotes.feature.editor.render

import de.finnbusse.betternotes.core.model.PaperColors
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
}
