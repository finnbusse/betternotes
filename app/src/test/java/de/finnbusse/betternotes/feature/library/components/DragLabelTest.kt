package de.finnbusse.betternotes.feature.library.components

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.data.db.DocumentEntity
import de.finnbusse.betternotes.core.data.db.FolderEntity
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.feature.library.DragPayload
import de.finnbusse.betternotes.feature.library.DragSource
import de.finnbusse.betternotes.feature.library.DropMouth
import de.finnbusse.betternotes.feature.library.LibraryDragState
import de.finnbusse.betternotes.feature.library.dragScroll
import de.finnbusse.betternotes.feature.library.folderDropTarget
import de.finnbusse.betternotes.feature.library.spot
import de.finnbusse.betternotes.testing.TestApp
import de.finnbusse.betternotes.testing.testContainer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The picture of what is dragged, pixel by pixel: a red sheet, taken from a list with a blue folder in it. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w800dp-h600dp-land-mdpi")
class DragLabelTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private fun sheet(id: String, color: Color, modifiedAt: Long) =
        DocumentEntity(id, null, DocumentType.NOTEBOOK, id, 0, modifiedAt, 0, null, defaultPaperColor = color.toArgb())

    private val red = sheet("red", Color.Red, modifiedAt = 1)
    private val white = sheet("white", Color.White, modifiedAt = 2)
    private val state = LibraryDragState(onDrop = { _, _ -> })
    private val source = DragSource(12.dp, widthPx = 320)
    private val mouth = DropMouth()

    private val list = Rect(100f, 100f, 700f, 500f)
    private val folder = Rect(120f, 300f, 188f, 348f)
    private var papers by mutableStateOf(listOf(white))

    /** The card lies at [card] in the window; the list shows as much of it as it can. */
    private fun show(card: Rect) {
        val app = testContainer()
        compose.setContent {
            TestApp(app) {
                Box(Modifier.fillMaxSize().background(Color.White)) {
                    Box(Modifier.offset(list.left.dp, list.top.dp).size(list.width.dp, list.height.dp).clipToBounds().dragScroll(state, rememberScrollState())) {
                        fun at(place: Rect) = Modifier.offset((place.left - list.left).dp, (place.top - list.top).dp).size(place.width.dp, place.height.dp)
                        Box(at(card).spot(source.picture)) {
                            if (!state.isAway(red.id)) DocumentPreview(red, Modifier.fillMaxSize())
                        }
                        FolderPicture(FolderEntity("folder", null, "Blau", 6, 0, 0), papers, at(folder).folderDropTarget(state, "folder", mouth), radius = 6.dp, mouth = mouth)
                    }
                    DragLabel(state)
                }
            }
        }
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
    }

    private fun frame() {
        compose.mainClock.advanceTimeByFrame()
        compose.waitForIdle()
    }

    /** How many pixels of [place] are red. */
    private fun red(place: Rect): Int {
        val bmp = compose.onRoot().captureToImage().asAndroidBitmap().copy(Bitmap.Config.ARGB_8888, false)
        val px = IntArray(place.width.toInt() * place.height.toInt())
        bmp.getPixels(px, 0, place.width.toInt(), place.left.toInt(), place.top.toInt(), place.width.toInt(), place.height.toInt())
        return px.count { (it shr 16 and 255) - maxOf(it shr 8 and 255, it and 255) > 100 }
    }

    private val above = Rect(0f, 0f, 800f, list.top)

    private fun take(at: Offset, to: Offset) {
        compose.runOnUiThread { state.start(DragPayload(setOf(red.id), setOf(null), listOf(red)), at, source) }
        repeat(10) {
            compose.runOnUiThread { state.moveBy((to - at) / 10f) }
            frame()
        }
        repeat(20) { frame() }
    }

    private fun letGo() = compose.runOnUiThread { state.end() }

    @Test
    fun itComesOutFromUnderTheEdgeOfTheListAndGoesBackUnderIt() {
        show(card = Rect(300f, 40f, 490f, 171f))
        assertEquals("on its card", 0, red(above))
        compose.runOnUiThread { state.start(DragPayload(setOf(red.id), setOf(null), listOf(red)), Offset(400f, 150f), source) }
        val out = List(12) {
            frame()
            red(above)
        }
        assertTrue("not all at once: $out", out[0] < 1500 && out.zipWithNext { a, b -> b - a }.max() < 3500)
        repeat(20) { frame() }
        val held = red(above)
        assertTrue("all of it is in the hand: $held", held > 3500)
        letGo()
        val back = List(40) {
            frame()
            red(above)
        }
        assertEquals("under the edge again", 0, back.last())
        assertTrue("and not all at once: $held, $back", (listOf(held) + back).zipWithNext { a, b -> a - b }.max() < held / 2)
        assertNull(state.carried)
        assertTrue("the card is itself again", red(list) > 10_000)
    }

    @Test
    fun homeOutOfSightItIsGoneBehindTheEdge() {
        show(card = Rect(300f, -400f, 490f, -269f))
        take(Offset(400f, 150f), Offset(500f, 400f))
        assertTrue(red(list) > 5000)
        letGo()
        repeat(40) {
            frame()
            assertEquals("never on what is above the list, frame $it", 0, red(above))
        }
        assertEquals(0, red(list))
        assertNull(state.carried)
    }

    @Test
    fun paperGoesIntoThePocketFromAbove() {
        show(card = Rect(480f, 120f, 670f, 251f))
        // Over the folder's row, a long way beside its picture: the drop target is the row there.
        take(Offset(560f, 200f), Offset(folder.right - 2f, folder.center.y))
        assertNotNull(state.hovered)
        val rim = mouth.flap.box()!!.top
        val below = Rect(0f, rim + 3f, 800f, 600f)
        assertEquals("held over it", 0, red(below))
        letGo()
        val way = List(40) {
            frame()
            assertEquals("neither in front of the pocket nor beside it, frame $it", 0, red(below))
            red(Rect(0f, 0f, 800f, rim))
        }
        assertTrue("it went in: $way", way.first() > 500 && way.last() == 0)
    }

    @Test
    fun whatIsStillFlyingGoesWithTheListItFliesIn() {
        show(card = Rect(480f, 120f, 670f, 251f))
        take(Offset(560f, 200f), Offset(300f, 450f))
        compose.runOnUiThread(state::leaveList)
        repeat(5) { frame() }
        assertNotNull("the finger holds it whatever is shown", state.payload)
        letGo()
        frame()
        assertTrue(red(list) > 5000)
        compose.runOnUiThread(state::leaveList)
        repeat(4) { frame() }
        assertEquals("gone as quickly as the list", 0, red(Rect(0f, 0f, 480f, 600f)))
        repeat(30) { frame() }
        assertNull(state.carried)
    }

    @Test
    fun aFolderOpensForItsFirstSheetWithoutComposing() {
        papers = emptyList()
        show(card = Rect(480f, 120f, 670f, 251f))
        val flat = mouth.flap.box()!!.top
        fun count() = Recomposer.runningRecomposers.value.sumOf { it.changeCount }
        papers = listOf(red)
        frame()
        val before = count()
        repeat(40) { frame() }
        assertTrue("the pocket went down", mouth.flap.box()!!.top > flat + 5f)
        assertTrue("${count() - before} changes", count() - before <= 2)
        assertTrue("and the sheet looks out", red(folder) > 50)
    }
}
