package de.finnbusse.betternotes.feature.editor.render

import de.finnbusse.betternotes.core.model.Lengths
import de.finnbusse.betternotes.core.model.OwnSheet
import de.finnbusse.betternotes.core.model.PageSpec
import de.finnbusse.betternotes.core.model.PaperColors
import de.finnbusse.betternotes.core.model.PaperPattern
import de.finnbusse.betternotes.core.model.PaperSize
import de.finnbusse.betternotes.core.model.PaperStandards
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.core.model.pattern
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PaperLimitsTest {
    private fun mm(value: Float) = Lengths.ofMillimetres(value)
    private fun sheet(template: PaperTemplate, width: Float = PaperSize.A4.width, height: Float = PaperSize.A4.height, spacing: Float = template.defaultSpacing) =
        PageSpec(width, height, template, PaperColors.WHITE, spacing)

    @Test
    fun theDistancesFollowFromTheSheet() {
        // Three squares across an A4 sheet are 70 mm each.
        assertEquals(mm(1f)..mm(70f), PaperLimits.distance(sheet(PaperTemplate.GRID)))
        // On a larger sheet they can be larger, and the smallest would be grey on a phone.
        assertEquals(mm(3f)..mm(280f), PaperLimits.distance(sheet(PaperTemplate.GRID, mm(841f), mm(1189f))))
        // A sheet that lies has the same.
        assertEquals(PaperLimits.distance(sheet(PaperTemplate.DOTTED)), PaperLimits.distance(sheet(PaperTemplate.DOTTED, PaperSize.A4.height, PaperSize.A4.width)))
        // A board is measured like an A4 sheet.
        assertEquals(PaperLimits.distance(sheet(PaperTemplate.GRID)), PaperLimits.distance(PaperStandards().board(PaperPattern.SQUARED)))
    }

    @Test
    fun whatHasNoDistanceHasNoLimits() {
        assertNull(PaperLimits.distance(sheet(PaperTemplate.BLANK)))
        assertNull(PaperLimits.distance(sheet(PaperTemplate.GRAPH_MM)))
        assertNull(PaperLimits.distance(OwnSheet("ab12", 0, 595f, 842f).spec()))
    }

    /** At its largest distance every pattern still is one, and one millimetre more would leave too little of it. */
    @Test
    fun theLargestDistanceStillShowsThePattern() {
        for (template in PaperTemplate.entries.filter { it.pattern.hasDistance }) for (size in PaperSize.entries) {
            val spec = sheet(template, size.width, size.height)
            val range = PaperLimits.distance(spec)!!
            assertTrue("$template $size", PaperGeometry.rulings(template, range.endInclusive, size.width, size.height) >= 3)
            assertTrue("$template $size", PaperGeometry.rulings(template, range.endInclusive + mm(1f), size.width, size.height) < 3)
            for (suggestion in template.pattern.suggestions) assertTrue("$template $size $suggestion", suggestion in range)
        }
    }

    @Test
    fun whatIsImpossibleIsMovedToTheNearestPossible() {
        for (template in PaperTemplate.entries) assertEquals(sheet(template), PaperLimits.fit(sheet(template)))
        val tiny = PaperLimits.fit(sheet(PaperTemplate.GRID, 1f, 1f, spacing = mm(60f)))
        assertEquals(mm(52f), tiny.width, 0f)
        assertEquals(mm(17f), tiny.spacing, 0f)
        assertEquals(mm(1189f), PaperLimits.fit(sheet(PaperTemplate.BLANK, 1e6f, 1e6f)).height, 0f)
        val board = PaperStandards().board()
        assertEquals(board, PaperLimits.fit(board))
        val own = OwnSheet("ab12", 0, 40f, 9000f).spec()
        assertEquals(own, PaperLimits.fit(own))
    }
}
