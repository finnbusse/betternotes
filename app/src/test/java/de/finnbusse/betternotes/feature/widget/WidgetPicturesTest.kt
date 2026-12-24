package de.finnbusse.betternotes.feature.widget

import android.widget.FrameLayout
import android.widget.RemoteViews
import androidx.activity.ComponentActivity
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.captureRoboImage
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.core.model.PageSpec
import de.finnbusse.betternotes.core.model.PaperColors
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.testing.testContainer
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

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
        place(notebook(WidgetTestLibrary.LONG, 176, 104), 216, 790, 176, 104)
    }

    @Test
    fun moreNotebooksLight() = moreNotebooks("widget_notebook_sizes", night = false)

    @Test
    @Config(qualifiers = "+night")
    fun moreNotebooksDark() = moreNotebooks("widget_notebook_sizes_dark", night = true)

    private fun HomeScreen.notebook(title: String, x: Int, y: Int, w: Int, h: Int) = place(notebook(title, w, h), x, y, w, h)

    /** The sizes of a launcher with narrow, high cells, upright. */
    private fun highCells(name: String, night: Boolean) = HomeScreen.picture(name, night) {
        val l = WidgetTestLibrary
        library.add(l.WORD, 7, pages = 140, last = 119, cover = 0, template = PaperTemplate.RULED_MARGIN, ink = l::woyzeck)
        notebook(l.ANALYSIS, 20, 30, 130, 220)
        notebook(l.LONG, 166, 30, 130, 220)
        listOf(l.PHYSICS, l.STARS).forEachIndexed { i, title -> notebook(title, 312, 30 + i * 118, 57, 102) }
        notebook(l.IDEAS, 20, 266, 130, 220)
        notebook(l.WORD, 166, 266, 203, 220)
        listOf(l.FORMULAS, l.SHOPPING, l.ANALYSIS, l.WORD, l.IDEAS).forEachIndexed { i, title -> notebook(title, 20 + i * 73, 502, 57, 102) }
        notebook(l.PHYSICS, 20, 620, 130, 102)
        notebook(l.LONG, 166, 620, 203, 102)
        notebook(l.WORD, 20, 738, 276, 102)
        notebook(l.LONG, 312, 738, 80, 90)
    }

    @Test
    fun highCellsLight() = highCells("widget_notebook_high", night = false)

    @Test
    @Config(qualifiers = "+night")
    fun highCellsDark() = highCells("widget_notebook_high_dark", night = true)

    /** The same launcher with the phone on its side. */
    @Test
    @Config(qualifiers = "de-w915dp-h412dp-land-xhdpi")
    fun lowCells() = HomeScreen.picture("widget_notebook_low") {
        val l = WidgetTestLibrary
        notebook(l.ANALYSIS, 20, 20, 269, 117)
        notebook(l.LONG, 305, 20, 269, 117)
        notebook(l.IDEAS, 590, 20, 269, 117)
        notebook(l.PHYSICS, 20, 153, 127, 51)
        notebook(l.LONG, 163, 153, 127, 51)
        notebook(l.STARS, 306, 153, 269, 51)
        notebook(l.SCRIPT, 591, 153, 269, 51)
        notebook(l.PHYSICS, 20, 220, 412, 184)
        notebook(l.LONG, 448, 220, 127, 117)
        notebook(l.STARS, 591, 220, 269, 184)
    }

    /** Pages that lie on their side, and titles of every length. */
    private fun slidesAndTitles(name: String, night: Boolean) = HomeScreen.picture(name, night) {
        val l = WidgetTestLibrary
        library.addSlides(l.SLIDES, 1)
        library.addSlides(l.DARK_SLIDES, 2, dark = true)
        library.add(l.WORD, 7, pages = 140, last = 119, cover = 0, template = PaperTemplate.RULED_MARGIN, ink = l::woyzeck)
        library.add("Skizzen", 8, pages = 5, last = 2, cover = 1, spec = PageSpec(842f, 595f, PaperTemplate.DOTTED, PaperColors.IVORY), ink = l::freeFall)
        notebook(l.SLIDES, 20, 30, 176, 196)
        notebook(l.DARK_SLIDES, 216, 30, 176, 196)
        notebook("Skizzen", 20, 242, 176, 196)
        notebook(l.LONG, 216, 242, 176, 196)
        notebook(l.SLIDES, 20, 454, 176, 90)
        notebook(l.DARK_SLIDES, 216, 454, 80, 90)
        notebook(l.SLIDES, 312, 454, 80, 90)
        notebook(l.WORD, 20, 560, 176, 90)
        notebook(l.FORMULAS, 216, 560, 80, 90)
        notebook("Skizzen", 312, 560, 80, 90)
        place(shelf(WidgetSource.Recent, 372, 196), 20, 666, 372, 196)
    }

    @Test
    fun slidesAndTitlesLight() = slidesAndTitles("widget_notebook_titles", night = false)

    @Test
    @Config(qualifiers = "+night")
    fun slidesAndTitlesDark() = slidesAndTitles("widget_notebook_titles_dark", night = true)

    /** For someone who reads large type. */
    @Test
    fun largeType() {
        RuntimeEnvironment.setFontScale(1.5f)
        val l = WidgetTestLibrary
        HomeScreen.picture("widget_large_type") {
            notebook(l.ANALYSIS, 20, 30, 176, 196)
            notebook(l.LONG, 216, 30, 176, 196)
            notebook(l.PHYSICS, 20, 242, 176, 90)
            notebook(l.STARS, 216, 242, 80, 90)
            notebook(l.FORMULAS, 312, 242, 80, 90)
            place(shelf(WidgetSource.Recent, 372, 196), 20, 348, 372, 196)
            place(quick(372, 90), 20, 560, 372, 90)
            place(quick(176, 196), 20, 666, 176, 196)
            place(shelf(WidgetSource.Pinned, 176, 196), 216, 666, 176, 196)
        }
    }

    /** When there is nothing to show. */
    private fun nothing(name: String, night: Boolean) = HomeScreen.picture(name, night) {
        place(none(null, 176, 196), 20, 30, 176, 196)
        place(none(WidgetSource.Notebook("gone"), 176, 196), 216, 30, 176, 196)
        place(none(WidgetSource.Notebook("gone"), 130, 220), 20, 242, 130, 220)
        place(none(null, 80, 90), 166, 242, 80, 90)
        place(none(WidgetSource.Notebook("gone"), 226, 90), 166, 348, 226, 90)
        place(shelf(WidgetSource.Folder("gone"), 372, 196), 20, 478, 372, 196)
        place(shelf(WidgetSource.Folder("gone"), 176, 196), 20, 690, 176, 196)
        place(shelf(WidgetSource.Folder("gone"), 176, 90), 216, 690, 176, 90)
    }

    @Test
    fun nothingLight() = nothing("widget_nothing", night = false)

    @Test
    @Config(qualifiers = "+night")
    fun nothingDark() = nothing("widget_nothing_dark", night = true)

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

    /** A tablet with everything on it. */
    @Test
    @Config(qualifiers = TABLET)
    fun aTablet() = HomeScreen.picture("widget_tablet") {
        val l = WidgetTestLibrary
        library.addSlides(l.SLIDES, 1)
        notebook(l.ANALYSIS, 40, 40, 230, 260)
        notebook(l.IDEAS, 290, 40, 230, 260)
        place(shelf(WidgetSource.Recent, 700, 260), 540, 40, 700, 260)
        place(quick(480, 120), 40, 320, 480, 120)
        notebook(l.PHYSICS, 40, 460, 480, 300)
        place(shelf(WidgetSource.Folder(library.folders.getValue("Physik")), 440, 200), 540, 320, 440, 200)
        notebook(l.STARS, 1000, 320, 110, 120)
        notebook(l.SCRIPT, 1130, 320, 110, 120)
        place(shelf(WidgetSource.Pinned, 440, 220), 540, 540, 440, 220)
        notebook(l.SLIDES, 1000, 460, 240, 300)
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

    /** What the launcher's own list shows, with the sample notebooks. */
    private fun samples(name: String, night: Boolean) = HomeScreen.picture(name, night) {
        fun sample(kind: WidgetKind) = RemoteViews(app.context.packageName, kind.sample)
        place(sample(WidgetKind.NOTEBOOK), 20, 40, 176, 196)
        icon(236, 60, 0xFF3F7F73.toInt())
        place(sample(WidgetKind.RECENT), 20, 252, 372, 196)
        place(sample(WidgetKind.PINNED), 20, 464, 372, 196)
        place(sample(WidgetKind.FOLDER), 20, 676, 372, 130)
        place(sample(WidgetKind.QUICK), 20, 818, 372, 90)
    }

    @Test
    fun samplesLight() = samples("widget_samples", night = false)

    @Test
    @Config(qualifiers = "+night")
    fun samplesDark() = samples("widget_samples_dark", night = true)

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

    /** The pictures for launchers that cannot draw the samples themselves (the `widget_picture_` files in the resources are made from these, their corners cut out). */
    private fun pictures(language: String) {
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                for (kind in WidgetKind.entries) {
                    val host = FrameLayout(activity)
                    host.addView(RemoteViews(activity.packageName, kind.sample).apply(activity, host))
                    val density = activity.resources.displayMetrics.density
                    activity.setContentView(host, FrameLayout.LayoutParams((kind.usualSize.width * density).toInt(), (kind.usualSize.height * density).toInt()))
                    ShadowLooper.idleMainLooper()
                    host.captureRoboImage("build/outputs/roborazzi/widget_picture_${kind.name.lowercase()}_$language.png")
                }
            }
        }
    }

    @Test
    fun picturesInGerman() = pictures("de")

    @Test
    @Config(qualifiers = "en-w412dp-h915dp-port-xhdpi")
    fun picturesInEnglish() = pictures("en")

    companion object {
        const val TABLET = "de-w1280dp-h800dp-land-xhdpi"
        const val PHONE = "de-w412dp-h915dp-port-xhdpi"
    }
}
