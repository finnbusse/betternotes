package de.finnbusse.betternotes.core.ui

import android.graphics.Bitmap
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.TouchInjectionScope
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogWindowProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.testing.TestApp
import de.finnbusse.betternotes.testing.testContainer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The movements of docs/DESIGN.md, "Motion", frame by frame. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "de-w640dp-h480dp-land-mdpi")
class MotionTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private fun frame() {
        compose.mainClock.advanceTimeByFrame()
        compose.waitForIdle()
    }

    private fun count(text: String) = compose.onAllNodesWithText(text).fetchSemanticsNodes(false).size

    /** Red is the first level and stands on the left, blue the second one, on the right. */
    private class Seen(val red: Int, val blue: Int, val firstBlue: Int)

    private fun seen(): Seen {
        val bmp = compose.onNodeWithTag("steps").captureToImage().asAndroidBitmap().copy(Bitmap.Config.ARGB_8888, false)
        val px = IntArray(bmp.width * bmp.height).also { bmp.getPixels(it, 0, bmp.width, 0, 0, bmp.width, bmp.height) }
        // on white: the more of a colour, the less of the others
        fun red(c: Int) = (c shr 16 and 255) - (c and 255) > 8
        fun blue(c: Int) = (c and 255) - (c shr 16 and 255) > 8
        return Seen(px.count(::red), px.count(::blue), px.indices.filter { blue(px[it]) }.minOfOrNull { it % bmp.width } ?: -1)
    }

    @Test
    fun theOldLevelIsGoneBeforeTheNewOneComesFromTheSide() {
        var level by mutableStateOf(0)
        var bodies = 0
        val app = testContainer()
        compose.setContent {
            TestApp(app) {
                Box(Modifier.size(400.dp, 200.dp).background(Color.White).testTag("steps")) {
                    StepContent(level, Modifier.fillMaxSize(), depth = { it }) { l ->
                        SideEffect { bodies++ }
                        Box(Modifier.fillMaxSize()) { Box(Modifier.size(200.dp, 200.dp).background(if (l == 0) Color.Red else Color.Blue)) }
                    }
                }
            }
        }
        compose.waitForIdle()
        assertTrue(seen().red > 0)
        compose.mainClock.autoAdvance = false

        fun change(to: Int): List<Seen> {
            bodies = 0
            compose.runOnUiThread { level = to }
            val seen = List(40) { frame(); seen() }
            assertTrue("each level once, not once per frame: $bodies", bodies <= 2)
            return seen
        }
        val deeper = change(1)
        assertTrue("never two on top of each other", deeper.none { it.red > 0 && it.blue > 0 })
        assertTrue("the old one goes softly", deeper.first().red > 0)
        val coming = deeper.first { it.blue > 0 }
        assertTrue("from the right: ${coming.firstBlue}", coming.firstBlue > 0)
        assertEquals("on its place", 0, deeper.last().firstBlue)

        val back = change(0)
        assertTrue("never two on top of each other", back.none { it.red > 0 && it.blue > 0 })
        assertTrue("back to where it came from", back.filter { it.blue > 0 }.last().firstBlue > 0)
        assertTrue(back.last().red > 0)
    }

    /** Also when it comes back before it was gone; and where nothing new lies, nothing old is touched. */
    @Test
    fun whatWasAskedForLastGetsTheTouches() {
        var level by mutableStateOf(0)
        val touched = ArrayList<Int>()
        val app = testContainer()
        compose.setContent {
            TestApp(app) {
                Box(Modifier.size(400.dp, 200.dp).testTag("steps")) {
                    // The second level leaves the right half free.
                    StepContent(level, Modifier.fillMaxSize(), depth = { it }) { l ->
                        Box(Modifier.size(if (l == 0) 400.dp else 200.dp, 200.dp).clickable { touched += l })
                    }
                }
            }
        }
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        fun tap(x: Float): List<Int> {
            touched.clear()
            compose.onNodeWithTag("steps").performTouchInput { click(Offset(x, 100f)) }
            return touched.toList()
        }
        assertEquals(listOf(0), tap(300f))
        fun ask(to: Int) {
            compose.runOnUiThread { level = to }
            // The next frame is the first one that knows of it.
            compose.waitForIdle()
        }
        ask(1)
        repeat(3) {
            frame()
            assertEquals("frame $it", listOf(1), tap(100f))
            assertEquals("the one that goes is no longer there", emptyList<Int>(), tap(300f))
        }
        ask(0)
        repeat(40) {
            frame()
            assertEquals("frame $it", listOf(0), tap(100f))
            assertEquals("frame $it", listOf(0), tap(300f))
        }
    }

    @OptIn(ExperimentalMaterial3Api::class)
    @Test
    fun aSheetSlidesOutAfterItWasClosedAndIsInNobodysWay() {
        var open by mutableStateOf<String?>(null)
        var window: android.view.Window? = null
        val app = testContainer()
        compose.setContent {
            TestApp(app) {
                Box(Modifier.fillMaxSize())
                SheetHost(open, which = { it.substringBefore(' ') }) { name ->
                    if (name == "dialog") Text(name) else ModalBottomSheet(
                        onDismissRequest = { open = null },
                        sheetState = rememberLeavingSheetState(dismissible = name != "busy"),
                    ) {
                        LeavingSheetLetsTouchesThrough()
                        window = (LocalView.current.parent as? DialogWindowProvider)?.window
                        Text(name, Modifier.fillMaxWidth().height(200.dp))
                    }
                }
            }
        }
        fun touchable() = window!!.attributes.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE == 0
        fun top(name: String) = compose.onNodeWithText(name).fetchSemanticsNode().boundsInRoot.top

        open = "paper"
        compose.waitForIdle()
        assertNotNull(window)
        assertTrue(touchable())
        val up = top("paper")
        assertTrue("$up", up in 100f..300f)
        compose.mainClock.autoAdvance = false
        compose.runOnUiThread { open = null }
        repeat(3) { frame() }
        assertEquals("still sliding out", 1, count("paper"))
        assertFalse("touches go to what lies under it", touchable())
        repeat(40) { frame() }
        assertEquals(0, count("paper"))

        // another one is opened while it leaves
        compose.mainClock.autoAdvance = true
        open = "paper"
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        compose.runOnUiThread { open = null }
        repeat(3) { frame() }
        compose.runOnUiThread { open = "sticker" }
        repeat(40) { frame() }
        assertEquals(1, count("sticker"))
        assertEquals(0, count("paper"))
        assertTrue(touchable())
        assertEquals("it is all the way up", up, top("sticker"), 0.5f)

        // the same one again: a new one comes while the old one goes on leaving
        compose.runOnUiThread { open = null }
        repeat(4) { frame() }
        compose.runOnUiThread { open = "sticker" }
        repeat(2) { frame() }
        assertEquals(2, count("sticker"))
        assertTrue(touchable())
        repeat(40) { frame() }
        assertEquals("it is all the way up", up, top("sticker"), 0.5f)

        // it says something else, then another one is wanted instead of it
        compose.runOnUiThread { open = "sticker 2" }
        repeat(2) { frame() }
        assertEquals(1, count("sticker 2"))
        assertEquals("the same sheet", up, top("sticker 2"), 0.5f)
        compose.runOnUiThread { open = "paper" }
        repeat(4) { frame() }
        assertEquals("it leaves like any other", listOf(1, 1), listOf(count("sticker 2"), count("paper")))
        assertTrue(top("sticker 2") > up)
        repeat(40) { frame() }
        assertEquals(listOf(0, 1), listOf(count("sticker 2"), count("paper")))
        assertEquals("it is all the way up", up, top("paper"), 0.5f)

        // one that cannot be swiped away leaves when its work is done, and what is no sheet goes at once
        compose.mainClock.autoAdvance = true
        open = null
        compose.waitForIdle()
        for (name in listOf("busy", "dialog")) {
            open = name
            compose.waitForIdle()
            assertEquals(1, count(name))
            if (name == "busy") assertEquals("to be seen", up, top(name), 0.5f)
            open = null
            compose.waitForIdle()
            assertEquals(0, count(name))
        }
    }

    /** Pulled down it is closed when it falls: not while the finger still has it, and not when it was thrown up again. */
    @OptIn(ExperimentalMaterial3Api::class)
    @Test
    fun aSheetIsClosedWhenItFallsAndNotUnderAFinger() {
        var open by mutableStateOf<Unit?>(Unit)
        var closed = 0
        val app = testContainer()
        compose.setContent {
            TestApp(app) {
                SheetHost(open) {
                    ModalBottomSheet(
                        onDismissRequest = {},
                        modifier = Modifier.heldSheet(),
                        sheetState = rememberLeavingSheetState {
                            closed++
                            open = null
                        },
                    ) { Text("paper", Modifier.fillMaxWidth().height(260.dp)) }
                }
            }
        }
        compose.waitForIdle()
        fun top() = compose.onNodeWithText("paper").fetchSemanticsNode().boundsInRoot.top
        fun finger(block: TouchInjectionScope.() -> Unit) = compose.onAllNodes(isRoot()).onLast().performTouchInput(block)
        val up = top()
        compose.mainClock.autoAdvance = false
        fun pull(by: Float) = repeat(10) {
            finger { moveBy(Offset(0f, by / 10f)) }
            frame()
        }

        finger { down(Offset(320f, up - 20f)) }
        pull(260f)
        repeat(10) { frame() }
        assertTrue("most of it is down: $up, ${top()}", top() > up + 200f)
        assertEquals("the finger has it", 0, closed)
        pull(-60f)
        finger { up() }
        repeat(40) { frame() }
        assertEquals("up again", up, top(), 0.5f)
        assertEquals(0, closed)

        finger { down(Offset(320f, up - 20f)) }
        pull(200f)
        finger { up() }
        repeat(6) { frame() }
        assertEquals("let go, it falls", 1, closed)
        assertTrue(top() > up + 150f)
        repeat(40) { frame() }
        assertEquals(0, count("paper"))
        assertEquals("once", 1, closed)
    }

    @Test
    fun whatStaysInAListStaysThere() {
        var order by mutableStateOf(listOf("a", "b", "c", "d"))
        val app = testContainer()
        compose.setContent {
            TestApp(app) {
                Column {
                    LazyRow { items(order, key = { it }) { Text(it, moving(Modifier.size(60.dp))) } }
                    LazyVerticalGrid(GridCells.Fixed(2)) { items(order, key = { it }) { Text(it + it, moving(Modifier.size(60.dp))) } }
                }
            }
        }
        order = listOf("d", "a", "c")
        compose.waitForIdle()
        assertEquals(listOf(1, 0, 1), listOf(count("dd"), count("bb"), count("d")))
    }
}
