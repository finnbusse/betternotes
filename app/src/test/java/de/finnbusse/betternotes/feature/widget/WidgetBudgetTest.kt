package de.finnbusse.betternotes.feature.widget

import android.content.Context
import android.view.Display
import android.widget.RemoteViews
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.appContainer
import de.finnbusse.betternotes.feature.editor.canvas.resetSettings
import de.finnbusse.betternotes.feature.editor.canvas.warmUpNativeGraphics
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowDisplay

/** The system refuses an update whose pictures are larger than one and a half screens. Ours stay below half of that. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = WidgetPicturesTest.TABLET)
class WidgetBudgetTest {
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

    private fun bytes(views: RemoteViews): Int = RemoteViews::class.java.getMethod("estimateMemoryUsage").invoke(views) as Int

    /** The panel has more pixels than the resolution the user has set: the system counts what is set. */
    @Implements(Display::class)
    class LargerPanel : ShadowDisplay() {
        @Implementation
        protected fun getMode(): Display.Mode =
            Display.Mode::class.java.getDeclaredConstructor(Int::class.java, Int::class.java, Int::class.java, Float::class.java)
                .apply { isAccessible = true }.newInstance(1, 5120, 3200, 60f)
    }

    @Test
    @Config(shadows = [LargerPanel::class])
    fun norWhenTheResolutionIsSetLower() = theLargestWidgetsOnALargeTabletStayFarBelowTheLimit()

    @Test
    fun theLargestWidgetsOnALargeTabletStayFarBelowTheLimit() {
        val docId = library.add("Physik", 5, pages = 2, ink = WidgetTestLibrary::freeFall)
        repeat(44) { library.add("Heft $it", 10L + it, ink = if (it % 5 == 0) WidgetTestLibrary::cells else null) }
        // A whole page of the home screen, for both ways the tablet is held.
        val sizes = arrayOf(WidgetSize(1240, 700), WidgetSize(760, 1160))
        val limit = 6L * 2560 * 1600
        for ((kind, source) in listOf(WidgetKind.NOTEBOOK to WidgetSource.Notebook(docId), WidgetKind.RECENT to WidgetSource.Recent)) {
            val id = launcher.place(kind, *sizes)
            runBlocking { app.widgets.choose(id, source) }
            val used = bytes(launcher.sent(id)!!)
            assertTrue("$kind: ${used / 1024 / 1024} MB", used in 1_000_000..limit / 2)
        }
    }
}
