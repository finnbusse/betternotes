package de.finnbusse.betternotes.core.model

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PaperStandardsTest {
    /** As [de.finnbusse.betternotes.core.data.SettingsRepository] stores them. */
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; coerceInputValues = true }

    private val seven = Lengths.ofMillimetres(7f)
    private val own = OwnSheet("ab12", 2, 420f, 595f)

    @Test
    fun whoNeverTouchedThePaperStartsWithLinesAndAMargin() {
        val spec = AppSettings().paper.spec { false }
        assertEquals(PageSpec(595f, 842f, PaperTemplate.RULED_MARGIN, PaperColors.WHITE, PaperTemplate.RULED_MARGIN.defaultSpacing), spec)
        // Other settings are no paper.
        assertEquals(PaperStandards(), AppSettings(displayName = "Kim", defaultScrollMode = ScrollMode.HORIZONTAL).paper)
    }

    @Test
    fun whoChoseAPaperBeforeKeepsExactlyThat() {
        val (longSide, shortSide) = PaperSize.A4.landscape()
        val chosen = mapOf(
            AppSettings(defaultTemplate = PaperTemplate.GRID) to PageSpec(595f, 842f, PaperTemplate.GRID, PaperColors.WHITE),
            AppSettings(defaultPaperColor = PaperColors.IVORY) to PageSpec(595f, 842f, PaperTemplate.RULED, PaperColors.IVORY),
            AppSettings(defaultPaperColor = PaperColors.INK) to PageSpec(595f, 842f, PaperTemplate.RULED, PaperColors.INK),
            AppSettings(defaultSpacing = seven) to PageSpec(595f, 842f, PaperTemplate.RULED, PaperColors.WHITE, seven),
            AppSettings(defaultPaperSize = PaperSize.A5) to PageSpec(PaperSize.A5.width, PaperSize.A5.height, PaperTemplate.RULED, PaperColors.WHITE),
            AppSettings(defaultLandscape = true) to PageSpec(longSide, shortSide, PaperTemplate.RULED, PaperColors.WHITE),
            AppSettings(defaultTemplate = PaperTemplate.MUSIC, defaultPaperColor = PaperColors.SLATE, defaultPaperSize = PaperSize.LETTER, defaultLandscape = true) to
                PageSpec(PaperSize.LETTER.height, PaperSize.LETTER.width, PaperTemplate.MUSIC, PaperColors.SLATE),
        )
        for ((settings, spec) in chosen) assertEquals(spec, settings.paper.spec { false })
    }

    /** The way from the old fields is gone once: whoever then chooses what was delivered earlier gets that. */
    @Test
    fun theStandardsOfTodayComeOnlyOnce() {
        val before = json.decodeFromString<AppSettings>("""{"defaultTemplate":"RULED","defaultPaperColor":-1,"defaultSpacing":null,"defaultPaperSize":"A4","defaultLandscape":false}""")
        assertNull(before.storedPaper)
        assertEquals(PaperStandards(), before.paper)

        val lines = before.withDefaultPaper(before.paper.spec(PaperPattern.LINED).copy(template = PaperTemplate.RULED))
        val read = json.decodeFromString<AppSettings>(json.encodeToString(lines))
        assertEquals(PaperTemplate.RULED, read.defaultTemplate)
        assertEquals(PaperTemplate.RULED, read.paper.spec { false }.template)
        assertEquals(lines, read)
    }

    /** A version before 1.5 that gets these settings (out of a backup) finds the same paper. */
    @Test
    fun anEarlierVersionReadsTheSamePaper() {
        val papers = listOf(
            PageSpec(595f, 842f, PaperTemplate.GRID_MARGIN, PaperColors.IVORY, seven),
            PageSpec(842f, 595f, PaperTemplate.RULED, PaperColors.WHITE),
            PageSpec(PaperSize.A5.width, PaperSize.A5.height, PaperTemplate.CORNELL, PaperColors.INK, seven),
        )
        for (spec in papers) {
            val stored = AppSettings().withDefaultPaper(spec)
            assertEquals(spec, stored.paper.spec { false })
            // Without what only this version knows, the old fields say the same.
            assertEquals(spec, stored.copy(storedPaper = null).paper.spec { false })
        }
        // A size of one's own is the nearest one there.
        val card = AppSettings().withDefaultPaper(PageSpec(Lengths.ofMillimetres(150f), Lengths.ofMillimetres(208f), PaperTemplate.GRID, PaperColors.WHITE))
        assertEquals(PaperSize.A5, card.defaultPaperSize)
        assertEquals(Lengths.ofMillimetres(150f), card.paper.width, 0f)
    }

    @Test
    fun aPatternOfANewerVersionDoesNotCostTheOtherSettings() {
        val read = json.decodeFromString<AppSettings>("""{"displayName":"Kim","paper":{"pattern":"HEXAGONS","distances":{"HEXAGONS":12.0,"LINED":20.0}}}""")
        assertEquals("Kim", read.displayName)
        assertEquals(PaperPattern.LINED, read.paper.pattern)
        assertEquals(20f, read.paper.distance(PaperPattern.LINED), 0f)
    }

    @Test
    fun everyPatternKeepsItsDistanceAndEverySideItsTone() {
        val narrow = PaperStandards().run { with(spec(PaperPattern.LINED).copy(spacing = seven, paperColor = PaperColors.IVORY)) }
        val squares = narrow.run { with(spec(PaperPattern.SQUARED)) }
        assertEquals(PaperTemplate.GRID_MARGIN, squares.spec { false }.template)
        assertEquals(PaperPattern.SQUARED.distance, squares.spec { false }.spacing, 0f)
        assertEquals(seven, squares.spec(PaperPattern.LINED).spacing, 0f)

        val dark = squares.run { with(spec(pattern, dark = true)) }
        assertEquals(PaperColors.SLATE, dark.spec { false }.paperColor)
        assertEquals(PaperColors.IVORY, dark.tone(dark = false))
        assertEquals(squares, dark.run { with(spec(pattern, dark = false)) })

        // A pattern without a margin says nothing about the margin, one without a distance nothing about distances.
        assertEquals(true, narrow.run { with(spec(PaperPattern.DOTTED)) }.margin)
        assertEquals(narrow.distances, narrow.run { with(spec(PaperPattern.BLANK)) }.distances)
        // Back at its own distance a pattern has nothing noted.
        assertEquals(emptyMap<String, Float>(), narrow.withDistance(PaperPattern.LINED, PaperPattern.LINED.distance).distances)
    }

    @Test
    fun whatTheStandardsGiveChangesNothingInThem() {
        val some = PaperStandards(
            pattern = PaperPattern.SQUARED, margin = false, distances = mapOf(PaperPattern.SQUARED.name to seven), dark = true,
            width = PaperSize.A5.height, height = PaperSize.A5.width, boardPattern = PaperPattern.BLANK, boardDark = false,
        )
        for (standards in listOf(PaperStandards(), some, some.copy(boardPattern = null, boardDark = null))) {
            assertEquals(standards, standards.with(standards.spec { false }))
            assertEquals(standards, standards.with(standards.board()))
            // Read from a page: rounded a little.
            assertEquals(standards, standards.with(standards.spec { false }.let { it.copy(width = it.width + 0.001f, spacing = it.spacing - 0.001f) }))
            assertNotEquals(standards, standards.with(standards.spec { false }.let { it.copy(width = it.width + 20f) }))
        }
    }

    @Test
    fun aWhiteboardHasNoEdgesAndDoesNotChangeNotebooks() {
        val standards = PaperStandards()
        assertEquals(PageSpec(0f, 0f, PaperTemplate.DOTTED, PaperColors.WHITE), standards.board())
        assertEquals(PaperTemplate.GRID, standards.copy(pattern = PaperPattern.SQUARED).board().template)

        val dark = standards.with(standards.board(PaperPattern.SQUARED, dark = true).copy(spacing = seven))
        assertEquals(PageSpec(0f, 0f, PaperTemplate.GRID, PaperColors.SLATE, seven), dark.board())
        assertEquals(standards.spec { false }, dark.spec { false })
        assertEquals(seven, dark.spec(PaperPattern.SQUARED).spacing, 0f)
        // And notebooks do not change what was chosen for whiteboards.
        assertEquals(dark.board(), dark.with(dark.spec(PaperPattern.CORNELL).copy(paperColor = PaperColors.IVORY)).board())
    }

    @Test
    fun anOwnPaperIsTheStandardWhileItIsThere() {
        val standards = PaperStandards().with(own.spec())
        assertEquals(own.spec(), standards.spec { it == "ab12" })
        assertEquals(PaperStandards().spec(PaperPattern.LINED), standards.spec { false })
        assertNull(standards.with(standards.spec(PaperPattern.LINED)).own)
        assertEquals(PaperStandards().board(), standards.board())
        assertEquals(standards, json.decodeFromString<PaperStandards>(json.encodeToString(standards)))
    }
}
