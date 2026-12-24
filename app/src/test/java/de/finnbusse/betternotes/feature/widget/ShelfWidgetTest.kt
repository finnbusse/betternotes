package de.finnbusse.betternotes.feature.widget

import android.content.Context
import android.content.Intent
import android.view.View
import android.widget.RemoteViews
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.MainActivity
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.appContainer
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.feature.editor.canvas.resetSettings
import de.finnbusse.betternotes.feature.editor.canvas.warmUpNativeGraphics
import de.finnbusse.betternotes.feature.library.components.NEUTRAL_COLOR
import de.finnbusse.betternotes.testing.Backdrops
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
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
@Config(qualifiers = WidgetPicturesTest.PHONE)
class ShelfWidgetTest {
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

    private val wide = WidgetSize(372, 196)
    private val page = WidgetSize(372, 412)

    /** A widget the launcher has just placed: it draws itself without a question. */
    private fun placed(kind: WidgetKind, size: WidgetSize = page): Int = runBlocking {
        val id = launcher.place(kind, size)
        app.widgets.redraw(kind, intArrayOf(id))
        id
    }

    private fun placed(source: WidgetSource, size: WidgetSize = page): Int = runBlocking {
        val id = launcher.place(WidgetKind.of(source), size)
        app.widgets.choose(id, source)
        id
    }

    private fun appLeft() = runBlocking { app.widgets.onAppLeft() }

    private fun names(id: Int, size: WidgetSize = page): List<String> = launcher.draw(id, size).texts()

    private fun started(tap: View): Intent {
        val application = shadowOf(context as android.app.Application)
        application.clearNextStartedActivities()
        assertTrue(tap.performClick())
        return application.nextStartedActivity
    }

    @Test
    fun openedLastIsAPureListByLastOpening() {
        library.add("Alt", 500)
        library.add("Neu", 5)
        library.add("Mitte", 50, pinned = true)
        library.add("Nie", null)
        val trashed = library.add("Weg", 1)
        runBlocking { app.library.trashDocuments(listOf(trashed)) }
        assertEquals(listOf("Neu", "Mitte", "Alt"), names(placed(WidgetKind.RECENT)))
    }

    @Test
    fun pinnedOnesStandAsInTheApp() {
        library.add("Alt", 500, pinned = true)
        library.add("Neu", 5)
        library.add("Mitte", 50, pinned = true)
        val id = placed(WidgetKind.PINNED)
        assertEquals(listOf("Mitte", "Alt"), names(id))
        runBlocking { app.library.setFavorite(library.id("Neu"), true) }
        appLeft()
        assertEquals(listOf("Neu", "Mitte", "Alt"), names(id))
    }

    @Test
    fun aFolderShowsItsOwnNotebooks() {
        library.folder("Physik")
        library.add("Optik", 5, folder = "Physik")
        library.add("Deutsch", 6)
        val folder = library.folders.getValue("Physik")
        val id = placed(WidgetSource.Folder(folder))
        assertEquals(listOf("Optik"), names(id))

        runBlocking { app.library.trashDocuments(listOf(library.id("Optik"))) }
        appLeft()
        assertEquals(listOf("In Physik ist noch kein Heft."), names(id))
        val open = started(launcher.draw(id, page).findViewById(android.R.id.background))
        assertEquals(MainActivity.ACTION_NOTES, open.action)
        assertEquals(folder, open.getStringExtra(MainActivity.EXTRA_FOLDER_ID))

        runBlocking { app.library.deleteFolder(folder) }
        appLeft()
        assertEquals(listOf("Ordner gelöscht", "Etwas anderes aussuchen"), names(id))
        val choose = started(launcher.draw(id, page).findViewById(android.R.id.background))
        assertEquals(WidgetChooserActivity::class.java.name, choose.component?.className)
    }

    @Test
    fun emptyShelvesSayHowTheyFill() {
        val recent = placed(WidgetKind.RECENT)
        val pinned = placed(WidgetKind.PINNED)
        for (id in listOf(recent, pinned)) {
            assertEquals(listOf("Neues Heft"), names(id))
            assertEquals(MainActivity.ACTION_NEW_NOTEBOOK, started(launcher.draw(id, page).findViewById(R.id.widget_new)).action)
        }
        library.add("Nie", null)
        appLeft()
        assertEquals(listOf("Öffne ein Heft, dann steht es hier."), names(recent))
        assertEquals(listOf("Halte ein Heft gedrückt und pinne es an."), names(pinned))
        assertEquals(listOf("Noch kein Ordner", "Ordner aussuchen"), names(placed(WidgetKind.FOLDER)))
    }

    /** One widget is new, empty, full and gone, small and large, in every order: nothing of what it was may be left. */
    @Test
    fun nothingIsLeftOfWhatAShelfShowedBefore() {
        val sizes = listOf(wide, WidgetSize(120, 100), WidgetSize(150, 90), WidgetSize(372, 90))
        val looks = ArrayList<Pair<RemoteViews, WidgetSize>>()
        fun look(source: WidgetSource) = sizes.forEach { size -> looks += runBlocking { app.widgets.preview(WidgetKind.FOLDER, source, size) }!! to size }
        look(WidgetSource.Pinned)
        library.folder("Physik")
        library.add("Optik", 5, folder = "Physik")
        library.add("Erdkunde: Plattentektonik und Vulkane", 6, folder = "Physik", cover = NEUTRAL_COLOR)
        look(WidgetSource.Pinned)
        look(WidgetSource.Folder(library.folders.getValue("Physik")))
        look(WidgetSource.Folder("gone"))
        val host = Launcher.Host(context)
        for ((before, itsSize) in looks) for ((after, size) in looks) {
            host.show(before, itsSize)
            host.show(after, size)
        }
    }

    @Test
    fun aNewUserLearnsHowItFillsOnceThereIsANotebook() {
        val id = placed(WidgetKind.PINNED, wide)
        assertEquals(listOf("Neues Heft"), names(id, wide))
        library.add("Physik", 5)
        appLeft()
        assertEquals(listOf("Halte ein Heft gedrückt und pinne es an."), names(id, wide))
        runBlocking { app.library.trashDocuments(listOf(library.id("Physik"))) }
        appLeft()
        assertEquals(listOf("Neues Heft"), names(id, wide))
        assertEquals(MainActivity.ACTION_NEW_NOTEBOOK, started(launcher.draw(id, wide).findViewById(R.id.widget_new)).action)
    }

    private fun pictureOfEmptyOnes(name: String, night: Boolean) {
        runBlocking { app.settings.update { it.copy(dynamicColor = false) } }
        fun shelf(kind: WidgetKind, source: WidgetSource?, w: Int, h: Int) = runBlocking { app.widgets.preview(kind, source, WidgetSize(w, h)) }!!
        val new = listOf(shelf(WidgetKind.RECENT, null, 372, 196), shelf(WidgetKind.RECENT, null, 176, 90))
        library.folder("Physik")
        library.add("Nie", null)
        HomeScreen.picture(name, night) {
            place(new[0], 20, 40, 372, 196)
            place(new[1], 20, 256, 176, 90)
            place(shelf(WidgetKind.FOLDER, null, 176, 90), 216, 256, 176, 90)
            place(shelf(WidgetKind.PINNED, null, 372, 196), 20, 366, 372, 196)
            place(shelf(WidgetKind.PINNED, null, 176, 90), 20, 582, 176, 90)
            place(shelf(WidgetKind.FOLDER, WidgetSource.Folder(library.folders.getValue("Physik")), 176, 90), 216, 582, 176, 90)
            place(shelf(WidgetKind.RECENT, null, 372, 90), 20, 692, 372, 90)
            place(shelf(WidgetKind.FOLDER, WidgetSource.Folder("gone"), 274, 90), 20, 802, 274, 90)
        }
    }

    @Test
    fun emptyShelves() = pictureOfEmptyOnes("widget_shelf_empty", night = false)

    @Test
    @Config(qualifiers = "+night")
    fun emptyShelvesDark() = pictureOfEmptyOnes("widget_shelf_empty_dark", night = true)

    @Test
    fun eachCoverOpensItsNotebook() {
        library.seed()
        val first = placed(WidgetKind.RECENT)
        val second = placed(WidgetKind.PINNED)
        for (id in listOf(first, second)) {
            val covers = launcher.draw(id, page).shown().filter { it.id == R.id.widget_cell }
            val titles = names(id)
            assertEquals(titles.size, covers.size)
            covers.forEachIndexed { i, cover ->
                assertEquals(titles[i], cover.contentDescription)
                val open = started(cover)
                assertEquals(MainActivity.ACTION_OPEN, open.action)
                assertEquals(library.id(titles[i]), open.getStringExtra(MainActivity.EXTRA_DOC_ID))
            }
        }
    }

    @Test
    fun nothingIsSentWhenTheOrderIsTheSame() {
        val first = library.add("Erstes", 5)
        library.add("Zweites", 10)
        val id = placed(WidgetKind.RECENT)
        val sent = launcher.sent(id)
        assertNotNull(sent)
        // Opened again: it stands first already.
        library.open(first, ago = 2)
        appLeft()
        assertSame(sent, launcher.sent(id))
        library.open(library.id("Zweites"), ago = 1)
        appLeft()
        assertNotSame(sent, launcher.sent(id))
        assertEquals(listOf("Zweites", "Erstes"), names(id))
        val swapped = launcher.sent(id)
        library.write(first, page = 0, WidgetTestLibrary::freeFall)
        appLeft()
        assertNotSame(swapped, launcher.sent(id))
    }

    /** Printed pages that cannot be drawn while [broken], as when there is no memory for them. */
    private var broken = false

    private fun addPrinted(title: String, ago: Long): String {
        Backdrops.fakePdf(app, Backdrops.FakePdf { _, _, canvas -> if (broken) error("no memory") else Backdrops.printedPage(canvas) })
        return library.add(title, ago, DocumentType.PDF)
    }

    @Test
    fun aPageThatCannotBeDrawnIsPaperUntilItCanBe() {
        addPrinted("Skript", 5)
        library.add("Heil", 6, ink = WidgetTestLibrary::freeFall)
        broken = true
        val id = placed(WidgetKind.RECENT)
        assertEquals(listOf("Skript", "Heil"), names(id))
        val paper = launcher.sent(id)
        appLeft()
        assertSame("nothing has become better", paper, launcher.sent(id))
        broken = false
        appLeft()
        assertNotSame("it is tried again", paper, launcher.sent(id))
        val good = launcher.sent(id)
        appLeft()
        assertSame(good, launcher.sent(id))
    }

    @Test
    fun aGoodPictureStaysWhenAPageCannotBeDrawnForOnce() {
        val docId = addPrinted("Skript", 5)
        val shelf = placed(WidgetKind.RECENT)
        val single = placed(WidgetSource.Notebook(docId))
        for (id in listOf(shelf, single)) {
            broken = false
            appLeft()
            val good = launcher.sent(id)
            library.write(docId, page = 0, WidgetTestLibrary::freeFall)
            runBlocking { app.library.renameDocument(docId, "Skript $id") }
            broken = true
            appLeft()
            assertSame(good, launcher.sent(id))
            // Still not: then the page is paper, and the name is right at least.
            appLeft()
            assertEquals("Skript $id", names(id).first())
            val paper = launcher.sent(id)
            broken = false
            appLeft()
            assertNotSame(paper, launcher.sent(id))
        }
    }

    @Test
    fun aDamagedNotebookIsPaper() {
        val docId = library.add("Kaputt", 5, ink = WidgetTestLibrary::freeFall)
        library.add("Heil", 6, ink = WidgetTestLibrary::freeFall)
        app.files.docDir(docId).walk().filter { it.isFile }.forEach { it.writeText("no page") }
        assertEquals(listOf("Kaputt", "Heil"), names(placed(WidgetKind.RECENT)))
    }

    @Test
    fun cellsAreNeitherTooNarrowNorTooWide() {
        for (width in 60..1300 step 7) for (height in 40..900 step 9) for (font in listOf(1f, 1.3f, 2f)) {
            val plan = WidgetSizes.shelfPlan(WidgetSize(width, height), font)
            val inner = width - 2 * plan.padding
            val cell = (inner - (plan.columns - 1) * WidgetSizes.SHELF_GAP) / plan.columns
            if (!plan.beside) {
                assertTrue("$width x $height: cells of $cell", cell in 88..140)
                assertEquals(cell, plan.cover.width)
            } else {
                assertTrue("$width x $height: cells of $cell", plan.columns == 1 || cell >= 116)
            }
            val used = plan.rows * plan.cover.height + (plan.rows - 1) * WidgetSizes.SHELF_GAP + (if (plan.beside) 0 else plan.rows * (6 + WidgetSizes.lineHeight(12, font)))
            assertTrue("$width x $height: $used is higher", used <= height - 2 * plan.padding)
        }
    }

    @Test
    fun emptyOnesFitEverySize() {
        val new = listOf(WidgetSize(110, 48), WidgetSize(127, 51), WidgetSize(176, 90), WidgetSize(1200, 700))
        fun check(kind: WidgetKind) {
            for (size in new) checkLayout("$kind $size", Launcher.draw(context, runBlocking { app.widgets.preview(kind, null, size) }!!, size), context)
        }
        check(WidgetKind.RECENT)
        library.add("Nie", null)
        for (kind in listOf(WidgetKind.RECENT, WidgetKind.PINNED, WidgetKind.FOLDER)) check(kind)
    }

    @Test
    fun everySizeHasALayoutInWhichNothingIsCut() {
        library.seed()
        library.add("Whiteboard mit einem Namen, der nirgends ganz hinpasst", 3, DocumentType.WHITEBOARD)
        val sizes = listOf(
            WidgetSize(110, 48), WidgetSize(127, 51), WidgetSize(176, 90), WidgetSize(269, 56), WidgetSize(274, 90), wide, WidgetSize(130, 196), WidgetSize(176, 196),
            WidgetSize(176, 412), WidgetSize(274, 300), page, WidgetSize(372, 620), WidgetSize(600, 200), WidgetSize(900, 120), WidgetSize(1200, 700),
        )
        for (size in sizes) {
            val view = Launcher.draw(context, runBlocking { app.widgets.preview(WidgetKind.RECENT, null, size) }!!, size)
            checkLayout("$size", view, context)
            val cells = view.shown().filter { it.id == R.id.widget_cell }
            assertEquals("$size", minOf(WidgetSizes.shelfPlan(size, 1f).count, 14), cells.size)
            // Up to the pixel that is left when a row is divided.
            val widths = view.shown().filter { it.id == R.id.widget_page }.map { it.width }
            assertTrue("$size: covers from ${widths.min()} to ${widths.max()} px", widths.max() - widths.min() <= 1)
            assertEquals("$size", 1, view.shown().filter { it.id == R.id.widget_page }.map { it.height }.distinct().size)
        }
    }
}
