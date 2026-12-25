package de.finnbusse.betternotes.app

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.activity.BackEventCompat
import androidx.activity.ComponentActivity
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.navigation.NavHostController
import androidx.navigation.compose.rememberNavController
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.core.model.PageSpec
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.feature.editor.canvas.CanvasHostView
import de.finnbusse.betternotes.feature.editor.canvas.resetSettings
import de.finnbusse.betternotes.testing.Compositions
import de.finnbusse.betternotes.testing.RealInk
import de.finnbusse.betternotes.testing.TestApp
import de.finnbusse.betternotes.testing.testContainer
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/** What a page on its way out of a card and into it may never do: be in the way, get lost, or cost more than drawing. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "de-w1280dp-h800dp-land-mdpi")
class PageFlightTest : PageFlightTestBase(motion = 1f) {
    /** The page is still on its way: neither in its card nor where the editor has it. */
    private fun halfWay() {
        play(5)
        assertTrue("on its way", differs(shot(), before, card(NAME)) && host() != null)
    }

    private lateinit var before: Bitmap

    private fun start(library: Bitmap = shot()) {
        before = library
        compose.mainClock.autoAdvance = false
        tap(NAME)
    }

    @Test
    fun aPenThatTouchesOnTheWayWritesWhereItIs() {
        open(written = false)
        start()
        halfWay()
        settleUntil("the page is open") { host()?.controller?.slots?.firstOrNull()?.engine != null }
        val c = host()!!.controller
        val ps = c.slots[0]
        val onTheWay = shot()
        val from = 300f to 400f
        pen(MotionEvent.ACTION_DOWN, from.first, from.second)
        play(1)
        val landed = shot()
        for (i in 1..20) pen(MotionEvent.ACTION_MOVE, from.first + i * 10f, from.second)
        pen(MotionEvent.ACTION_UP, from.first + 200f, from.second)
        settle()
        val b = FloatArray(4)
        assertTrue(NativeEngine.pageContentBounds(ps.engine!!.handle, b))
        // the line lies where the pen was, with half the width of the pen around it
        assertEquals(from.first, c.toScreenX(ps, b[0]), 6f)
        assertEquals(from.first + 200f, c.toScreenX(ps, b[2]), 6f)
        assertEquals(from.second, c.toScreenY(ps, (b[1] + b[3]) / 2f), 3f)
        // and the editor was where it belongs in the frame after the touch
        val end = shot()
        val bar = Rect(0f, 100f, 280f, 700f)
        assertTrue("it was on its way", differs(onTheWay, end, bar))
        assertTrue("it is there at once", !differs(landed, end, bar))
    }

    @Test
    fun aPenThatTappedTheCardAndHoversOverItLetsThePageFly() {
        open()
        start()
        halfWay()
        pen(MotionEvent.ACTION_HOVER_ENTER, 500f, 500f)
        play(1)
        val hovering = shot()
        settle()
        assertTrue("it is still on its way", differs(hovering, shot(), Rect(0f, 100f, 280f, 700f)))
    }

    @Test
    fun aStrokeGoesOnWhereItIsWhenABackGestureIsTakenBack() = writeWhileOneGoesBack(andLeaves = false)

    @Test
    fun aStrokeIsKeptWhereItIsWhenOneLeaves() = writeWhileOneGoesBack(andLeaves = true)

    private fun writeWhileOneGoesBack(andLeaves: Boolean) {
        open(written = false)
        tap(NAME)
        settle()
        val c = host()!!.controller
        val ps = c.slots[0]
        val expected = floatArrayOf(c.toPageX(ps, 400f), c.toPageY(ps, 400f), c.toPageX(ps, 580f), c.toPageY(ps, 400f))
        compose.mainClock.autoAdvance = false
        pen(MotionEvent.ACTION_DOWN, 400f, 400f)
        var x = 400f
        fun write() {
            x += 10f
            pen(MotionEvent.ACTION_MOVE, x, 400f)
            play(1)
        }
        repeat(4) { write() }
        val dispatcher = compose.activity.onBackPressedDispatcher
        fun event(p: Float) = BackEventCompat(p * 200f, 400f, p, BackEventCompat.EDGE_LEFT)
        compose.runOnUiThread { dispatcher.dispatchOnBackStarted(event(0f)) }
        for (i in 1..8) {
            compose.runOnUiThread { dispatcher.dispatchOnBackProgressed(event(i / 12f)) }
            write()
        }
        compose.runOnUiThread { if (andLeaves) dispatcher.onBackPressed() else dispatcher.dispatchOnBackCancelled() }
        repeat(6) { write() }
        pen(MotionEvent.ACTION_UP, x, 400f)
        settle()
        assertEquals(andLeaves, host() == null)
        val page = runBlocking { app.pageStore.acquire(c.docId, ps.id) }
        try {
            assertEquals(1, NativeEngine.pageElementCount(page.handle, NativeEngine.KIND_STROKE))
            val b = FloatArray(4)
            assertTrue(NativeEngine.pageContentBounds(page.handle, b))
            for (i in 0..3) assertEquals("side $i of ${b.toList()}", expected[i], b[i], 4f)
        } finally {
            app.pageStore.release(page)
        }
    }

    @Test
    fun aTapReachesTheLibraryWhileThePageStillFliesHome() {
        open()
        tap(NAME)
        settle()
        compose.mainClock.autoAdvance = false
        back()
        play(4)
        assertNotNull("the editor is still seen", host())
        finger(card("Uni").center)
        settle()
        assertNull(host())
        assertTrue("the folder is open", shown("Analysis II") && shown("Skript Experimentalphysik"))
    }

    @Test
    fun nothingIsComposedForAFrame() {
        open()
        start()
        play(6)
        val opening = Compositions.during { play(8) }
        settle()
        compose.mainClock.autoAdvance = false
        back()
        play(6)
        val closing = Compositions.during { play(5) }
        for ((way, seen) in listOf("opening" to opening, "closing" to closing)) {
            assertEquals("$way\n$seen", 0, seen.of("core.ui.Flying") + seen.of("core.ui.Flying.<anonymous>"))
            assertEquals("$way\n$seen", 0, seen.of("core.ui.UnderFlights") + seen.of("feature.library.LibraryShell"))
        }
        assertEquals("$closing", 0, closing.of("feature.editor.EditorScreen") + closing.of("feature.editor.EditorScaffold"))
        settle() // a change of screens that is cut off with its window is still felt in the next one
    }

    @Test
    fun theCardHasItsPictureAgainWhateverHappensOnTheWay() {
        open()
        // there and back
        tap(NAME)
        settle()
        back()
        settle()
        val home = shot()
        assertTrue("the picture is in its card", inkIn(home, picture(NAME)) > 20)
        // turned back before it had arrived
        start(home)
        halfWay()
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        settle()
        assertNull(host())
        assertTrue("turned back", !differs(shot(), home, picture(NAME)))
        // touched on the way, then back
        start(home)
        halfWay()
        finger(Offset(500f, 500f))
        settle()
        back()
        settle()
        assertTrue("touched on the way", !differs(shot(), home, picture(NAME)))
    }

    /** Another tab was chosen in the editor: the page that flies home is the one that was seen last. */
    @Test
    fun itGoesHomeIntoTheCardOfTheNotebookThatWasSeenLast() {
        open()
        tap(OTHER)
        settle()
        runBlocking { app.library.openTab(app.library.observeDocuments().first().first { it.title == NAME }.id) }
        settleUntil("the tab") { shown(NAME) }
        tap(NAME)
        settle()
        compose.mainClock.autoAdvance = false
        back()
        val way = List(40) { play(1); shot() }
        settle()
        val library = shot()
        fun lastSeenAt(name: String) = picture(name).let { area -> way.indexOfLast { differs(it, library, area) } }
        val (home, other) = lastSeenAt(NAME) to lastSeenAt(OTHER)
        assertTrue("$home, $other", home > other + 2)
        assertTrue("and is there", inkIn(library, picture(NAME)) > 20)
    }

    @Test
    fun aBackGestureThatIsTakenBackLeavesTheEditorAsItWas() {
        open(written = false)
        tap(NAME)
        settle()
        compose.onAllNodesWithContentDescription("Werkzeugleiste einklappen (ziehen zum Verschieben)").onFirst().performClick()
        settle()
        val editor = shot()
        compose.mainClock.autoAdvance = false
        val dispatcher = compose.activity.onBackPressedDispatcher
        fun event(p: Float) = BackEventCompat(p * 200f, 400f, p, BackEventCompat.EDGE_LEFT)
        compose.runOnUiThread { dispatcher.dispatchOnBackStarted(event(0f)) }
        for (i in 1..8) {
            compose.runOnUiThread { dispatcher.dispatchOnBackProgressed(event(i / 12f)) }
            play(1)
        }
        // The page lies still until the library has read its cards from the database.
        settleUntil("the finger pulls the page") {
            play(1)
            differs(shot(), editor, Rect(0f, 0f, 1280f, 800f))
        }
        compose.runOnUiThread { dispatcher.dispatchOnBackCancelled() }
        settle()
        // the toolbar is still folded: nobody has left the editor
        assertTrue("as before", !differs(shot(), editor, Rect(0f, 0f, 1280f, 800f)))
        pen(MotionEvent.ACTION_DOWN, 700f, 400f)
        for (i in 1..10) pen(MotionEvent.ACTION_MOVE, 700f + i * 10f, 400f)
        pen(MotionEvent.ACTION_UP, 800f, 400f)
        settle()
        val ps = host()!!.controller.slots[0]
        assertEquals(1, NativeEngine.pageElementCount(ps.engine!!.handle, NativeEngine.KIND_STROKE))
    }
}

/** Where animations are switched off the page is there at once, in both directions. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "de-w1280dp-h800dp-land-mdpi")
class PageFlightWithoutMotionTest : PageFlightTestBase(motion = 0f) {
    @Test
    fun itIsThereAtOnce() {
        open()
        val library = shot()
        compose.mainClock.autoAdvance = false
        tap(NAME)
        play(3)
        val opened = shot()
        settle()
        val end = shot()
        val side = Rect(0f, 100f, 130f, 700f)
        assertTrue("the editor fills the window", !differs(opened, end, side) && differs(library, end, side))
        compose.mainClock.autoAdvance = false
        back()
        play(3)
        assertNull("the editor is gone", host())
        settle()
        assertTrue("the picture is in its card", inkIn(shot(), picture(NAME)) > 20)
    }
}

/** The library and the editor as the app has them, one frame at a time. */
abstract class PageFlightTestBase(motion: Float) {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>(object : MotionDurationScale {
        override val scaleFactor = motion
    })

    internal val app = testContainer()
    private lateinit var nav: NavHostController
    private var penDown = 0L

    @After
    fun tearDown() = app.db.close()

    protected val root: View get() = compose.activity.window.decorView

    /** A library with a folder and three notebooks; the page of [NAME] is written on, or empty. */
    protected fun open(written: Boolean = true) {
        resetSettings(app)
        runBlocking {
            app.settings.update { it.copy(stylusSeen = true) }
            val uni = app.library.createFolder("Uni", colorIndex = 6)
            app.library.createFolder("Analysis II", uni.id, colorIndex = 5)
            val blank = PageSpec(595f, 842f, PaperTemplate.BLANK, 0xFFFFFFFF.toInt())
            app.library.createDocument(DocumentType.NOTEBOOK, "Skript Experimentalphysik", uni.id, blank)
            for (name in listOf("Rezepte", NAME, OTHER)) {
                val doc = app.library.createDocument(DocumentType.NOTEBOOK, name, spec = blank)
                if (written && name == NAME) RealInk.fill(app, doc.id, app.pages.getFirstPage(doc.id)!!.id)
            }
        }
        compose.setContent {
            TestApp(app) {
                nav = rememberNavController()
                AppNavHost(nav, importPdfUri = null, onImportHandled = {})
            }
        }
        settleUntil("the library") { shown(NAME) }
        settle()
    }

    /** Frames of 16 ms, for Compose and for everything else. */
    protected fun play(frames: Int) = repeat(frames) {
        compose.mainClock.advanceTimeByFrame()
        ShadowLooper.idleMainLooper(16, TimeUnit.MILLISECONDS)
        Thread.sleep(4)
    }

    protected fun settle(rounds: Int = 16) {
        compose.mainClock.autoAdvance = true
        repeat(rounds) {
            compose.waitForIdle()
            Thread.sleep(30)
            ShadowLooper.idleMainLooper(40, TimeUnit.MILLISECONDS)
        }
        compose.waitForIdle()
    }

    protected fun settleUntil(message: String, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + 20_000
        while (!condition()) {
            if (System.currentTimeMillis() > end) fail("timed out waiting for $message")
            Thread.sleep(10)
            ShadowLooper.idleMainLooper(1, TimeUnit.MILLISECONDS)
        }
    }

    protected fun tap(name: String) = compose.onAllNodesWithText(name).onFirst().performClick()
    protected fun back() = compose.onAllNodesWithContentDescription("Zurück").onFirst().performClick()
    protected fun shown(name: String) = compose.onAllNodesWithText(name).fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()

    /** The card of a notebook or folder, and the picture in the upper part of it. */
    protected fun card(name: String): Rect = compose.onAllNodesWithText(name).fetchSemanticsNodes().first().boundsInRoot
    protected fun picture(name: String): Rect = card(name).let { Rect(it.left + 12f, it.top + 12f, it.right - 12f, it.top + it.width / 1.6f) }

    internal fun host(): CanvasHostView? {
        fun find(v: View): CanvasHostView? = when (v) {
            is CanvasHostView -> v
            is ViewGroup -> (0 until v.childCount).firstNotNullOfOrNull { find(v.getChildAt(it)) }
            else -> null
        }
        return find(root)
    }

    /** The pen at a place of the window. */
    protected fun pen(action: Int, x: Float, y: Float) {
        val now = SystemClock.uptimeMillis()
        if (action == MotionEvent.ACTION_DOWN) penDown = now
        val props = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_STYLUS })
        val coords = arrayOf(MotionEvent.PointerCoords().apply { this.x = x; this.y = y; pressure = 0.6f })
        val hovers = action == MotionEvent.ACTION_HOVER_ENTER
        val event = MotionEvent.obtain(if (hovers) now else penDown, now, action, 1, props, coords, 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_STYLUS or InputDevice.SOURCE_TOUCHSCREEN, 0)
        compose.runOnUiThread { if (hovers) root.dispatchGenericMotionEvent(event) else root.dispatchTouchEvent(event) }
        ShadowLooper.idleMainLooper(8, TimeUnit.MILLISECONDS)
    }

    /** A finger taps a place of the window. */
    protected fun finger(at: Offset) {
        val t = SystemClock.uptimeMillis()
        root.dispatchTouchEvent(MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, at.x, at.y, 0))
        play(1)
        root.dispatchTouchEvent(MotionEvent.obtain(t, t + 16, MotionEvent.ACTION_UP, at.x, at.y, 0))
    }

    protected fun shot(): Bitmap = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888).also { compose.runOnUiThread { root.draw(Canvas(it)) } }

    protected fun differs(a: Bitmap, b: Bitmap, area: Rect): Boolean {
        var n = 0
        for (y in area.top.toInt() until area.bottom.toInt()) for (x in area.left.toInt() until area.right.toInt()) if (far(a.getPixel(x, y), b.getPixel(x, y))) n++
        return n > area.width * area.height / 500
    }

    private fun far(a: Int, b: Int) = (0..16 step 8).any { abs((a shr it and 0xFF) - (b shr it and 0xFF)) > 24 }

    protected fun inkIn(b: Bitmap, area: Rect): Int {
        var n = 0
        for (y in area.top.toInt() until area.bottom.toInt()) for (x in area.left.toInt() until area.right.toInt()) if (b.getPixel(x, y) and 0xFF < 100) n++
        return n
    }

    protected companion object {
        const val NAME = "Biologie"
        const val OTHER = "Tagebuch"
    }
}
