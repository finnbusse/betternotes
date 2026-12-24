package de.finnbusse.betternotes.feature.widget

import android.widget.RemoteViews
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.testing.testContainer
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The widgets on a home screen, to look at (`widget_*.png`). */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = WidgetPicturesTest.PHONE)
class WidgetPicturesTest {
    private lateinit var app: AppContainer
    private lateinit var library: WidgetTestLibrary

    @Before
    fun setUp() {
        app = testContainer()
        library = WidgetTestLibrary(app)
        library.seed()
    }

    @After
    fun tearDown() = app.db.close()

    private fun notebook(title: String, w: Int, h: Int): RemoteViews =
        runBlocking { app.widgets.preview(WidgetKind.NOTEBOOK, WidgetSource.Notebook(library.id(title)), WidgetSize(w, h)) }!!

    private fun none(source: WidgetSource?, w: Int, h: Int): RemoteViews =
        runBlocking { app.widgets.preview(WidgetKind.NOTEBOOK, source, WidgetSize(w, h)) }!!

    private fun notebooks(name: String, night: Boolean) = HomeScreen.picture(name, night) {
        place(notebook(WidgetTestLibrary.ANALYSIS, 176, 196), 20, 40, 176, 196)
        place(notebook(WidgetTestLibrary.BIOLOGY, 176, 196), 216, 40, 176, 196)
        place(notebook(WidgetTestLibrary.STARS, 176, 196), 20, 256, 176, 196)
        place(notebook(WidgetTestLibrary.IDEAS, 176, 196), 216, 256, 176, 196)
        place(notebook(WidgetTestLibrary.PHYSICS, 176, 90), 20, 472, 176, 90)
        place(notebook(WidgetTestLibrary.FORMULAS, 80, 90), 216, 472, 80, 90)
        place(notebook(WidgetTestLibrary.STARS, 80, 90), 312, 472, 80, 90)
        place(notebook(WidgetTestLibrary.SCRIPT, 372, 90), 20, 582, 372, 90)
        place(notebook(WidgetTestLibrary.IDEAS, 176, 90), 20, 692, 176, 90)
        place(notebook(WidgetTestLibrary.SHOPPING, 80, 90), 216, 692, 80, 90)
        icon(322, 702, 0xFF3F7F73.toInt())
        for (i in 0..3) icon(30 + i * 97, 830, listOf(0xFF6B8FB5, 0xFFD98B5F, 0xFF8A9A5B, 0xFF9A6A8C)[i].toInt())
    }

    @Test
    fun notebooksLight() = notebooks("widget_notebook", night = false)

    @Test
    @Config(qualifiers = "+night")
    fun notebooksDark() = notebooks("widget_notebook_dark", night = true)

    private fun moreNotebooks(name: String, night: Boolean) = HomeScreen.picture(name, night) {
        place(notebook(WidgetTestLibrary.PHYSICS, 372, 300), 20, 40, 372, 300)
        place(notebook(WidgetTestLibrary.DIARY, 274, 300), 20, 360, 274, 300)
        place(notebook(WidgetTestLibrary.BIOLOGY, 80, 196), 312, 360, 80, 196)
        place(notebook(WidgetTestLibrary.IDEAS, 80, 90), 312, 570, 80, 90)
        place(notebook(WidgetTestLibrary.IDEAS, 274, 90), 20, 680, 274, 90)
        place(notebook(WidgetTestLibrary.DIARY, 80, 90), 312, 680, 80, 90)
        place(none(WidgetSource.Notebook("gone"), 176, 104), 20, 790, 176, 104)
        place(notebook("Erdkunde: Plattentektonik und Vulkane", 176, 104), 216, 790, 176, 104)
    }

    @Test
    fun moreNotebooksLight() = moreNotebooks("widget_notebook_sizes", night = false)

    @Test
    @Config(qualifiers = "+night")
    fun moreNotebooksDark() = moreNotebooks("widget_notebook_sizes_dark", night = true)

    private fun shelf(source: WidgetSource, w: Int, h: Int): RemoteViews =
        runBlocking { app.widgets.preview(WidgetKind.of(source), source, WidgetSize(w, h)) }!!

    private fun shelves(name: String, night: Boolean) = HomeScreen.picture(name, night) {
        place(shelf(WidgetSource.Recent, 372, 196), 20, 40, 372, 196)
        place(shelf(WidgetSource.Pinned, 372, 196), 20, 252, 372, 196)
        place(shelf(WidgetSource.Recent, 372, 90), 20, 464, 372, 90)
        place(shelf(WidgetSource.Folder(library.folders.getValue("Physik")), 274, 90), 20, 570, 274, 90)
        place(shelf(WidgetSource.Recent, 176, 196), 20, 676, 176, 196)
        place(shelf(WidgetSource.Recent, 176, 90), 216, 676, 176, 90)
        place(shelf(WidgetSource.Pinned, 176, 51), 216, 782, 176, 51)
    }

    @Test
    fun shelvesLight() = shelves("widget_shelf", night = false)

    @Test
    @Config(qualifiers = "+night")
    fun shelvesDark() = shelves("widget_shelf_dark", night = true)

    @Test
    fun largeShelf() = HomeScreen.picture("widget_shelf_large") {
        place(shelf(WidgetSource.Recent, 372, 412), 20, 40, 372, 412)
        place(shelf(WidgetSource.Recent, 274, 300), 20, 472, 274, 300)
    }

    @Test
    @Config(qualifiers = TABLET)
    fun shelvesOnATablet() = HomeScreen.picture("widget_shelf_tablet") {
        place(shelf(WidgetSource.Recent, 760, 220), 40, 40, 760, 220)
        place(shelf(WidgetSource.Pinned, 400, 220), 840, 40, 400, 220)
        place(shelf(WidgetSource.Recent, 1200, 440), 40, 300, 1200, 440)
    }

    private fun quick(w: Int, h: Int): RemoteViews = runBlocking { app.widgets.preview(WidgetKind.QUICK, null, WidgetSize(w, h)) }!!

    private fun quickAccess(name: String, night: Boolean) = HomeScreen.picture(name, night) {
        place(quick(372, 90), 20, 40, 372, 90)
        place(quick(372, 196), 20, 150, 372, 196)
        place(quick(274, 90), 20, 366, 274, 90)
        place(quick(80, 90), 312, 366, 80, 90)
        place(quick(176, 196), 20, 476, 176, 196)
        place(quick(80, 196), 216, 476, 80, 196)
        icon(322, 486, 0xFF3F7F73.toInt())
        place(quick(80, 90), 312, 582, 80, 90)
        place(quick(176, 90), 20, 692, 176, 90)
        place(quick(372, 120), 20, 790, 372, 120)
    }

    @Test
    fun quickAccessLight() = quickAccess("widget_quick", night = false)

    @Test
    @Config(qualifiers = "+night")
    fun quickAccessDark() = quickAccess("widget_quick_dark", night = true)

    /** With the colour of the wallpaper, as the app has it with the same setting. */
    private fun coloured(name: String, night: Boolean) {
        runBlocking { app.settings.update { it.copy(dynamicColor = true) } }
        HomeScreen.picture(name, night) {
            place(notebook(WidgetTestLibrary.ANALYSIS, 176, 196), 20, 40, 176, 196)
            place(quick(176, 196), 216, 40, 176, 196)
            place(quick(372, 90), 20, 256, 372, 90)
            place(shelf(WidgetSource.Recent, 372, 196), 20, 366, 372, 196)
            place(quick(80, 90), 20, 582, 80, 90)
        }
    }

    @Test
    fun colouredLight() = coloured("widget_accent", night = false)

    @Test
    @Config(qualifiers = "+night")
    fun colouredDark() = coloured("widget_accent_dark", night = true)

    @Test
    @Config(qualifiers = TABLET)
    fun quickAccessOnATablet() = HomeScreen.picture("widget_quick_tablet") {
        place(quick(600, 90), 40, 40, 600, 90)
        place(quick(480, 90), 680, 40, 480, 90)
        place(quick(520, 110), 40, 170, 520, 110)
        place(quick(560, 220), 600, 170, 560, 220)
        place(quick(640, 300), 40, 420, 640, 300)
    }

    companion object {
        const val TABLET = "de-w1280dp-h800dp-land-xhdpi"
        const val PHONE = "de-w412dp-h915dp-port-xhdpi"
    }
}
