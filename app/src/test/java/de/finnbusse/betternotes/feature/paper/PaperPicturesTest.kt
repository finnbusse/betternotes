package de.finnbusse.betternotes.feature.paper

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.core.model.Lengths
import de.finnbusse.betternotes.core.model.PaperPattern
import de.finnbusse.betternotes.core.model.PaperStandards
import de.finnbusse.betternotes.testing.testContainer
import kotlinx.coroutines.runBlocking
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The sheets of a new notebook and a whiteboard with everything that lies behind them, to `build/outputs/roborazzi/papier/`. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = PHONE)
class PaperPicturesTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val app = testContainer()
    private val stage by lazy { PaperStage(compose, app) }

    @Before
    fun fresh() = runBlocking { app.settings.update { it.withPaper(PaperStandards()) } }

    private fun notebook(dark: Boolean = false, blue: Boolean = false) {
        stage.library(dark, blue)
        stage.new("Neues Heft", "Heft")
    }

    private fun walk(name: String) {
        stage.keep("neues-heft-$name")
        stage.tap("Kariert")
        stage.tap("Dunkel")
        stage.keep("neues-heft-kariert-dunkel-$name")
        stage.tap("Papier anpassen")
        stage.keep("anpassen-kariert-dunkel-$name")
        stage.tap("Hell")
        stage.tap("Liniert")
        stage.tap("Eigener")
        stage.keep("anpassen-eigener-abstand-$name")
        stage.field("Linienabstand in Millimetern").performClick()
        stage.field("Linienabstand in Millimetern").performTextReplacement("800")
        stage.keep("anpassen-fehler-$name")
        stage.tap("Noten")
        stage.tap("Eigenes")
        stage.keep("anpassen-noten-format-$name")
        stage.tap("Eigene Farbe")
        stage.keep("eigene-farbe-$name")
        stage.tap("Zurück")
        stage.tap("Zurück")
        stage.keep("neues-heft-noten-$name")
    }

    @Test
    fun phone() {
        notebook(dark = true, blue = true)
        walk("handy")
    }

    @Test
    fun phoneLight() {
        notebook()
        walk("handy-hell")
    }

    @Test
    @Config(qualifiers = LARGE_TABLET)
    fun tablet() {
        notebook(dark = true, blue = true)
        walk("tablet")
    }

    @Test
    @Config(qualifiers = "de-w971dp-h1707dp-port-hdpi")
    fun tabletUpright() {
        notebook()
        walk("tablet-hoch")
    }

    @Test
    @Config(qualifiers = NARROW_PHONE)
    fun narrowPhone() {
        notebook()
        stage.keep("neues-heft-360")
        stage.tap("Papier anpassen")
        stage.keep("anpassen-360")
    }

    @Test
    @Config(qualifiers = NARROW_PHONE, fontScale = 1.5f)
    fun narrowPhoneLargeLetters() {
        notebook(dark = true)
        stage.keep("neues-heft-360-schrift-15")
        stage.tap("Papier anpassen")
        stage.tap("Kariert")
        stage.tap(compose.activity.getString(R.string.paper_own_size))
        stage.field("Kästchengröße in Millimetern").performClick()
        stage.field("Kästchengröße in Millimetern").performTextReplacement("500")
        stage.keep("anpassen-360-schrift-15")
        stage.tap("Eigenes")
        stage.keep("anpassen-format-360-schrift-15")
    }

    @Test
    @Config(qualifiers = WIDE_PHONE)
    fun widePhone() {
        notebook()
        stage.keep("neues-heft-411")
    }

    @Test
    @Config(qualifiers = WIDE_PHONE, fontScale = 1.5f)
    fun widePhoneLargeLetters() {
        notebook()
        stage.keep("neues-heft-411-schrift-15")
        stage.tap("Papier anpassen")
        stage.keep("anpassen-411-schrift-15")
    }

    @Test
    @Config(qualifiers = "de-w832dp-h384dp-land-369dpi")
    fun phoneLyingDown() {
        notebook(dark = true, blue = true)
        stage.keep("neues-heft-liegend")
        stage.tap("Papier anpassen")
        stage.keep("anpassen-liegend")
    }

    @Test
    @Config(qualifiers = "en-w384dp-h832dp-port-369dpi")
    fun english() {
        stage.library()
        stage.new("New notebook", "Notebook")
        stage.keep("neues-heft-englisch")
        stage.tap("Adjust paper")
        stage.keep("anpassen-englisch")
    }

    /** An architect: squares of 7.5 mm, lines of 15 mm, everything on A3 lying. */
    @Test
    fun theirOwnStandards() {
        runBlocking {
            app.settings.update {
                it.withPaper(
                    PaperStandards(PaperPattern.SQUARED, margin = false, width = 1191f, height = 842f)
                        .withDistance(PaperPattern.SQUARED, Lengths.ofMillimetres(7.5f)).withDistance(PaperPattern.LINED, Lengths.ofMillimetres(15f)),
                )
            }
        }
        notebook(dark = true, blue = true)
        stage.keep("neues-heft-architekt")
        stage.tap("Papier anpassen")
        stage.keep("anpassen-architekt")
    }

    @Test
    fun whiteboard() {
        stage.library(dark = true, blue = true)
        stage.new("Neues Whiteboard", "Whiteboard")
        stage.keep("neues-whiteboard-handy")
        stage.tap("Papier anpassen")
        stage.keep("whiteboard-anpassen-handy")
    }

    @Test
    @Config(qualifiers = LARGE_TABLET)
    fun whiteboardOnATablet() {
        stage.library()
        stage.new("Neues Whiteboard", "Whiteboard")
        stage.keep("neues-whiteboard-tablet")
        stage.tap("Papier anpassen")
        stage.keep("whiteboard-anpassen-tablet")
    }

    private fun ownPapers(name: String) {
        app.withPapers(PapersInMemory(PapersInMemory.letter(), PapersInMemory.letter("cd34", "Stundenplan 2026/27", 1)))
        notebook(dark = true, blue = true)
        stage.tap("Papier anpassen")
        stage.tap("Briefpapier")
        stage.keep("eigenes-papier-$name")
        stage.tap("Mehr")
        stage.keep("eigenes-papier-menue-$name")
        stage.tap("Entfernen")
        stage.keep("eigenes-papier-entfernt-$name")
        stage.tap("Rückgängig")
        stage.tap("Zurück")
        stage.keep("neues-heft-briefpapier-$name")
    }

    @Test
    fun ownPapersOnAPhone() = ownPapers("handy")

    /** A round corner stays round, however long the sheet is that it stands on. */
    @Test
    fun ownPapersLyingDown() {
        app.withPapers(PapersInMemory(PapersInMemory.letter("a1", "A4 quer", 1, 842f, 595f), PapersInMemory.letter("a2", "Banner", 1, 1500f, 300f), PapersInMemory.letter("a3", "Streifen", 1, 300f, 1500f)))
        notebook(dark = true, blue = true)
        stage.tap("Papier anpassen")
        stage.tap("Banner")
        stage.keep("eigenes-papier-quer-handy")
        stage.tap("Fertig")
        stage.keep("neues-heft-banner-handy")
    }

    @Test
    @Config(qualifiers = LARGE_TABLET)
    fun ownPapersOnATablet() = ownPapers("tablet")
}
