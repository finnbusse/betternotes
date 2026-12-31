package de.finnbusse.betternotes.feature.welcome

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.core.data.IntegrityEvent
import de.finnbusse.betternotes.core.data.db.DocumentEntity
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.AccentColor
import de.finnbusse.betternotes.core.model.AppSettings
import de.finnbusse.betternotes.core.model.PaperPattern
import de.finnbusse.betternotes.core.model.PaperSize
import de.finnbusse.betternotes.core.model.PaperStandards
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.core.ui.theme.BnPalette
import de.finnbusse.betternotes.feature.editor.canvas.resetSettings
import de.finnbusse.betternotes.feature.welcome.setup.coverColors
import de.finnbusse.betternotes.testing.RealInk
import de.finnbusse.betternotes.testing.testContainer
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** What is there once the welcome is over. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "de")
class WelcomeFinishTest {
    private lateinit var app: AppContainer
    private lateinit var finish: WelcomeFinish

    @Before
    fun setUp() {
        app = testContainer()
        resetSettings(app, stylusSeen = false)
        finish = WelcomeFinish(app)
    }

    /** "V" and a dot, about where one signs. */
    private val signature = listOf(
        SignedLine(FloatArray(40 * 4) { i -> (i / 4).let { n -> when (i % 4) { 0 -> 200f + n * 3f; 1 -> 400f + (if (n < 20) n else 40 - n) * 4f; 2 -> .6f; else -> n * 8f } } }),
        SignedLine(floatArrayOf(340f, 380f, .5f, 0f, 340.4f, 380.2f, .5f, 9f)),
    )

    private fun answers(signed: List<SignedLine> = signature, usesPen: Boolean? = true, thickness: Float = .5f, notebooks: List<FirstNotebook> = emptyList(), name: String = "") =
        WelcomeAnswers("first", signed, usesPen, thickness, notebooks, name)

    private fun library(): List<DocumentEntity> = runBlocking { app.library.observeDocuments().first() }

    /** The strokes on the first page of [docId], read from its file, and where they lie. */
    private fun ink(docId: String): Pair<Int, FloatArray> = runBlocking {
        val page = app.pages.getFirstPage(docId)!!
        assertFalse("the page was closed", app.pageStore.isOpen(page.id))
        app.pageStore.withPage(docId, page.id) { open ->
            val all = FloatArray(4)
            NativeEngine.pageContentBounds(open.handle, all)
            NativeEngine.pageElementCount(open.handle, NativeEngine.KIND_STROKE) to all
        }
    }

    @Test
    fun whatWasChosenLiesInTheLibraryAsItWasChosen() = runBlocking {
        app.settings.update { it.withPaper(PaperStandards(pattern = PaperPattern.DOTTED, width = PaperSize.A5.width, height = PaperSize.A5.height)).copy(accent = AccentColor.FOREST) }
        val chosen = listOf(FirstNotebook("m", Subject.MATHS), FirstNotebook("b", Subject.BIOLOGY), FirstNotebook("o", null, "Chor "))
        finish.write(answers(notebooks = chosen))

        val library = library()
        assertEquals(listOf("Mein erstes Heft", "Mathe", "Bio", "Chor"), library.map { it.title })
        assertEquals("the first has the colour of the accent, the others the one they had", listOf(3) + coverColors(chosen), library.map { it.coverColor })
        assertEquals(listOf(PaperTemplate.DOTTED, PaperTemplate.GRID_MARGIN, PaperTemplate.DOTTED, PaperTemplate.DOTTED), library.map { app.pages.getFirstPage(it.id)!!.template })
        assertTrue("the size one has set", library.all { app.pages.getFirstPage(it.id)!!.width == PaperSize.A5.width })
    }

    @Test
    fun theFirstNotebookIsTheOneOfTheWelcome() = runBlocking {
        for (dark in listOf(false, true)) {
            val id = "first $dark"
            app.settings.update { it.withPaper(PaperStandards(dark = dark)).copy(accent = AccentColor.INK) }
            finish.write(WelcomeAnswers(id, signature, true, .5f, emptyList(), "Finn"))
            val doc = app.library.getDocument(id)!!
            assertEquals("what stands on its label", "Finn", doc.title)
            val cover = BnPalette.tone(doc.coverColor, dark = false).accent
            assertTrue("blue as in the welcome: $cover", cover.blue > cover.red + .2f && cover.blue > cover.green + .1f)
            val page = app.pages.getFirstPage(id)!!
            app.pageStore.withPage(id, page.id) { open ->
                val stroke = NativeEngine.elementHit(open.handle, 200f, 400f, 2f, NativeEngine.KIND_STROKE)
                assertTrue("the signature is where it was written", stroke != 0L)
                NativeEngine.selectIds(open.handle, longArrayOf(stroke), FloatArray(4))
                val ink = Color(NativeEngine.selectionStrokeStyle(open.handle, FloatArray(4)))
                NativeEngine.selectionClear(open.handle, FloatArray(4))
                assertTrue("written in the same blue: $ink", ink.blue > ink.red + .15f)
                assertEquals("light on dark paper", dark, ink.luminance() > .4f)
                val texts = NativeEngine.elementsJson(open.handle, NativeEngine.KIND_TEXT)
                assertTrue("what was printed over it: $texts", "Dieses Heft gehört" in texts)
                assertTrue("the line under it", NativeEngine.elementHit(open.handle, 480f, 357f, 2f, NativeEngine.KIND_STROKE) != 0L)
            }
        }
    }

    @Test
    fun theSignatureIsInkWhereItWasWritten() {
        runBlocking { finish.write(answers()) }
        val (strokes, at) = ink("first")
        assertEquals("two lines, and the printed one", 3, strokes)
        assertEquals(96f, at[0], 3f)
        assertEquals(499f, at[2], 3f)
        assertEquals(480f, at[3], 3f)
    }

    @Test
    fun aSmallerPageHasAllOfTheSignature() {
        runBlocking {
            app.settings.update { it.withPaper(PaperStandards(width = PaperSize.A5.height, height = PaperSize.A5.width)) }
            finish.write(answers())
        }
        val (strokes, at) = ink("first")
        assertEquals(3, strokes)
        assertTrue("in the middle as before: ${at.toList()}", at[0] > 0 && at[2] < PaperSize.A5.height && at[3] < PaperSize.A5.width)
    }

    @Test
    fun theSignatureIsSeenAsAWhole() {
        for (high in listOf(270f, 338f, 372f, 952f)) for ((top, bottom) in listOf(320f to 372f, 230f to 400f, 190f to 480f, 100f to 700f)) {
            val (middle, zoom) = lookAt(top, bottom, high)
            val half = high / zoom / 2
            assertTrue("$top to $bottom in $high: from ${middle - half}", middle - half <= top - 10f)
            assertTrue("$top to $bottom in $high: to ${middle + half}", middle + half >= bottom + 40f)
            if (bottom - top < 100f) assertEquals("as large as the window is wide", 1f, zoom)
        }
    }

    @Test
    fun doneTwiceItMakesNothingTwice() = runBlocking {
        val chosen = listOf(FirstNotebook("m", Subject.MATHS), FirstNotebook("b", Subject.BIOLOGY))
        finish.write(answers(notebooks = chosen))
        app.library.renameDocument("b", "Biologie")
        app.library.trashDocuments(listOf("m"))
        app.library.setViewState("first", 0, null)
        // another process, after the first one ended before everything was noted
        WelcomeFinish(app).write(answers(notebooks = chosen))

        assertEquals(setOf("Mein erstes Heft", "Biologie"), library().map { it.title }.toSet())
        assertEquals(listOf("Mathe"), app.library.observeTrash().first().map { it.title })
        assertEquals(3, ink("first").first)
        assertNull("one has looked elsewhere since", app.library.getDocument("first")!!.viewState)
    }

    @Test
    fun brokenOffInTheMiddleItIsMadeWhole() = runBlocking {
        finish.write(answers(signed = emptyList()))
        app.settings.update { it.copy(onboardingDone = false) }
        finish.write(answers(notebooks = listOf(FirstNotebook("m", Subject.MATHS))))
        assertEquals(listOf("Mein erstes Heft", "Mathe"), library().map { it.title })
        assertEquals(3, ink("first").first)
        assertTrue(app.settings.loaded().onboardingDone)
    }

    @Test
    fun whatCouldNotBeMadeTheNextStartMakes() = runBlocking {
        fullStorage(true)
        finish.write(answers(notebooks = listOf(FirstNotebook("m", Subject.MATHS), FirstNotebook("o", null, "Chor"))))
        assertEquals(emptyList<String>(), library().map { it.title })
        assertEquals("it is said", listOf(IntegrityEvent.NotebooksNotMade), app.integrity.pending.value)
        assertTrue("nobody is asked everything once more", app.settings.loaded().onboardingDone)

        fullStorage(false)
        WelcomeFinish(app).goOn()
        assertEquals(listOf("Mein erstes Heft", "Mathe", "Chor"), library().map { it.title })
        assertEquals("both lines, and the one they stand on", 3, ink("first").first)

        app.library.deleteDocumentsPermanently(listOf("m"))
        WelcomeFinish(app).goOn()
        assertEquals("done once and for all", listOf("Mein erstes Heft", "Chor"), library().map { it.title })
    }

    /** The file of the settings is another one: it often still has room. */
    private fun fullStorage(isFull: Boolean) = app.db.openHelper.writableDatabase.execSQL(
        if (isFull) "CREATE TRIGGER full BEFORE INSERT ON documents BEGIN SELECT RAISE(FAIL, 'full'); END" else "DROP TRIGGER full",
    )

    @Test
    fun theNotebookOfATourThatWasCutOffDoesNotStay() = runBlocking {
        val trial = finish.trialNotebook()
        app.tour.begin(trial, isAgain = true)
        finish.tidy()
        assertEquals("the tour is still going on", listOf(trial), library().map { it.id })
        app.tour.end()
        finish.tidy()
        assertEquals(emptyList<String>(), library().map { it.id })
        assertEquals(listOf(trial), app.library.observeTrash().first().map { it.id })
    }

    @Test
    fun theEditorNeedNotExplainWhatWasSeen() = runBlocking {
        finish.write(answers(usesPen = true))
        app.settings.loaded().run {
            assertTrue(stylusSeen && onboardingDone)
            assertFalse("the tour says that, or the editor", scratchExplained)
            assertFalse("a finger turns the pages beside a pen", fingersDraw)
        }
        app.settings.update { AppSettings() }
        finish.write(answers(usesPen = false))
        app.settings.loaded().run {
            assertTrue(fingersDraw && onboardingDone)
            assertFalse(stylusSeen || scratchExplained)
            assertFalse("once a pen comes, the finger turns the pages", copy(stylusSeen = true).fingersDraw)
        }
        app.settings.update { AppSettings() }
        finish.write(answers(signed = emptyList(), usesPen = null))
        assertEquals("nothing was said about it", AppSettings(onboardingDone = true), app.settings.loaded())
    }

    @Test
    fun aNotebookToTryThingsOutInIsTakenAgainWhenItIsEmpty() = runBlocking {
        val before = app.settings.loaded()
        val one = finish.trialNotebook()
        assertEquals("Ausprobieren", library().single().title)
        assertEquals(one, finish.trialNotebook())

        RealInk.fill(app, one, app.pages.getFirstPage(one)!!.id)
        val other = finish.trialNotebook()
        assertNotEquals(one, other)
        assertEquals(listOf(other), library().map { it.id })
        assertEquals("nothing is lost", listOf(one), app.library.observeTrash().first().map { it.id })
        assertEquals(before, app.settings.loaded())
    }
}
