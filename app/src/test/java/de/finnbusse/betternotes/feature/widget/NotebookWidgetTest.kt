package de.finnbusse.betternotes.feature.widget

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.BitmapDrawable
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import androidx.core.view.drawToBitmap
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.MainActivity
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.appContainer
import de.finnbusse.betternotes.core.model.AccentColor
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.core.model.PageSpec
import de.finnbusse.betternotes.core.model.PaperColors
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.feature.editor.canvas.resetSettings
import de.finnbusse.betternotes.feature.editor.canvas.warmUpNativeGraphics
import de.finnbusse.betternotes.feature.library.components.NEUTRAL_COLOR
import java.io.File
import kotlin.math.abs
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "de-w412dp-h915dp-port-xhdpi")
class NotebookWidgetTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private lateinit var app: AppContainer
    private lateinit var library: WidgetTestLibrary
    private lateinit var launcher: Launcher

    @Before
    fun setUp() {
        warmUpNativeGraphics()
        app = context.appContainer
        resetSettings(app)
        library = WidgetTestLibrary(app)
        launcher = Launcher(context)
    }

    private val large = WidgetSize(176, 196)

    private fun placed(docId: String, vararg sizes: WidgetSize = arrayOf(large)): Int = runBlocking {
        val id = launcher.place(WidgetKind.NOTEBOOK, *sizes)
        app.widgets.choose(id, WidgetSource.Notebook(docId))
        id
    }

    private fun appLeft() = runBlocking { app.widgets.onAppLeft() }

    private fun view(id: Int, size: WidgetSize = large): View = launcher.draw(id, size)

    /** What [tap] asks the system to start. */
    private fun started(tap: View): Intent {
        val application = shadowOf(context as android.app.Application)
        application.clearNextStartedActivities()
        assertTrue(tap.performClick())
        return application.nextStartedActivity
    }

    @Test
    fun showsThePageTheUserWasOnLast() {
        val id = placed(library.add("Physik", 5, pages = 18, last = 11, cover = 4))
        assertEquals(listOf("Physik", "Seite 12 von 18"), view(id).texts())
        assertEquals("Physik, Seite 12 von 18", view(id).findViewById<View>(android.R.id.background).contentDescription)
        assertEquals("Neue Seite in Physik", view(id).findViewById<View>(R.id.widget_plus).contentDescription)
    }

    @Test
    fun aLastPageThatIsGoneLeadsToTheEnd() {
        val docId = library.add("Physik", 5, pages = 3, last = 2)
        val pages = runBlocking { app.pages.getPages(docId) }
        runBlocking { app.pages.deletePages(docId, listOf(pages[2].id)) }
        val id = placed(docId)
        assertEquals(listOf("Physik", "Seite 2 von 2"), view(id).texts())
    }

    @Test
    fun aWhiteboardHasNoPagesToAdd() {
        val view = view(placed(library.add("Ideen", 5, DocumentType.WHITEBOARD)))
        assertEquals(listOf("Ideen", "Whiteboard"), view.texts())
        assertFalse(view.shown().any { it.id == R.id.widget_plus || it.id == R.id.widget_spine })
    }

    @Test
    fun tapsOpenExactlyTheNotebookOfTheirWidget() {
        val physics = library.add("Physik", 5)
        val maths = library.add("Mathe", 6)
        val first = placed(physics)
        val second = placed(maths)
        for ((id, docId) in listOf(first to physics, second to maths, first to physics)) {
            val open = started(view(id).findViewById(android.R.id.background))
            assertEquals(MainActivity::class.java.name, open.component?.className)
            assertEquals(MainActivity.ACTION_OPEN, open.action)
            assertEquals(docId, open.getStringExtra(MainActivity.EXTRA_DOC_ID))
            val page = started(view(id).findViewById(R.id.widget_plus))
            assertEquals(MainActivity.ACTION_NEW_PAGE, page.action)
            assertEquals(docId, page.getStringExtra(MainActivity.EXTRA_DOC_ID))
        }
        assertNotEquals(WidgetIntents.open(context, first, physics), WidgetIntents.open(context, second, maths))
        assertNotEquals(WidgetIntents.open(context, first, physics), WidgetIntents.open(context, second, physics))
        assertNotEquals(WidgetIntents.open(context, first, physics), WidgetIntents.newPage(context, first, physics))
    }

    @Test
    fun nothingIsSentWhenNothingChanged() {
        val docId = library.add("Physik", 5, pages = 3)
        val id = placed(docId)
        val sent = launcher.sent(id)
        assertNotNull(sent)
        appLeft()
        assertSame(sent, launcher.sent(id))
        // Opening and pinning it does not change what is seen either.
        runBlocking { app.library.setFavorite(docId, true) }
        runBlocking { app.library.openTab(docId) }
        appLeft()
        assertSame(sent, launcher.sent(id))

        runBlocking { app.library.renameDocument(docId, "Physik II") }
        appLeft()
        assertNotSame(sent, launcher.sent(id))
        assertEquals("Physik II", view(id).texts().first())
    }

    @Test
    fun writingOnThePageAndTurningItIsSeen() {
        val docId = library.add("Physik", 5, pages = 3, template = PaperTemplate.BLANK)
        val id = placed(docId)
        assertEquals(0, inkOn(id))
        library.write(docId, page = 0, WidgetTestLibrary::freeFall)
        appLeft()
        assertTrue(inkOn(id) > 200)

        val before = launcher.sent(id)
        runBlocking { app.library.updateDocument(app.library.getDocument(docId)!!.copy(lastPageIndex = 1)) }
        appLeft()
        assertNotSame(before, launcher.sent(id))
        assertEquals("Seite 2 von 3", view(id).texts()[1])
        assertEquals(0, inkOn(id))
    }

    private fun inkOn(id: Int): Int {
        val page = view(id).findViewById<ImageView>(R.id.widget_page)
        val bitmap = page.drawToBitmap()
        return (0 until bitmap.height step 2).sumOf { y -> (0 until bitmap.width step 2).count { x -> bitmap.getPixel(x, y) and 0xFF < 0xB0 || (bitmap.getPixel(x, y) shr 16) and 0xFF < 0xB0 } }
    }

    @Test
    fun trashedAndDeletedNotebooksSaySoAndLetTheUserChooseAnother() {
        val docId = library.add("Physik", 5)
        val id = placed(docId)
        runBlocking { app.library.trashDocuments(listOf(docId)) }
        appLeft()
        assertEquals(listOf("Im Papierkorb", "Anderes Heft aussuchen"), view(id).texts())
        val choose = started(view(id).findViewById(android.R.id.background))
        assertEquals(WidgetChooserActivity::class.java.name, choose.component?.className)
        assertEquals(id, choose.getIntExtra(android.appwidget.AppWidgetManager.EXTRA_APPWIDGET_ID, 0))

        runBlocking { app.library.restoreDocuments(listOf(docId)) }
        appLeft()
        assertEquals("Physik", view(id).texts().first())

        runBlocking { app.library.trashDocuments(listOf(docId)) }
        runBlocking { app.library.deleteDocumentsPermanently(listOf(docId)) }
        appLeft()
        assertEquals(listOf("Heft gelöscht", "Anderes Heft aussuchen"), view(id).texts())
    }

    @Test
    fun withoutWidgetsNothingIsDoneAtAll() {
        library.add("Physik", 5)
        fun appLeft() = runBlocking {
            app.widgets.onAppLeft()
            app.widgets.lookAgain()
        }
        // The pictures in the launcher's list have been looked at today ([WidgetGalleryTest]).
        appLeft()
        val file = File(context.noBackupFilesDir, "widgets.json")
        val before = file.readText()
        assertTrue(file.delete())
        library.add("Mathe", 1)
        File(context.cacheDir, "thumbs").deleteRecursively()
        appLeft()
        assertFalse("nothing is written, $before", file.exists())
        assertTrue(File(context.cacheDir, "thumbs").walk().none { it.isFile })
    }

    @Test
    fun widgetsComeAndGoWithTheirIds() {
        val physics = library.add("Physik", 5)
        val maths = library.add("Mathe", 6)
        val ids = intArrayOf(placed(physics), placed(maths))
        val provider = NotebookWidget()
        // Restored on another home screen: 1 is 12 now, and 2 is 11.
        provider.onRestored(context, ids, intArrayOf(12, 11))
        assertEquals(WidgetSource.Notebook(physics), app.widgets.sourceOf(12, WidgetKind.NOTEBOOK))
        assertEquals(WidgetSource.Notebook(maths), app.widgets.sourceOf(11, WidgetKind.NOTEBOOK))
        assertNull(app.widgets.sourceOf(ids[0], WidgetKind.NOTEBOOK))
        provider.onDeleted(context, intArrayOf(12))
        assertNull(app.widgets.sourceOf(12, WidgetKind.NOTEBOOK))
        assertEquals(WidgetSource.Notebook(maths), app.widgets.sourceOf(11, WidgetKind.NOTEBOOK))
    }

    @Test
    fun everySizeHasALayoutInWhichNothingIsCut() {
        val docs = listOf(
            library.add("Physik", 5, pages = 24, last = 11),
            library.add("Erdkunde: Plattentektonik und Vulkane", 6, pages = 140, last = 120, paper = PaperColors.INK),
            library.add("Ideen", 7, DocumentType.WHITEBOARD),
        )
        val sizes = listOf(
            WidgetSize(40, 40), WidgetSize(57, 102), WidgetSize(80, 90), WidgetSize(72, 72), WidgetSize(110, 110), WidgetSize(127, 51), WidgetSize(176, 90),
            WidgetSize(269, 56), WidgetSize(372, 90), WidgetSize(80, 196), WidgetSize(130, 130), WidgetSize(150, 140), WidgetSize(176, 196), WidgetSize(274, 300),
            WidgetSize(372, 412), WidgetSize(600, 200), WidgetSize(900, 120), WidgetSize(1000, 700),
        )
        for (docId in docs) for (size in sizes) {
            val view = Launcher.draw(context, runBlocking { app.widgets.preview(WidgetKind.NOTEBOOK, WidgetSource.Notebook(docId), size) }!!, size)
            checkLayout("$size", view, context)
        }
    }

    /** A long title is read whole before the page is named; for TalkBack nothing is left out. */
    @Test
    fun aLongTitleHasTwoLines() {
        val long = placed(library.add("Physik: Mechanik", 5, pages = 24, last = 11))
        val short = placed(library.add("Physik", 5, pages = 24, last = 11))
        fun title(id: Int) = view(id).findViewById<TextView>(R.id.widget_title)
        assertEquals(2, title(long).lineCount)
        assertEquals("nothing is cut", 0, title(long).layout.let { it.getEllipsisCount(it.lineCount - 1) })
        assertEquals(listOf("Physik: Mechanik"), view(long).texts())
        assertEquals("Physik: Mechanik, Seite 12 von 24", view(long).findViewById<View>(android.R.id.background).contentDescription)
        assertEquals(1, title(short).lineCount)
        assertEquals(listOf("Physik", "Seite 12 von 24"), view(short).texts())
    }

    /** Cells of 57 x 102dp: one of them shows the title, and two in a row have room for the title and for the button. */
    @Test
    fun narrowCellsHaveATitleAndAButtonToo() {
        for (title in listOf("Physik", "Formelsammlung", "Analysis II")) {
            val id = placed(library.add(title, 5, pages = 3, cover = 4), WidgetSize(57, 102), WidgetSize(130, 220))
            assertEquals(listOf(title), view(id, WidgetSize(57, 102)).texts())
            val two = view(id, WidgetSize(130, 220))
            val name = two.findViewById<TextView>(R.id.widget_title)
            assertEquals("$title is not cut", 0, name.layout.getEllipsisCount(name.lineCount - 1))
            assertEquals(if (title == "Formelsammlung") listOf(title) else listOf(title, "Seite 1 von 3"), two.texts())
            assertEquals(MainActivity.ACTION_NEW_PAGE, started(two.findViewById(R.id.widget_plus)).action)
        }
        val board = view(placed(library.add("Ideen", 5, DocumentType.WHITEBOARD), WidgetSize(130, 220)), WidgetSize(130, 220))
        assertFalse(board.shown().any { it.id == R.id.widget_plus })
    }

    /** Every row of [picture] from [top] to [bottom]: how many of its pixels are dark. */
    private fun rows(picture: Bitmap, top: Int, bottom: Int) = (top until bottom).map { y -> (0 until picture.width).count { x -> Color.red(picture.getPixel(x, y)) < 0x90 } }

    private fun picture(docId: String, size: WidgetSize): Bitmap =
        (view(placed(docId, size), size).findViewById<ImageView>(R.id.widget_page).drawable as BitmapDrawable).bitmap

    /** Cut-off lines around the label are what one saw first: the writing ends under it. */
    @Test
    fun theWritingEndsUnderTheLabel() {
        val full = library.add("Physik", 5, template = PaperTemplate.BLANK) { pen -> for (i in 0..200) pen.line(0f, i * 4f, 595f, i * 4f, 0xFF000000.toInt(), 3f) }
        val density = context.resources.displayMetrics.density
        fun px(dp: Int) = (dp * density).toInt()
        val narrow = picture(full, large)
        assertTrue(rows(narrow, 0, px(196 - 38)).max() > narrow.width / 2)
        assertEquals(0, rows(narrow, px(196 - 35), narrow.height).max())
        // On a wide widget only where the label is.
        val wide = picture(full, WidgetSize(372, 300))
        fun dark(from: Int, to: Int) = (px(300 - 35) until wide.height).sumOf { y -> (from until to).count { x -> Color.red(wide.getPixel(x, y)) < 0x90 } }
        assertEquals(0, dark(0, px(130)))
        assertTrue(dark(px(300), wide.width) > 1_000)
    }

    /** Under the label and below its end a page looks as if it were longer: no gap, no line twice. */
    @Test
    fun thePatternGoesOnWhereNothingIsWritten() {
        for (template in listOf(PaperTemplate.GRID, PaperTemplate.DOTTED, PaperTemplate.RULED, PaperTemplate.RULED_MARGIN, PaperTemplate.GRAPH_MM)) {
            fun spec(height: Float) = PageSpec(842f, height, template, PaperColors.WHITE)
            val doc = library.add("Quer $template", 5, spec = spec(595f))
            val period = runBlocking { app.pages.getPages(doc) }.single().spacing * if (template == PaperTemplate.GRAPH_MM) 10 else 1
            val short = picture(doc, WidgetSize(176, 300))
            val long = picture(library.add("Hoch $template", 5, spec = spec(595f + 60 * period)), WidgetSize(176, 300))
            var unlike = 0
            for (y in 0 until short.height) for (x in 0 until short.width) if (abs(Color.red(short.getPixel(x, y)) - Color.red(long.getPixel(x, y))) > 12) unlike++
            assertTrue("$template: $unlike", unlike < short.width * short.height / 400)
        }
    }

    /** A slide is shown over its whole width, and below it goes on in its own colour. */
    @Test
    fun aSlideIsShownWhole() {
        val light = picture(library.addSlides("Folien", 5), large)
        val dark = picture(library.addSlides("Keynote", 6, dark = true), large)
        val red = 0xFFCC4A35.toInt()
        for (slide in listOf(light, dark)) {
            val right = (0 until slide.height).maxOf { y -> (0 until slide.width).lastOrNull { x -> abs(Color.green(slide.getPixel(x, y)) - Color.green(red)) < 12 && Color.red(slide.getPixel(x, y)) > 0xB0 } ?: 0 }
            // The red column ends at 664 of 842.
            assertEquals(664f / 842f, right / slide.width.toFloat(), 0.02f)
        }
        assertEquals(Color.WHITE, light.getPixel(light.width / 2, light.height * 3 / 4))
        assertEquals(0xFF14233F.toInt(), dark.getPixel(dark.width / 2, dark.height * 3 / 4))
        assertEquals(0xFF14233F.toInt(), dark.getPixel(dark.width / 2, dark.height - 1))
    }

    /** One widget goes through everything a notebook widget can be: nothing of what it was may be left. */
    @Test
    fun nothingIsLeftOfWhatAWidgetShowedBefore() {
        val shown = listOf(
            library.add("Physik", 5, pages = 24, last = 11, cover = 4),
            library.add("Mathe", 6, cover = NEUTRAL_COLOR),
            library.add("Erdkunde: Plattentektonik und Vulkane", 6, pages = 140, last = 120, paper = PaperColors.INK),
            library.add("Ideen", 7, DocumentType.WHITEBOARD),
            "gone",
        )
        val accents = listOf(AccentColor.INK, AccentColor.entries.last())
        val sizes = listOf(large, WidgetSize(130, 220), WidgetSize(80, 90), WidgetSize(57, 102), WidgetSize(130, 130), WidgetSize(176, 90), WidgetSize(372, 90), WidgetSize(372, 300))
        for (size in sizes) {
            val looks = accents.flatMap { accent ->
                runBlocking { app.settings.update { it.copy(dynamicColor = false, accent = accent) } }
                shown.map { runBlocking { app.widgets.preview(WidgetKind.NOTEBOOK, WidgetSource.Notebook(it), size) }!! }
            }
            val host = Launcher.Host(context)
            for (before in looks) for (after in looks) {
                host.show(before, size)
                host.show(after, size)
            }
        }
        resetSettings(app)
    }

    @Test
    fun aSizeForEachWayTheDeviceIsHeld() {
        val portrait = WidgetSize(176, 196)
        val landscape = WidgetSize(269, 100)
        val id = placed(library.add("Physik", 5, pages = 24, last = 11), portrait, landscape)
        val sent = launcher.sent(id)
        fun resized(vararg sizes: WidgetSize) {
            launcher.resize(id, *sizes)
            runBlocking { app.widgets.resized(WidgetKind.NOTEBOOK, id) }
        }
        resized(portrait, landscape)
        assertSame(sent, launcher.sent(id))
        assertTrue(view(id, portrait).shown().any { it.id == R.id.widget_label })
        assertFalse(view(id, landscape).shown().any { it.id == R.id.widget_label })
        // Made larger: it gets pictures for that.
        val larger = WidgetSize(372, 300)
        resized(larger, landscape)
        assertNotSame(sent, launcher.sent(id))
        val page = view(id, larger).findViewById<ImageView>(R.id.widget_page)
        assertEquals(page.width, (page.drawable as BitmapDrawable).bitmap.width)
    }

    @Test
    fun abovePagesThatBeginLowerTheirPaperGoesOn() = runBlocking {
        val doc = library.add("Punkte", 1, template = PaperTemplate.DOTTED)
        val page = app.pages.getPages(doc).single()
        val width = 400
        // The strip above the page has rows of dots with bare paper between them, like the page itself.
        val row = page.spacing * width / page.width
        val picture = WidgetPictures(app.thumbnails).page(page, PageArea(width, 400, head = 60))!!
        fun dark(y: Int) = (0 until width).sumOf { 0xFF - (picture.getPixel(it, y) and 0xFF) }
        fun dots(from: Int) = (from until from + 58).maxOf(::dark) to (from until from + 58).minOf(::dark)
        val (most, least) = dots(0)
        val (mostBelow, leastBelow) = dots(60 + (row * 4).toInt())
        assertEquals("nothing runs into stripes", 0, least)
        assertEquals(0, leastBelow)
        assertTrue("$most, $mostBelow", most > mostBelow / 2 && most < mostBelow * 2)
    }
}

/** No line of text is lower than its letters, and nothing reaches out of what holds it. */
internal fun checkLayout(name: String, host: View, context: Context) {
    val density = context.resources.displayMetrics.density
    for (view in host.shown()) {
        val parent = view.parent as? View ?: continue
        if (view.id != R.id.widget_spine) assertTrue("$name: ${view.javaClass.simpleName} ${view.id} is outside", view.left >= 0 && view.top >= 0 && view.right <= parent.width + 1 && view.bottom <= parent.height + 1)
        if (view is TextView && view.text.isNotEmpty()) {
            assertTrue("$name: no height for ${view.text}", view.layout.height <= view.height)
            assertTrue("$name: ${view.text} is only ${view.width / density} dp wide", view.width >= 40 * density || view.layout.getEllipsisCount(0) == 0)
        }
        if (view.isClickable) assertTrue("$name: too small to touch: ${view.width / density} x ${view.height / density}", (view.width >= 47 * density && view.height >= 47 * density) || view.id == android.R.id.background)
    }
}
