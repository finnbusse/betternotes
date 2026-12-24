package de.finnbusse.betternotes.feature.widget

import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.MainActivity
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.app.LibraryState
import de.finnbusse.betternotes.appContainer
import de.finnbusse.betternotes.feature.editor.canvas.resetSettings
import de.finnbusse.betternotes.feature.editor.canvas.warmUpNativeGraphics
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import java.io.File
import java.util.concurrent.TimeUnit

/** When widgets are brought up to date, and when not. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = WidgetPicturesTest.PHONE)
class WidgetUpdatesTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val file = File(context.noBackupFilesDir, "widgets.json")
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

    /** The app is not in front when the next test begins. */
    @After
    fun tearDown() {
        idle(1_000)
    }

    private val square = WidgetSize(176, 196)

    private fun placed(docId: String): Int = runBlocking { launcher.place(WidgetKind.NOTEBOOK).also { app.widgets.choose(it, WidgetSource.Notebook(docId)) } }

    private fun names(id: Int) = launcher.draw(id, square).texts()

    private fun idle(ms: Long) = repeat((ms / 30).toInt()) {
        ShadowLooper.idleMainLooper(30, TimeUnit.MILLISECONDS)
        Thread.sleep(5)
    }

    private fun waitFor(what: String, condition: () -> Boolean) {
        val end = System.nanoTime() + 20_000_000_000
        while (!condition()) {
            assertTrue("$what does not come", System.nanoTime() < end)
            idle(60)
        }
    }

    /** What a start-up provider does on a device: from now on the app knows whether it is in front. */
    private fun followTheApp() {
        val companion = ProcessLifecycleOwner.Companion
        companion.javaClass.declaredMethods.single { it.name.startsWith("init") }.apply { isAccessible = true }.invoke(companion, context)
    }

    private fun window() = ActivityScenario.launch(MainActivity::class.java)

    @Test
    fun leavingTheAppBringsThemUpToDate() {
        followTheApp()
        val physics = library.add("Physik", 5)
        val id = placed(physics)
        val before = launcher.sent(id)
        window().use { window ->
            waitFor("the window") { app.presence.inFront }
            runBlocking { app.library.renameDocument(physics, "Physik II") }
            idle(300)
            assertSame(before, launcher.sent(id))
            window.moveToState(Lifecycle.State.CREATED)
            waitFor("the new name") { launcher.sent(id) !== before }
            assertEquals("Physik II", names(id).first())
            waitFor("a look at the launcher's list") { "\"gallery\":{" in file.readText() }
        }
    }

    /** Two windows side by side: closing one of them does not show the home screen. */
    @Test
    fun nothingIsSentWhileAnotherWindowIsInFront() {
        followTheApp()
        val physics = library.add("Physik", 5)
        val id = placed(physics)
        val before = launcher.sent(id)
        window().use { first ->
            window().use { second ->
                waitFor("the windows") { app.presence.inFront }
                runBlocking { app.library.renameDocument(physics, "Physik II") }
                second.moveToState(Lifecycle.State.RESUMED)
                first.moveToState(Lifecycle.State.CREATED)
                idle(3_000)
                assertTrue(app.presence.inFront)
                assertSame(before, launcher.sent(id))
            }
        }
    }

    /** The user is back before it was their turn. */
    @Test
    fun whoeverComesBackIsNotDisturbed() {
        val physics = library.add("Physik", 5)
        val id = placed(physics)
        val before = launcher.sent(id)
        runBlocking { app.library.renameDocument(physics, "Physik II") }
        app.presence.shown()
        runBlocking { app.widgets.onAppLeft() }
        assertSame(before, launcher.sent(id))
        app.presence.hidden()
        runBlocking { app.widgets.onAppLeft() }
        assertNotSame(before, launcher.sent(id))
    }

    /** Thirty times a day the tablet is covered: without a widget that wakes nothing a second time. */
    @Test
    fun theSecondLookIsOnlyForThoseWhoHaveSomethingToLookAt() {
        val physics = library.add("Physik", 5)
        runBlocking { app.widgets.lookAgain() }
        assertTrue("the launcher's list has been looked at", "\"gallery\":{" in file.readText())
        fun waited(): Long {
            var ms = 0L
            runTest {
                app.widgets.onAppLeft()
                app.widgets.lookAgain()
                ms = testScheduler.currentTime
            }
            return ms
        }
        assertEquals(0L, waited())
        placed(physics)
        assertEquals(1_000L, waited())
    }

    @Test
    fun aWidgetTakenAwayDuringAnUpdateIsForgotten() = runBlocking {
        val physics = library.add("Physik", 5)
        val id = placed(physics)
        val left = launch(Dispatchers.Default) { app.widgets.onAppLeft() }
        delay(400)
        NotebookWidget().onDeleted(context, intArrayOf(id))
        assertFalse("\"$id\":" in file.readText())
        left.join()
        assertFalse("it is remembered for ever", "\"$id\":" in file.readText())
    }

    /** The system knows which widgets there are, even when nobody told us that one is gone. */
    @Test
    fun aWidgetTheSystemDoesNotKnowIsForgotten() {
        val physics = library.add("Physik", 5)
        val id = placed(physics)
        NotebookWidget().onRestored(context, intArrayOf(id), intArrayOf(99))
        assertEquals(WidgetSource.Notebook(physics), app.widgets.sourceOf(99, WidgetKind.NOTEBOOK))
        runBlocking { app.widgets.onAppLeft() }
        assertFalse("\"99\":" in file.readText())
        assertTrue("\"$id\":" in file.readText())
    }

    @Test
    fun anUpdateWaitsForTheLibrary() {
        val id = placed(library.add("Physik", 5))
        val before = launcher.sent(id)
        app.libraryState.value = LibraryState.RECOVERING
        NotebookWidget().onUpdate(context, launcher.manager, intArrayOf(id))
        NotebookWidget().onAppWidgetOptionsChanged(context, launcher.manager, id, Bundle())
        Thread.sleep(500)
        assertSame(before, launcher.sent(id))
        app.libraryState.value = LibraryState.READY
        waitFor("the update") { launcher.sent(id) !== before }
    }

    @Test
    fun aNewLanguageIsShownAtOnce() {
        val id = placed(library.add("Physik", 5, pages = 3))
        val before = launcher.sent(id)
        RuntimeEnvironment.setQualifiers("+en")
        NotebookWidget().onReceive(context, Intent(Intent.ACTION_LOCALE_CHANGED))
        waitFor("the update") { launcher.sent(id) !== before }
        assertEquals(listOf("Physik", "Page 1 of 3"), names(id))
    }

    @Test
    fun afterARestoreTheLauncherIsToldThatTheyAreReady() {
        library.add("Physik", 5)
        val old = launcher.place(WidgetKind.RECENT)
        val new = launcher.place(WidgetKind.RECENT)
        RecentWidget().onReceive(
            context,
            Intent(AppWidgetManager.ACTION_APPWIDGET_RESTORED)
                .putExtra(AppWidgetManager.EXTRA_APPWIDGET_OLD_IDS, intArrayOf(old))
                .putExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS, intArrayOf(new)),
        )
        waitFor("the widget") { launcher.sent(new) != null }
        assertNotNull(launcher.sent(new))
        assertTrue(launcher.manager.getAppWidgetOptions(new).getBoolean(AppWidgetManager.OPTION_APPWIDGET_RESTORE_COMPLETED))
    }

    /** Some launchers name only the smallest or only the largest size. */
    @Test
    fun aSizeThatIsNamedOnlyInPartIsStillTheSize() {
        val fallback = WidgetSize(1, 1)
        fun of(vararg given: Pair<String, Int>) = WidgetSizes.of(Bundle().apply { given.forEach { (key, value) -> putInt(key, value) } }, fallback)
        val (minWidth, minHeight) = AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH to AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT
        val (maxWidth, maxHeight) = AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH to AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT
        assertEquals(listOf(WidgetSize(700, 500)), of(minWidth to 700, minHeight to 500))
        assertEquals(listOf(WidgetSize(700, 500)), of(maxWidth to 700, maxHeight to 500))
        assertEquals(listOf(WidgetSize(300, 500), WidgetSize(300, 200)), of(minWidth to 300, minHeight to 200, maxHeight to 500))
        assertEquals(listOf(WidgetSize(300, 500), WidgetSize(700, 200)), of(minWidth to 300, maxWidth to 700, minHeight to 200, maxHeight to 500))
        assertEquals(listOf(fallback), of())
        assertEquals(listOf(fallback), of(minWidth to 300))
    }
}
