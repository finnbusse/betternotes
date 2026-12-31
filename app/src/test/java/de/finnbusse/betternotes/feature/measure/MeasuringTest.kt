package de.finnbusse.betternotes.feature.measure

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.BatteryManager
import android.view.FrameMetrics
import android.view.animation.AnimationUtils
import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.click
import androidx.compose.ui.text.TextLayoutResult
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.captureScreenRoboImage
import de.finnbusse.betternotes.BuildConfig
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.app.UpkeepJob
import de.finnbusse.betternotes.core.Count
import de.finnbusse.betternotes.core.Meter
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.feature.editor.canvas.CanvasHarness
import de.finnbusse.betternotes.feature.editor.canvas.newNotebook
import de.finnbusse.betternotes.feature.editor.canvas.resetSettings
import de.finnbusse.betternotes.feature.editor.canvas.trace
import de.finnbusse.betternotes.feature.editor.canvas.waitUntil
import de.finnbusse.betternotes.feature.library.LibraryNavigator
import de.finnbusse.betternotes.feature.library.LibrarySection
import de.finnbusse.betternotes.feature.library.SettingsPage
import de.finnbusse.betternotes.feature.library.LibraryShell
import de.finnbusse.betternotes.feature.news.Version
import de.finnbusse.betternotes.testing.Devices
import de.finnbusse.betternotes.testing.TestApp
import de.finnbusse.betternotes.testing.testContainer
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.FrameMetricsBuilder
import org.robolectric.shadows.ShadowSystemClock
import java.io.File
import java.time.Duration

/** The hidden measuring page: how it is found, what it counts, and that there is nothing of it before (`measure*.png`). */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = Devices.PHONE)
class MeasuringTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val app: AppContainer = testContainer().also(::resetSettings)
    private val context: Context get() = compose.activity

    @After
    fun end() = app.measuring.stop()

    private fun isWatched() = Thread.getAllStackTraces().keys.any { it.name == "bn-measure" && it.isAlive }

    private fun showNews(dark: Boolean = false) {
        compose.setContent { TestApp(app, dark) { LibraryShell(nav = LibraryNavigator(LibrarySection.SETTINGS).apply { openSettings(SettingsPage.NEWS) }, onOpenDocument = { _, _ -> }) } }
        compose.waitForIdle()
    }

    /** The number of the version that is running, above what it brought. */
    private fun version() = compose.onNodeWithContentDescription(context.getString(de.finnbusse.betternotes.R.string.settings_version, Version.now.toString()))

    private fun openPage(dark: Boolean = false) {
        showNews(dark)
        repeat(7) { version().performTouchInput { click() } }
        compose.waitForIdle()
    }

    private fun switch() = compose.onAllNodes(isToggleable()).onLast()

    @Test
    fun sevenTapsOnTheVersionOpenIt() {
        showNews()
        version().assertHasNoClickAction()
        repeat(6) { version().performTouchInput { click() } }
        compose.waitForIdle()
        compose.onNodeWithText("Measuring").assertDoesNotExist()
        version().performTouchInput { click() }
        compose.waitForIdle()
        compose.onNodeWithText("Measuring").assertIsDisplayed()
        // Looking at the page measures nothing yet.
        assertNull(Meter.sink)
        assertFalse(isWatched())
    }

    @Test
    fun tapsWithPausesBetweenThemDoNot() {
        showNews()
        repeat(9) {
            version().performTouchInput { click() }
            compose.mainClock.advanceTimeBy(1_500)
        }
        compose.waitForIdle()
        compose.onNodeWithText("Measuring").assertDoesNotExist()
    }

    @Test
    fun theSwitchIsAllThereIs() {
        openPage()
        switch().performClick()
        compose.waitForIdle()
        switch().assertIsOn()
        assertSame(app.measuring.measurement, Meter.sink)
        assertTrue(isWatched())
        compose.onNodeWithText("While writing").assertExists()

        switch().performClick()
        compose.waitForIdle()
        assertNull(Meter.sink)
        waitUntil(message = "the thread has ended") { !isWatched() }
        // The numbers stay.
        compose.onNodeWithText("While writing").assertExists()
    }

    @Test
    fun itEndsAfterTwoHours() {
        app.measuring.start(compose.activity)
        ShadowSystemClock.advanceBy(Duration.ofMillis(Measuring.LIMIT_MS - 1))
        compose.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
        compose.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
        assertTrue(app.measuring.isOn.value)
        ShadowSystemClock.advanceBy(Duration.ofMillis(1))
        compose.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
        compose.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
        assertFalse(app.measuring.isOn.value)
        assertNull(Meter.sink)
    }

    @Test
    fun framesCountOnlyWhileInkAppears() {
        val harness = CanvasHarness(app, newNotebook(app).id, compose.activity)
        app.measuring.start(compose.activity)
        val measurement = app.measuring.measurement!!
        harness.stroke(trace(100f, 200f, 300f, 260f))
        val withInk = AnimationUtils.currentAnimationTimeMillis()
        measurement.ink(withInk - 12, withInk - 2)
        fun frame(began: Long, ms: Long) = measurement.frames.add(began * 1_000_000 + 300_000, ms * 1_000_000, graphics = 2_000_000, mayTake = 8_000_000)
        frame(withInk, 4)
        frame(withInk, 11)
        frame(withInk + 5_000, 40)
        assertEquals(2, measurement.frames.total.count)
        assertEquals(2, measurement.frames.graphics.count)
        assertEquals(1, measurement.frames.late)
        // And the window does tell about its frames, until the switch is off.
        val window = shadowOf(compose.activity.window)
        val told = FrameMetricsBuilder().setMetric(FrameMetrics.VSYNC_TIMESTAMP, withInk * 1_000_000).build()
        window.reportOnFrameMetricsAvailable(told)
        assertEquals(3, measurement.frames.total.count)
        app.measuring.stop()
        window.reportOnFrameMetricsAvailable(told)
        assertEquals(3, measurement.frames.total.count)
    }

    @Test
    fun whatTheCanvasDrawsIsCountedUntilTheSwitchIsOff() {
        val harness = CanvasHarness(app, newNotebook(app).id, compose.activity)
        harness.stroke(trace(100f, 200f, 300f, 260f))
        app.measuring.start(compose.activity)
        val measurement = app.measuring.measurement!!
        // Nothing draws the window of a test but the test.
        val screen = Canvas(Bitmap.createBitmap(harness.view.width, harness.view.height, Bitmap.Config.ARGB_8888))
        assertEquals(0, measurement.Result()[Count.DRAW_PAGES])
        harness.view.draw(screen)
        val once = measurement.Result()
        assertEquals(1, once[Count.DRAW_PAGES])
        assertEquals(1, once[Count.DRAW_OVERLAY])
        assertEquals(harness.view.width.toLong() * harness.view.height, once[Count.OVERLAY_PIXELS])
        waitUntil(message = "the tiles that were missing") { measurement.Result()[Count.TILE] > 0 }
        app.measuring.stop()
        harness.view.draw(screen)
        assertEquals(1, measurement.Result()[Count.DRAW_PAGES])
    }

    @Test
    fun theTextHoldsNumbersOnly() {
        val title = "Tagebuch von Anna"
        val doc = runBlocking { app.library.createDocument(DocumentType.NOTEBOOK, title) }
        app.serverBackup.saveAccount("https://cloud.example.org/dav", "anna", "Schulhefte", "geheim")
        app.measuring.start(compose.activity)
        val measurement = app.measuring.measurement!!
        for (job in listOf("COPY", "SERVER")) {
            measurement.job(job, begins = true)
            measurement.add(Count.SENT_BYTES, 1_200_000)
            measurement.job(job, begins = false)
        }
        val text = MeasuredText(context).share(measurement, 120f)
        for (secret in listOf(title, doc.id, "anna", "cloud.example.org", "Schulhefte", "geheim", app.context.filesDir.path)) {
            assertFalse(secret, text.contains(secret, ignoreCase = true))
        }
        assertTrue(text, "BetterNotes ${BuildConfig.VERSION_NAME}" in text && "120 Hz" in text)
        assertTrue(text, "Backup to the server: " in text && "Copy on the tablet: " in text)
    }

    @Test
    fun sharingAsksTheSystemWhereTo() {
        openPage()
        switch().performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Share as text").performScrollTo().performClick()
        val chooser = shadowOf(ApplicationProvider.getApplicationContext<Application>()).nextStartedActivity
        assertEquals(Intent.ACTION_CHOOSER, chooser.action)
        @Suppress("DEPRECATION")
        val send = chooser.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)!!
        assertEquals("text/plain", send.type)
        assertTrue(send.getStringExtra(Intent.EXTRA_TEXT)!!.startsWith("BetterNotes "))
    }

    @Test
    fun theBatteryCountsOnlyWithoutTheCharger() {
        var now = 0L
        val shadow = shadowOf(app.context.getSystemService(BatteryManager::class.java))
        fun holds(uAh: Int) = shadow.setIntProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER, uAh)
        shadow.setIsCharging(false)
        holds(8_000_000)
        val battery = Battery(app.context) { now }
        battery.start()
        now = 14 * 60_000L
        assertEquals(Battery.Use.TooShort, battery.use())
        now = 30 * 60_000L
        holds(7_700_000)
        assertEquals(Battery.Use.PerHour(600.0), battery.use())
        app.context.sendBroadcast(Intent(Intent.ACTION_POWER_CONNECTED))
        shadowOf(android.os.Looper.getMainLooper()).idle()
        now = 90 * 60_000L
        holds(8_100_000)
        assertEquals(Battery.Use.PerHour(600.0), battery.use())
        app.context.sendBroadcast(Intent(Intent.ACTION_POWER_DISCONNECTED))
        shadowOf(android.os.Looper.getMainLooper()).idle()
        now = 120 * 60_000L
        holds(8_000_000)
        assertEquals(Battery.Use.PerHour(400.0), battery.use())
        battery.stop()
        holds(Int.MIN_VALUE)
        assertEquals(Battery.Use.Unknown, Battery(app.context) { now }.use())
    }

    @Test
    fun aHistogramKnowsWhatMostStayedBelow() {
        val histogram = Histogram()
        assertNull(histogram.below(0.5))
        repeat(95) { histogram.add(4.0) }
        repeat(5) { histogram.add(20.0) }
        assertEquals(4.0, histogram.below(0.5)!!, 0.4)
        assertEquals(4.0, histogram.below(0.95)!!, 0.4)
        assertEquals(20.0, histogram.below(0.99)!!, 2.0)
        histogram.add(0.0)
        histogram.add(900.0)
        assertEquals(102, histogram.count)
    }

    @Test
    fun theKernelTellsWhatEachThreadTook() {
        val rest = "S 1 2 3 0 -1 4 5 6 7 8"
        assertEquals("bn-tiles-0" to 42L, ThreadTimes.parse("77 (bn-tiles-0) $rest 30 12 0 0 20 0 1 0"))
        assertEquals("a) b (c" to 3L, ThreadTimes.parse("77 (a) b (c) $rest 1 2 0 0"))
        assertNull(ThreadTimes.parse("77"))
        val self = File(app.context.cacheDir, "self")
        fun stat(path: String, name: String, ticks: Int) = File(self, path).apply { parentFile!!.mkdirs() }.writeText("1 ($name) $rest $ticks 0 0 0")
        stat("stat", "app", 100)
        stat("task/10/stat", "app", 40)
        stat("task/11/stat", "RenderThread", 20)
        stat("task/12/stat", "bn-tiles-0", 5)
        stat("task/13/stat", "bn-tiles-1", 5)
        stat("task/14/stat", "OkHttp", 10)
        val times = ThreadTimes.read(self, pid = 10)
        fun share(part: Part) = times[part.ordinal].toDouble() / times.sum()
        assertEquals(0.4, share(Part.MAIN), 0.001)
        assertEquals(0.2, share(Part.DRAWING), 0.001)
        assertEquals(0.1, share(Part.TILES), 0.001)
        // Threads that are gone have worked as well.
        assertEquals(0.3, share(Part.REST), 0.001)
    }

    /** Whoever measures has to know when it ends, and which number is which. */
    private fun assertNothingIsCutOff() {
        app.measuring.start(compose.activity)
        val measurement = app.measuring.measurement!!
        val now = AnimationUtils.currentAnimationTimeMillis()
        measurement.ink(now - 12, now - 2)
        for (ms in 3L..14L) measurement.frames.add(now * 1_000_000, ms * 1_000_000, graphics = 2_500_000, mayTake = 8_333_333)
        measurement.add(Count.LINE, 1_204)
        for (job in UpkeepJob.entries) {
            measurement.job(job.name, begins = true)
            measurement.add(Count.SENT_BYTES, 123_456_789)
            measurement.job(job.name, begins = false)
        }
        openPage()
        val texts = ArrayList<TextLayoutResult>()
        fun look(node: SemanticsNode) {
            node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(texts)
            node.children.forEach(::look)
        }
        // The page is a window of its own, above the settings.
        look(compose.onAllNodes(isRoot(), useUnmergedTree = true).fetchSemanticsNodes().last())
        val said = texts.map { it.layoutInput.text.text }
        for (line in MeasuredText(context).sections(measurement).flatMap { it.lines }) assertTrue(line.what, line.what in said)
        assertEquals(emptyList<String>(), texts.filter { it.didOverflowHeight || (0 until it.lineCount).any(it::isLineEllipsized) }.map { it.layoutInput.text.text })
    }

    @Test
    @Config(qualifiers = "de-w411dp-h891dp-port-420dpi")
    fun nothingIsCutOffOnAPhone() = assertNothingIsCutOff()

    @Test
    @Config(qualifiers = "de-w360dp-h740dp-port-xxhdpi", fontScale = 1.5f)
    fun nothingIsCutOffOnASmallPhoneWithLargeText() = assertNothingIsCutOff()

    @Test
    @Config(qualifiers = "de-w1280dp-h800dp-land-mdpi")
    fun nothingIsCutOffOnATablet() = assertNothingIsCutOff()

    private fun picture(name: String, dark: Boolean = false) {
        openPage(dark)
        switch().performClick()
        compose.waitForIdle()
        captureScreenRoboImage("build/outputs/roborazzi/$name.png")
    }

    @Test
    fun pictureLight() = picture("measure")

    @Test
    @Config(qualifiers = "de-w1280dp-h800dp-land-night-mdpi")
    fun pictureDarkOnATablet() = picture("measure_tablet_dark", dark = true)
}
