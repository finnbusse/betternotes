package de.finnbusse.betternotes.feature.widget

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.ComponentName
import android.content.Context
import android.os.Build
import android.widget.RemoteViews
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.appContainer
import de.finnbusse.betternotes.feature.editor.canvas.resetSettings
import de.finnbusse.betternotes.feature.editor.canvas.warmUpNativeGraphics
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowAppWidgetManager

/** The launcher's own list of widgets shows them with the user's notebooks (Android 15 and later). */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = WidgetPicturesTest.PHONE, shadows = [WidgetGalleryTest.Gallery::class])
class WidgetGalleryTest {
    /** Keeps the pictures of the providers apart; Robolectric's own keeps one for all of them. */
    @Implements(AppWidgetManager::class)
    class Gallery : ShadowAppWidgetManager() {
        val pictures = HashMap<ComponentName, RemoteViews>()

        @Implementation(minSdk = Build.VERSION_CODES.VANILLA_ICE_CREAM)
        public override fun setWidgetPreview(provider: ComponentName, widgetCategories: Int, preview: RemoteViews): Boolean {
            assertEquals(AppWidgetProviderInfo.WIDGET_CATEGORY_HOME_SCREEN, widgetCategories)
            pictures[provider] = preview
            return true
        }

        @Implementation(minSdk = Build.VERSION_CODES.VANILLA_ICE_CREAM)
        public override fun removeWidgetPreview(provider: ComponentName, widgetCategories: Int) {
            pictures -= provider
        }
    }

    private val context: Context = ApplicationProvider.getApplicationContext()
    private lateinit var app: AppContainer
    private lateinit var library: WidgetTestLibrary
    private lateinit var launcher: Launcher
    private lateinit var widgets: Widgets
    private var now = WidgetTestLibrary.NOW

    @Before
    fun setUp() {
        warmUpNativeGraphics()
        app = context.appContainer
        resetSettings(app)
        library = WidgetTestLibrary(app)
        launcher = Launcher(context)
        widgets = Widgets(app) { now }
    }

    private fun picture(kind: WidgetKind): RemoteViews? = (launcher.shadow as Gallery).pictures[ComponentName(context, kind.provider)]

    private fun texts(kind: WidgetKind): List<String> = Launcher.draw(context, picture(kind)!!, kind.usualSize).texts()

    private fun appLeft() = runBlocking {
        widgets.onAppLeft()
        widgets.lookAgain()
    }

    private fun aDayLater() {
        now += 25 * 60 * 60 * 1_000L
    }

    @Test
    fun itShowsTheNotebooksThereAre() {
        library.add("Physik", 5, pages = 3, last = 1)
        library.add("Mathe", 6)
        appLeft()
        assertEquals(listOf("Physik", "Seite 2 von 3"), texts(WidgetKind.NOTEBOOK))
        assertEquals(listOf("Physik", "Mathe"), texts(WidgetKind.RECENT))
        assertEquals(listOf("Neues Heft"), texts(WidgetKind.QUICK))
        // Nothing is pinned and there is no folder: these have their samples.
        assertNull(picture(WidgetKind.PINNED))
        assertNull(picture(WidgetKind.FOLDER))
    }

    @Test
    fun nothingButSamplesWithoutNotebooks() {
        appLeft()
        for (kind in WidgetKind.entries - WidgetKind.QUICK) assertNull(kind.name, picture(kind))
    }

    @Test
    fun onceADayWhatChangedIsDrawnAnew() {
        library.add("Physik", 5)
        appLeft()
        val (notebook, quick) = picture(WidgetKind.NOTEBOOK) to picture(WidgetKind.QUICK)
        library.add("Mathe", 1)
        appLeft()
        assertSame(notebook, picture(WidgetKind.NOTEBOOK))
        aDayLater()
        appLeft()
        assertEquals("Mathe", texts(WidgetKind.NOTEBOOK).first())
        assertSame(quick, picture(WidgetKind.QUICK))
    }

    @Test
    fun aNotebookThatIsGoneIsGoneThereToo() {
        val docId = library.add("Physik", 5)
        appLeft()
        assertNotNull(picture(WidgetKind.RECENT))
        runBlocking { app.library.trashDocuments(listOf(docId)) }
        aDayLater()
        appLeft()
        assertNull(picture(WidgetKind.NOTEBOOK))
        assertNull(picture(WidgetKind.RECENT))
    }

    @Test
    fun inANewLanguageItDoesNotWait() {
        appLeft()
        val quick = picture(WidgetKind.QUICK)
        RuntimeEnvironment.setQualifiers("+en")
        appLeft()
        assertNotSame(quick, picture(WidgetKind.QUICK))
    }
}
