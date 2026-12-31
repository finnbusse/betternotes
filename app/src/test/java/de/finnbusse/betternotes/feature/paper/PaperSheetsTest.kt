package de.finnbusse.betternotes.feature.paper

import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.core.model.Lengths
import de.finnbusse.betternotes.core.model.PageSpec
import de.finnbusse.betternotes.core.model.PaperColors
import de.finnbusse.betternotes.core.model.PaperPattern
import de.finnbusse.betternotes.core.model.PaperSize
import de.finnbusse.betternotes.core.model.PaperStandards
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.core.data.paper
import de.finnbusse.betternotes.core.model.pattern
import de.finnbusse.betternotes.feature.editor.render.PaperLimits
import de.finnbusse.betternotes.testing.testContainer
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import java.util.Locale

/** What a stranger does with the paper of a new notebook or whiteboard, on the way as he goes it. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = PHONE)
class PaperSheetsTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val app = testContainer()
    private val stage by lazy { PaperStage(compose, app) }
    private val standards get() = app.settings.settings.value.paper

    @Before
    fun fresh() = runBlocking { app.settings.update { it.withPaper(PaperStandards()) } }

    private fun newNotebook() {
        stage.library()
        stage.new("Neues Heft", "Heft")
    }

    private fun create(): PageSpec {
        stage.tap("Erstellen")
        return runBlocking { app.pages.getPages(stage.opened.single()).single().paper() }
    }


    @Test
    fun untouchedItIsTheUsualPaper() {
        newNotebook()
        assertTrue(stage.chosen("Liniert"))
        assertEquals(standards.chosen(), create())
    }

    @Test
    fun squaredAndDarkWithTwoTaps() {
        newNotebook()
        stage.tap("Kariert")
        stage.tap("Dunkel")
        val paper = create()
        assertEquals(PaperTemplate.GRID_MARGIN, paper.template)
        assertEquals(PaperColors.SLATE, paper.paperColor)
    }

    @Test
    fun squaresOfSevenAndAHalfWithoutMarginOnSandAndLying() {
        newNotebook()
        stage.tap("Kariert")
        stage.tap("Papier anpassen")
        stage.tap("Rand")
        stage.tap(compose.activity.getString(R.string.paper_own_size))
        stage.field("Kästchengröße in Millimetern").performTextReplacement("0,75 cm")
        stage.settle()
        stage.tap("Sand")
        stage.tap("A5")
        stage.tap("Querformat")
        stage.tap("Zurück")
        assertTrue("what is otherwise is said", stage.shown("Ohne Rand, 7,5\u00A0mm, A5\u00A0quer"))
        val paper = create()
        assertEquals(PaperTemplate.GRID, paper.template)
        assertEquals(7.5f, Lengths.toMillimetres(paper.spacing), 0.001f)
        assertEquals(PaperColors.SAND, paper.paperColor)
        assertEquals(PaperSize.A5.height to PaperSize.A5.width, paper.width to paper.height)
        assertEquals("the standards stay", PaperStandards(), standards)
    }

    @Test
    fun aPaperBehindAdjustStandsOnTheLastTile() {
        newNotebook()
        stage.tap("Papier anpassen")
        stage.tap("Cornell")
        stage.tap("Zurück")
        assertTrue(stage.chosen("Cornell, Papier anpassen"))
        stage.tap("Punktiert")
        assertTrue(stage.shown("Papier anpassen"))
        assertFalse(stage.shown("Cornell, Papier anpassen"))
        assertEquals(PaperTemplate.DOTTED, create().template)
    }

    @Test
    fun whatIsSetCanBecomeTheStandard() {
        newNotebook()
        stage.tap("Papier anpassen")
        assertFalse("nothing to save", stage.shown("Als Standard merken"))
        stage.tap("Eigener")
        stage.field("Linienabstand in Millimetern").performTextReplacement("15")
        stage.settle()
        stage.tap("Als Standard merken")
        assertFalse("it is", stage.shown("Als Standard merken"))
        assertEquals(15f, Lengths.toMillimetres(standards.distance(PaperPattern.LINED)), 0.001f)
    }

    /** What is no length on this sheet is said, and nothing of the way to it is left behind: the one from before is back. */
    @Test
    fun aDistanceThatDoesNotFit() {
        newNotebook()
        stage.tap("Papier anpassen")
        stage.tap("Eigener")
        stage.field("Linienabstand in Millimetern").performTextReplacement("8")
        stage.settle()
        assertTrue("it counts at once", stage.shown("mit Rand, 8\u00A0mm, A4"))
        stage.field("Linienabstand in Millimetern").performTextReplacement("80")
        stage.settle()
        assertTrue("the picture has the one from before", stage.shown("mit Rand, 9\u00A0mm, A4"))
        val most = PaperLimits.distance(PaperStandards().chosen())!!.endInclusive
        assertTrue(stage.shown(compose.activity.getString(R.string.paper_at_most, Lengths.millimetres(most, Locale.GERMANY))))
        stage.tap("Zurück")
        assertEquals(9f, Lengths.toMillimetres(create().spacing), 0.01f)
    }

    /** "2" and "29" are no sides of a sheet, and 2970 mm neither: only what is one is taken. */
    @Test
    fun aSideThatDoesNotFit() {
        newNotebook()
        stage.tap("Papier anpassen")
        stage.tap("Eigenes")
        for (typed in listOf("2", "29", "297", "2970")) stage.field("Breite in Millimetern").performTextReplacement(typed)
        stage.settle()
        assertTrue(stage.shown("mit Rand, 9\u00A0mm, A4"))
        stage.field("Breite in Millimetern").performTextReplacement("200")
        stage.settle()
        stage.tap("Fertig")
        assertEquals(200f, Lengths.toMillimetres(create().width), 0.001f)
    }

    /** Adjusting ends where its result is seen, with all that was set above. */
    @Test
    fun doneLeadsBackToTheNotebook() {
        newNotebook()
        stage.tap("Papier anpassen")
        stage.tap("Kariert")
        stage.tap("Fertig")
        assertTrue(stage.shown("Erstellen"))
        assertTrue(stage.chosen("Kariert"))
        assertFalse(stage.shown("Muster"))
    }

    /** Back goes one level at a time, and what was typed above is still there. */
    @Test
    fun backGoesOneLevel() {
        newNotebook()
        stage.tap("Papier anpassen")
        stage.tap("Eigene Farbe")
        assertFalse(stage.shown("Muster"))
        back()
        assertTrue(stage.shown("Muster"))
        back()
        assertTrue(stage.shown("Erstellen"))
        back()
        assertFalse(stage.shown("Erstellen"))
    }

    @Test
    fun aWhiteboardHasItsGround() {
        stage.library()
        stage.new("Neues Whiteboard", "Whiteboard")
        assertFalse(stage.shown("Liniert"))
        stage.tap("Kariert")
        stage.tap("Papier anpassen")
        assertFalse(stage.shown("Rand"))
        assertFalse(stage.shown("Format"))
        stage.tap("7\u00A0mm")
        stage.tap("Zurück")
        val ground = create()
        assertEquals(PaperPattern.SQUARED, ground.template.pattern)
        assertEquals(7f, Lengths.toMillimetres(ground.spacing), 0.01f)
        assertEquals(0f, ground.width, 0f)
    }

    @Test
    fun anOwnPaper() {
        app.withPapers(PapersInMemory(PapersInMemory.letter()))
        newNotebook()
        stage.tap("Papier anpassen")
        stage.tap("Briefpapier")
        assertFalse("the PDF has its colour and its size", stage.shown("Papierfarbe") || stage.shown("Format"))
        stage.tap("Seite 2")
        assertTrue(stage.shown("A4, Seite 2 von 2"))
        stage.tap("Mehr")
        stage.tap("Entfernen")
        assertTrue(stage.shown("„Briefpapier“ entfernt"))
        assertTrue(stage.chosen("Liniert"))
        stage.tap("Rückgängig")
        assertTrue(stage.shown("A4, Seite 2 von 2"))
        stage.tap("Zurück")
        assertTrue(stage.shown("Briefpapier, Papier anpassen"))
        assertFalse(stage.shown("Dunkel"))
    }

    /** The way to a PDF stands with the patterns of a notebook; the ground of a whiteboard has no edges it could fill. */
    @Test
    fun aPdfIsPaperForNotebooksOnly() {
        newNotebook()
        stage.tap("Papier anpassen")
        assertTrue(stage.shown("PDF als Papier"))
        back()
        back()
        back()
        stage.new("Neues Whiteboard", "Whiteboard")
        stage.tap("Papier anpassen")
        assertTrue(stage.shown("Punktabstand"))
        assertFalse(stage.shown("PDF als Papier"))
    }

    /** The back of the system, as a tap on the arrow: one level, and from the first one out of the sheet. */
    private fun back() {
        val sheet = ShadowDialog.getLatestDialog()
        compose.runOnUiThread { for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) sheet.dispatchKeyEvent(KeyEvent(action, KeyEvent.KEYCODE_BACK)) }
        stage.settle()
    }
}
