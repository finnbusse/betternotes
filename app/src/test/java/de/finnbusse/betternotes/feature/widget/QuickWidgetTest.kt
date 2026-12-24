package de.finnbusse.betternotes.feature.widget

import android.content.Context
import android.view.View
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.MainActivity
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.appContainer
import de.finnbusse.betternotes.core.model.AccentColor
import de.finnbusse.betternotes.feature.editor.canvas.resetSettings
import de.finnbusse.betternotes.feature.editor.canvas.warmUpNativeGraphics
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = WidgetPicturesTest.PHONE)
class QuickWidgetTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private lateinit var app: AppContainer
    private lateinit var launcher: Launcher

    @Before
    fun setUp() {
        warmUpNativeGraphics()
        app = context.appContainer
        resetSettings(app)
        launcher = Launcher(context)
    }

    /** The settings outlive a test. */
    @After
    fun tearDown() {
        resetSettings(app)
    }

    private fun placed(size: WidgetSize): Int = runBlocking {
        val id = launcher.place(WidgetKind.QUICK, size)
        app.widgets.redraw(WidgetKind.QUICK, intArrayOf(id))
        id
    }

    private fun buttons(host: View): List<View> = host.shown().filter { it.hasOnClickListeners() }

    @Test
    fun everyButtonStartsItsAction() {
        val size = WidgetSize(372, 90)
        val host = launcher.draw(placed(size), size)
        val expected = listOf(
            "Neues Heft" to MainActivity.ACTION_NEW_NOTEBOOK,
            "Dateien importieren" to MainActivity.ACTION_IMPORT,
            "Notizen durchsuchen" to MainActivity.ACTION_SEARCH,
            "Neues Whiteboard" to MainActivity.ACTION_NEW_WHITEBOARD,
        )
        val application = shadowOf(context as android.app.Application)
        val found = buttons(host).map {
            application.clearNextStartedActivities()
            assertTrue(it.performClick())
            val intent = application.nextStartedActivity
            assertEquals(MainActivity::class.java.name, intent.component?.className)
            it.contentDescription.toString() to intent.action
        }
        assertEquals(expected, found)
        assertEquals(listOf("Neues Heft"), host.texts())
    }

    @Test
    fun theMostImportantStayWhenItGetsNarrow() {
        fun shown(w: Int, h: Int) = buttons(launcher.draw(placed(WidgetSize(w, h)), WidgetSize(w, h))).map { it.contentDescription.toString() }
        assertEquals(listOf("Neues Heft"), shown(80, 90))
        assertEquals(listOf("Neues Heft", "Dateien importieren"), shown(127, 51))
        assertEquals(listOf("Neues Heft", "Dateien importieren", "Notizen durchsuchen"), shown(176, 90))
        assertEquals(4, shown(176, 196).size)
        assertEquals(4, shown(274, 90).size)
    }

    /** Whatever is left over goes to the sides: no button is higher or wider than the place it has. */
    @Test
    fun theButtonsFitIntoThePill() {
        for (w in 50..420) for (h in 50..110) {
            val plan = WidgetSizes.quickPlan(WidgetSize(w, h), label = 80, tileLabel = 68)
            if (plan.style != QuickStyle.PILL || plan.labels > 0) continue
            val width = w - 2 * (plan.side + plan.padding)
            val height = h - 2 * (plan.above + plan.padding)
            val disc = if (plan.rows == 1) height else width
            val room = if (plan.rows == 1) width else height
            assertTrue("$w x $h: ${plan.count} of $disc in $room", plan.count * disc + (plan.count - 1) * WidgetSizes.QUICK_GAP <= room)
        }
    }

    @Test
    fun everySizeHasALayoutInWhichNothingIsCut() {
        for (w in 40..760 step 24) for (h in 40..320 step 14) {
            val size = WidgetSize(w, h)
            val host = Launcher.draw(context, runBlocking { app.widgets.preview(WidgetKind.QUICK, null, size) }!!, size)
            checkLayout("$size", host, context)
            val density = context.resources.displayMetrics.density
            for (view in host.shown()) {
                if (view is TextView) assertEquals("$size: ${view.text} is cut", 0, view.layout.getEllipsisCount(0))
                // Round buttons are round (there are no tiles in a single low or narrow row).
                if (view.id == R.id.widget_action_shape && minOf(w, h) < 96 && view.width < 65 * density) assertEquals("$size", view.height.toFloat(), view.width.toFloat(), 1.5f * density)
            }
        }
    }

    /** One widget gets every size and every colour, in every order: nothing of what it was may be left. */
    @Test
    fun nothingIsLeftOfWhatItLookedLikeBefore() {
        val sizes = listOf(WidgetSize(372, 90), WidgetSize(372, 196), WidgetSize(176, 196), WidgetSize(372, 64), WidgetSize(80, 196), WidgetSize(80, 90), WidgetSize(60, 60))
        val looks = listOf(AccentColor.INK, AccentColor.entries.last()).flatMap { accent ->
            runBlocking { app.settings.update { it.copy(dynamicColor = false, accent = accent) } }
            sizes.map { runBlocking { app.widgets.preview(WidgetKind.QUICK, null, it) }!! to it }
        }
        val host = Launcher.Host(context)
        for ((before, itsSize) in looks) for ((after, size) in looks) {
            host.show(before, itsSize)
            host.show(after, size)
        }
    }

    @Test
    fun itIsSentAgainOnlyWhenTheColourOfTheInkChanged() {
        val id = placed(WidgetSize(372, 90))
        val sent = launcher.sent(id)
        runBlocking { app.widgets.onAppLeft() }
        assertSame(sent, launcher.sent(id))
        runBlocking {
            app.settings.update { it.copy(dynamicColor = false, accent = AccentColor.entries.last()) }
            app.widgets.onAppLeft()
        }
        assertNotSame(sent, launcher.sent(id))
    }
}
