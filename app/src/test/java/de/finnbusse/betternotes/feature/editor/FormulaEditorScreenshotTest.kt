package de.finnbusse.betternotes.feature.editor

import android.os.Looper
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.captureScreenRoboImage
import de.finnbusse.betternotes.core.data.db.DocumentEntity
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.core.model.PageSpec
import de.finnbusse.betternotes.core.model.PaperColors
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.feature.editor.canvas.CanvasEditorController
import de.finnbusse.betternotes.feature.editor.canvas.resetSettings
import de.finnbusse.betternotes.feature.editor.canvas.warmUpNativeGraphics
import de.finnbusse.betternotes.feature.editor.graph.GraphSession
import de.finnbusse.betternotes.feature.editor.graph.PHONE
import de.finnbusse.betternotes.feature.editor.graph.PHONE_LYING
import de.finnbusse.betternotes.feature.editor.graph.TABLET
import de.finnbusse.betternotes.feature.editor.graph.WINDOW
import de.finnbusse.betternotes.feature.editor.graph.press
import de.finnbusse.betternotes.testing.RealInk
import de.finnbusse.betternotes.testing.testContainer
import java.time.Duration
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Typing a graph in the whole editor, in every window the design has a picture of. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = WINDOW)
internal class FormulaEditorScreenshotTest : WiredEditorBase() {

    // ------------------------------------------------------------------------------- the desk

    /**
     * The notebook [title] in dark or in light is open on the seventh of its pages, which has the
     * writing of `graph/[notes].txt` on it, among the tabs of a pupil in the last year of school.
     */
    private fun desk(
        notes: String, title: String = "Mathe LK", tabs: List<String> = TABS, template: PaperTemplate = PaperTemplate.RULED, dark: Boolean = true,
        panel: Boolean = true, beside: Pair<String, String>? = null,
    ): CanvasEditorController {
        warmUpNativeGraphics()
        app = testContainer()
        resetSettings(app)
        val books = (tabs + listOfNotNull(beside?.first)).associateWith { book(it, if (it == beside?.first) PaperTemplate.RULED else template, if (it == title) PAGES else 1) }
        a = books.getValue(title)
        val pages = runBlocking { app.pages.getPages(a.id) }
        RealInk.fill(app, a.id, pages[SEVENTH].id) { write(it, notes) }
        if (beside != null) {
            b = books.getValue(beside.first)
            RealInk.fill(app, b.id, runBlocking { app.pages.getFirstPage(b.id)!!.id }) { write(it, beside.second) }
        }
        show(if (beside != null) SplitViewState(b.id) else SplitViewState(), dark)
        val c = left().controller
        compose.runOnUiThread { c.scrollToPage(SEVENTH, animate = false) }
        waitUntil(message = "the page") { c.slots[SEVENTH].engine != null }
        c.view(SEVENTH, scale = minOf(1.69f, (c.viewport.width / c.density - 24f) / 595f))
        if (panel) press("Seiten")
        return c
    }

    private fun book(title: String, template: PaperTemplate, pages: Int): DocumentEntity = runBlocking {
        val spec = if (template == PaperTemplate.RULED) PageSpec(595f, 842f, template, PaperColors.WHITE, EIGHT_MM) else PageSpec(595f, 842f, template, PaperColors.WHITE)
        app.library.createDocument(DocumentType.NOTEBOOK, title, spec = spec).also { doc ->
            repeat(pages - 1) { app.pages.addPage(doc.id, spec = spec) }
            app.library.openTab(doc.id)
        }
    }

    private fun write(page: Long, notes: String) = checkNotNull(javaClass.getResource("/graph/$notes.txt")).readText().trim().lines().forEach { row ->
        val v = row.split(' ')
        val xy = v.drop(2).map(String::toFloat)
        val pts = FloatArray(xy.size / 2 * 5)
        for (i in 0 until xy.size / 2) {
            pts[5 * i] = xy[2 * i]
            pts[5 * i + 1] = xy[2 * i + 1]
            pts[5 * i + 2] = 0.5f
            pts[5 * i + 4] = 4f * i
        }
        val s = NativeEngine.strokeBegin(page, NativeEngine.BRUSH_BALLPOINT, v[0].toInt(16) or 0xFF000000.toInt(), v[1].toFloat(), 0f, 0, 1L)
        NativeEngine.strokeAdd(s, pts, pts.size / 5, null, 0)
        NativeEngine.strokeEnd(s, FloatArray(4))
    }

    /** A tap without the ripple of a finger, which would be in the next picture. */
    private fun press(name: String) {
        awaitNode(hasContentDescription(name)).performSemanticsAction(SemanticsActions.OnClick)
        rest()
    }

    /** "Koordinatensystem" from the options of the shapes tool, and [term] is typed. */
    private fun graph(c: CanvasEditorController, term: String): GraphSession {
        shapes(c)
        awaitNode(hasText("Koordinatensystem")).performSemanticsAction(SemanticsActions.OnClick)
        waitUntil(message = "the keyboard") { c.graphs.session != null }
        val session = c.graphs.session!!
        compose.runOnUiThread { session.press(term) }
        rest()
        return session
    }

    /** A finger goes down on the key [name] and stays there a moment. */
    private fun hold(name: String) {
        compose.mainClock.autoAdvance = false
        awaitNode(hasContentDescription(name)).performTouchInput { down(center) }
        repeat(HELD) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
            compose.mainClock.advanceTimeByFrame()
        }
    }

    private fun shot(name: String) = captureScreenRoboImage("build/outputs/roborazzi/editor_graph_$name.png")

    /** All of it has come to rest, the cursor as well: it is seen. */
    private fun picture(name: String) {
        rest()
        compose.mainClock.advanceTimeBy(40_000)
        rest()
        shot(name)
    }

    // --------------------------------------------------------------------------- the pictures

    @Test
    fun aParabolaBesideThePagePanel() {
        val c = desk("ruled_parabola")
        graph(c, "x² − 3")
        picture("01")
    }

    @Test
    fun aLetterHasItsSlider() {
        val c = desk("ruled_factor")
        graph(c, "a x² −")
        hold("3")
        shot("02")
    }

    @Test
    @Config(qualifiers = TABLET)
    fun aTabletInTheLight() {
        val c = desk("notes_head", "Analysis II", listOf("Analysis II"), PaperTemplate.GRID, dark = false, panel = false)
        val s = graph(c, "a x² − 3")
        compose.runOnUiThread { s.openValue('a'); s.press("1 , 5"); s.closeValue() }
        picture("12")
    }

    @Test
    @Config(qualifiers = PHONE)
    fun aPhoneUpright() {
        val c = desk("ruled_letters", tabs = listOf("Mathe LK"), template = PaperTemplate.GRID, panel = false)
        graph(c, "a x² + b")
        picture("14")
    }

    @Test
    @Config(qualifiers = PHONE_LYING)
    fun aPhoneThatLies() {
        val c = desk("ruled_factor", tabs = listOf("Mathe LK"), template = PaperTemplate.GRID, panel = false)
        graph(c, "a x² − 3")
        picture("15")
    }

    @Test
    fun twoNotebooks() {
        val c = desk("ruled_factor", tabs = listOf("Mathe LK"), panel = false, beside = "Physik" to "ruled_throw")
        graph(c, "a x² − 3")
        picture("16")
    }

    private companion object {
        const val PAGES = 24
        const val SEVENTH = 6

        /** In frames: shorter than the time after which a key does something else. */
        const val HELD = 12

        /** Between two lines of the paper, pt. */
        const val EIGHT_MM = 22.68f
        val TABS = listOf("Deutsch", "Englisch", "Geschichte", "Religion", "Physik", "Mathe LK", "Whiteboard", "Kunst", "Notizheft")
    }
}
