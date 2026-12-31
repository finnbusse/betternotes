package de.finnbusse.betternotes.feature.editor

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.core.model.ElementJson
import de.finnbusse.betternotes.core.model.ImagePayload
import de.finnbusse.betternotes.core.model.PageSpec
import de.finnbusse.betternotes.core.model.PaperColors
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.feature.editor.canvas.Affine
import de.finnbusse.betternotes.feature.editor.canvas.CanvasEditorController
import de.finnbusse.betternotes.feature.editor.canvas.CanvasHostView
import de.finnbusse.betternotes.feature.editor.canvas.saveForInspection
import de.finnbusse.betternotes.feature.pdf.DefaultDocumentExporter
import de.finnbusse.betternotes.feature.pdf.ExportFormat
import de.finnbusse.betternotes.feature.pdf.ExportRequest
import de.finnbusse.betternotes.feature.pdf.ExportResult
import de.finnbusse.betternotes.testing.Backdrops
import de.finnbusse.betternotes.testing.Compositions
import de.finnbusse.betternotes.testing.Devices
import de.finnbusse.betternotes.testing.RealInk
import java.time.Duration
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowChoreographer

/** What is selected is pulled from one half into the other. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "de-${Devices.TABLET}")
internal class SplitSelectionE2ETest : SplitMotionBase() {
    /** A green picture with a line below it, 100 x 80 pt, on the first page of "Mechanik". */
    private fun fill() {
        Backdrops.save(app, a.id, "bild.png", Bitmap.createBitmap(50, 30, Bitmap.Config.ARGB_8888).apply { eraseColor(GREEN) })
        RealInk.fill(app, a.id, runBlocking { app.pages.getFirstPage(a.id)!!.id }) { page ->
            val payload = ElementJson.encodeToString(ImagePayload.serializer(), ImagePayload(asset = "bild.png"))
            assertTrue(NativeEngine.elementAdd(page, NativeEngine.KIND_IMAGE, floatArrayOf(1f, 0f, 0f, 1f, 100f, 300f), 100f, 60f, payload, 5_000L) != 0L)
            RealInk.line(page, NativeEngine.BRUSH_FELT, 0xFF1F1F1F.toInt(), 3f, 100f, 378f, 200f, 378f)
        }
    }

    private val CanvasEditorController.sel get() = selectionState

    private fun two(second: () -> String = { b.id }, dark: Boolean = false, more: () -> Unit = {}) {
        open(SplitViewState(), dark = dark) { fill(); more() }
        act { open(second()) }
        rest()
    }

    /** All of the page shown in [view] is selected, and the finger has hold of the middle of it. */
    private fun take(view: CanvasHostView): Offset {
        val c = view.controller
        compose.runOnUiThread { c.selectAllOnCurrentPage() }
        rest()
        val ps = c.sel.slot!!
        val at = placeOf(view).topLeft + Offset(c.toScreenX(ps, (c.sel.bounds[0] + c.sel.bounds[2]) / 2), c.toScreenY(ps, (c.sel.bounds[1] + c.sel.bounds[3]) / 2))
        // otherwise a frame that is asked for comes at once, and what flies is there before the first one
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        finger = at
        touch(MotionEvent.ACTION_DOWN, at.x, at.y)
        return at
    }

    @After
    fun time() = ShadowChoreographer.setPaused(false)

    private var finger = Offset.Zero

    /** So far a finger goes until it is no tap any more; what it takes hold of does not make up for that. */
    private val grip get() = Offset(slop, 0f)

    /** Time goes on by [count] frames, for the views and for Compose. Nothing waits for rest: as long as something is pulled there may be none. */
    private fun frames(count: Int) = repeat(count) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
        compose.mainClock.advanceTimeByFrame()
    }

    /** The finger goes to [to], with a frame after every step. */
    private fun pull(to: Offset, steps: Int = 16, each: () -> Unit = {}) {
        val from = finger
        for (i in 1..steps) {
            finger = from + (to - from) * (i / steps.toFloat())
            touch(MotionEvent.ACTION_MOVE, finger.x, finger.y)
            frames(1)
            each()
        }
    }

    private fun letGo() = touch(MotionEvent.ACTION_UP, finger.x, finger.y)

    /** Where the finger is in the window when the middle of what it pulls is at ([x], [y]) (pt) of the page [index] shown in [view]. */
    private fun point(view: View, x: Float, y: Float, index: Int = 0): Offset {
        val c = (view as CanvasHostView).controller
        return placeOf(view).topLeft + Offset(c.toScreenX(c.slots[index], x), c.toScreenY(c.slots[index], y)) + grip
    }

    private fun framesUntil(message: String, there: () -> Boolean) {
        val end = System.nanoTime() + 20_000_000_000
        while (!there()) {
            assertTrue(message, System.nanoTime() < end)
            frames(1)
            Thread.sleep(2)
        }
    }

    private fun arrived() {
        framesUntil("it has arrived") { canvases().none { it.controller.travel.isSeen || it.controller.makeRoom.isBusy } }
        frames(40)
        ShadowChoreographer.setPaused(false)
        // a frame that was asked for before comes only with the time, and nothing rests until then
        frames(2)
        rest()
    }

    private fun counts() = canvases().map { view -> view.controller.slots.map { NativeEngine.pageElementCount(view.controller.loadNow(it)!!.handle, NativeEngine.KIND_ALL) } }

    /** Where the picture is seen: left, top, right, bottom of its pixels in the window, and how many. */
    private fun green(bmp: Bitmap = photo()): IntArray {
        val row = IntArray(bmp.width)
        val out = intArrayOf(Int.MAX_VALUE, Int.MAX_VALUE, -1, -1, 0)
        for (y in 0 until bmp.height) {
            bmp.getPixels(row, 0, bmp.width, 0, y, bmp.width, 1)
            for (x in row.indices) {
                if (abs((row[x] shr 16 and 0xFF) - (GREEN shr 16 and 0xFF)) > 12 || abs((row[x] shr 8 and 0xFF) - (GREEN shr 8 and 0xFF)) > 12 || abs((row[x] and 0xFF) - (GREEN and 0xFF)) > 12) continue
                out[0] = minOf(out[0], x); out[1] = minOf(out[1], y); out[2] = maxOf(out[2], x + 1); out[3] = maxOf(out[3], y + 1); out[4]++
            }
        }
        return out
    }

    private fun messages(text: String) = compose.onAllNodes(hasText(text)).fetchSemanticsNodes().size

    @Test
    fun intoAnotherNotebookGoesACopyWithItsPictures() {
        two()
        val (left, right) = canvases()
        // one can see that it takes the size of the half it comes to
        compose.runOnUiThread { right.controller.run { viewport.zoomTo(viewport.scale * 1.6f, viewport.focusX, viewport.focusY); onViewportChanged(); onViewportSettled() } }
        rest()
        val from = take(left)
        pull(from + grip, steps = 2)
        assertTrue("it hangs on the finger", left.controller.sel.transforming)
        assertFalse(split.secondActive)
        val small = 100f * left.controller.viewport.scale
        val large = 100f * right.controller.viewport.scale
        assertTrue("$small and $large", large > 1.4f * small)
        val alone = green()
        assertEquals(small, (alone[2] - alone[0]).toFloat(), 3f)
        // the bar of the selection has gone, and the half is the one that is used
        frames(30)
        val ran = Compositions.during {
            // over the gap between the halves: all of it is there in every frame, and in one piece
            pull(Offset(placeOf(left).right + 6f, from.y), steps = 20) {
                val now = green()
                assertEquals("in one piece at ${finger.x}", (now[2] - now[0]) * (now[3] - now[1]).toFloat(), now[4].toFloat(), now[4] * 0.06f)
                assertEquals("as large as it was", alone[4].toFloat(), now[4].toFloat(), alone[4] * 0.1f)
            }
            pull(point(right, 330f, 420f), steps = 12)
        }
        assertEquals("nothing is composed", "", ran.toString())
        assertSame(right.controller, left.controller.travel.over)
        frames(40)
        val both = green()
        assertEquals("the original is at its place, and the copy as large as it will be", (small * small + large * large) * 0.6f, both[4].toFloat(), both[4] * 0.06f)
        assertEquals("nothing has come there yet", listOf(listOf(2), listOf(0)), counts())
        letGo()
        arrived()
        assertEquals("one here, one there", listOf(listOf(2), listOf(2)), counts())
        assertNull("the original is not selected any more", left.controller.sel.slot)
        assertEquals("the copy is", 2, right.controller.selection.value?.count)
        assertTrue("and its half is the one that is used", split.secondActive)
        assertEquals(1, messages("Kopie in Vokabeln"))
        val b = right.controller.sel.bounds
        // the finger holds the same place of it, which is farther from the middle now
        val grown = slop / right.controller.viewport.scale - slop / left.controller.viewport.scale
        assertArrayEquals("where it was let go", floatArrayOf(330f + grown, 420f), floatArrayOf((b[0] + b[2]) / 2, (b[1] + b[3]) / 2), 1f)
        assertEquals("as large in pt as the original", left.controller.slots[0].boxes[0].bounds.let { it[2] - it[0] }, right.controller.slots[0].boxes[0].bounds.let { it[2] - it[0] }, 0.01f)
        val file = app.files.assetFile(right.controller.docId, "bild.png")
        assertTrue("the picture is a file of that notebook", file.isFile && file.readBytes().contentEquals(app.files.assetFile(left.controller.docId, "bild.png").readBytes()))
        val shown = green()
        assertEquals("both are seen", both[4].toFloat(), shown[4].toFloat(), both[4] * 0.06f)
        runBlocking { app.pageStore.flushAll() }
        val export = runBlocking { DefaultDocumentExporter(app).export(ExportRequest(right.controller.docId, null, ExportFormat.PNG)) {} } as ExportResult.Success
        val exported = green(BitmapFactory.decodeFile(export.file.path))
        assertTrue("and in what leaves the app: ${exported[4]}", exported[4] > 5_000)

        compose.onNodeWithContentDescription(text(R.string.action_undo)).performClick()
        rest()
        assertEquals("undo there takes the copy", listOf(listOf(2), listOf(0)), counts())
        assertFalse(left.controller.canUndo.value)
        compose.onNodeWithContentDescription(text(R.string.action_redo)).performClick()
        rest()
        assertEquals(listOf(listOf(2), listOf(2)), counts())
    }

    @Test
    fun inTheSameNotebookItMoves() {
        two(second = { a.id }) { runBlocking { app.pages.addPage(a.id) } }
        val (left, right) = canvases()
        compose.runOnUiThread { right.controller.scrollToPage(1, animate = false) }
        rest()
        val from = take(left)
        pull(from + grip, steps = 2)
        pull(point(right, 300f, 200f, 1), steps = 20) { assertTrue("seen at ${finger.x}", green()[4] > 0) }
        val picture = green()
        assertEquals("only what hangs on the finger", 6000f * right.controller.viewport.scale * right.controller.viewport.scale, picture[4].toFloat(), picture[4] * 0.08f)
        letGo()
        arrived()
        assertEquals(listOf(listOf(0, 2), listOf(0, 2)), counts())
        assertNull(left.controller.sel.slot)
        assertSame(right.controller.slots[1], right.controller.sel.slot)
        assertTrue(split.secondActive)
        assertEquals("nothing to say: one sees it", 0, messages("Kopie in Mechanik"))
        compose.onNodeWithContentDescription("Jetzt auf Seite 2").assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.LiveRegion))
        compose.onNodeWithContentDescription(text(R.string.action_undo)).performClick()
        arrived()
        compose.onNodeWithContentDescription("Jetzt auf Seite 2").assertDoesNotExist()
        assertEquals("one step", listOf(listOf(2, 0), listOf(2, 0)), counts())
        assertFalse(right.controller.canUndo.value)
        assertTrue("and seen again", green()[4] > 0)
    }

    /** Both halves show the same page: it is moved on it. */
    @Test
    fun onTheSamePageItMovesAsWell() {
        two(second = { a.id })
        val (left, right) = canvases()
        val from = take(left)
        val before = left.controller.sel.bounds.copyOf()
        pull(from + grip, steps = 2)
        pull(point(right, 400f, 500f), steps = 20)
        letGo()
        arrived()
        assertEquals(listOf(listOf(2), listOf(2)), counts())
        assertNull(left.controller.sel.slot)
        val b = right.controller.sel.bounds
        assertArrayEquals(floatArrayOf(400f, 500f), floatArrayOf((b[0] + b[2]) / 2, (b[1] + b[3]) / 2), 1f)
        // each half shows it once
        val one = 6000f * left.controller.viewport.scale * left.controller.viewport.scale
        assertEquals(2 * one, green()[4].toFloat(), one * 0.15f)
        compose.onNodeWithContentDescription(text(R.string.action_undo)).performClick()
        rest()
        val now = FloatArray(4)
        val page = left.controller.slots[0].engine!!.handle
        NativeEngine.selectIds(page, NativeEngine.elementIds(page), FloatArray(4))
        NativeEngine.selectionBounds(page, now)
        assertArrayEquals("one undo", before, now, 0.5f)
        assertFalse(right.controller.canUndo.value)
    }

    @Test
    fun whereItCannotGoItComesBackFrom() {
        two()
        val (left, right) = canvases()
        val from = take(left)
        val before = left.controller.sel.bounds.copyOf()
        pull(from + grip, steps = 2)
        compose.runOnUiThread { right.controller.readOnly = true }
        pull(point(right, 300f, 300f))
        letGo()
        frames(3)
        assertTrue("it is on its way", green()[2] > placeOf(left).right)
        assertFalse(left.controller.sel.transforming)
        arrived()
        assertEquals(listOf(listOf(2), listOf(0)), counts())
        assertArrayEquals(before, left.controller.sel.bounds, 0f)
        assertEquals("selected as before", 2, left.controller.selection.value?.count)
        assertFalse(split.secondActive)
        // and when the system takes the finger
        compose.runOnUiThread { right.controller.readOnly = false }
        take(left)
        pull(finger + grip, steps = 2)
        pull(point(right, 300f, 300f))
        touch(MotionEvent.ACTION_CANCEL, finger.x, finger.y)
        arrived()
        assertEquals(listOf(listOf(2), listOf(0)), counts())
        assertArrayEquals(before, left.controller.sel.bounds, 0f)
        assertFalse(left.controller.canUndo.value || right.controller.canUndo.value)
    }

    /** The picture has no file any more: nothing comes there, and that is said. */
    @Test
    fun aCopyWithoutItsPictureDoesNotCome() {
        two()
        val (left, right) = canvases()
        val from = take(left)
        pull(from + grip, steps = 2)
        app.files.assetFile(left.controller.docId, "bild.png").delete()
        pull(point(right, 300f, 300f))
        letGo()
        arrived()
        assertEquals(listOf(listOf(2), listOf(0)), counts())
        assertEquals(1, messages(text(R.string.canvas_image_import_failed)))
        assertFalse(right.controller.canUndo.value)
    }

    /** The other half is closed while something is pulled into it: it goes when the finger has let go. */
    @Test
    fun theOtherHalfGoesMeanwhile() {
        two()
        val left = left()
        val from = take(left)
        pull(from + grip, steps = 2)
        pull(point(right(), 300f, 300f))
        act { close() }
        frames(20)
        letGo()
        arrived()
        assertEquals(1, canvases().size)
        assertEquals("it is on its page", listOf(listOf(2)), counts())
        val b = left.controller.sel.bounds
        assertTrue("${b.toList()}", b[0] >= -1f && b[2] <= 596f && b[1] >= -1f && b[3] <= 843f)
        assertTrue(green()[4] > 0)
    }

    /** One above the other: the picture goes across the gap as well. */
    @Test
    @Config(qualifiers = "de-${Devices.TABLET_PORTRAIT}")
    fun fromAboveToBelow() {
        two()
        val (above, below) = canvases()
        assertTrue(placeOf(above).bottom < placeOf(below).top)
        compose.runOnUiThread { above.controller.run { viewport.ty -= 80f; onViewportChanged() } }
        val from = take(above)
        pull(from + Offset(0f, slop), steps = 2)
        val alone = green()
        val gap = Offset(from.x, placeOf(above).bottom + 6f)
        pull(gap, steps = 12)
        val now = green()
        assertEquals("in one piece across the gap", alone[4].toFloat(), now[4].toFloat(), alone[4] * 0.1f)
        pull(point(below, 300f, 200f))
        letGo()
        arrived()
        assertEquals(listOf(listOf(2), listOf(2)), counts())
        assertTrue(Affine.isIdentity(above.controller.sel.live))
    }

    /** A board has no end: what comes there lies where it was let go. On a page it lies inside of that. */
    @Test
    fun ontoAWhiteboardAndFromThere() {
        val board = { runBlocking { app.library.createDocument(DocumentType.WHITEBOARD, "Tafel", spec = PageSpec(595f, 842f, PaperTemplate.BLANK, PaperColors.WHITE)).id } }
        two(second = { board() })
        val (left, right) = canvases()
        val from = take(left)
        pull(from + grip, steps = 2)
        val at = placeOf(right).center + Offset(placeOf(right).width * 0.3f, 150f)
        pull(at + grip)
        letGo()
        arrived()
        assertEquals(listOf(listOf(2), listOf(2)), counts())
        assertEquals(1, messages("Kopie in Tafel"))
        val b = right.controller.sel.bounds.copyOf()
        val ps = right.controller.slots[0]
        val seen = placeOf(right).topLeft + Offset(right.controller.toScreenX(ps, (b[0] + b[2]) / 2), right.controller.toScreenY(ps, (b[1] + b[3]) / 2))
        assertEquals("not moved away from the finger", 0f, (seen - at).getDistance(), 2f)
        compose.onNodeWithContentDescription(text(R.string.action_undo)).performClick()
        rest()
        assertEquals(listOf(listOf(2), listOf(0)), counts())
        compose.onNodeWithContentDescription(text(R.string.action_redo)).performClick()
        rest()

        // and from the board to the edge of the page
        pull(take(right) - grip, steps = 2)
        pull(placeOf(left).topLeft + Offset(left.controller.toScreenX(left.controller.slots[0], 590f), left.controller.toScreenY(left.controller.slots[0], 500f)) - grip)
        letGo()
        arrived()
        assertEquals(listOf(listOf(4), listOf(2)), counts())
        val there = left.controller.sel.bounds
        assertTrue("inside of the page: ${there.toList()}", there[2] <= 595.5f && there[2] > 590f)
    }

    /** How much of the line is seen on [paper] when the middle of what was selected on "Mechanik" is at [at] in the window of [view]'s half. */
    private fun line(bmp: Bitmap, view: CanvasHostView, at: Offset, paper: Int): Int {
        val s = view.controller.viewport.scale
        // the frame lies right below it
        val y = at.y + 38.25f * s
        var count = 0
        for (yy in (y - 0.8f * s).roundToInt()..(y + 0.8f * s).roundToInt()) for (xx in (at.x - 45f * s).toInt()..(at.x + 45f * s).toInt()) {
            if (abs(Color.red(bmp.getPixel(xx, yy)) - Color.red(paper)) > 100) count++
        }
        return count
    }

    /** Black ink from white paper would not be seen over a dark board. There it looks as it will look, and at its own place as ever. */
    @Test
    fun overADarkBoardItLooksAsItWillThere() {
        two(second = { runBlocking { app.library.createDocument(DocumentType.WHITEBOARD, "Tafel", spec = PageSpec(595f, 842f, PaperTemplate.BLANK, BOARD)).id } }, dark = true)
        val (left, right) = canvases()
        val bare = photo()
        val home = take(left)
        val own = line(bare, left, home, PaperColors.WHITE)
        assertTrue("$own px", own > 100)
        pull(home + grip, steps = 2)
        pull(Offset(placeOf(left).right + 6f, home.y))
        pull(placeOf(right).center + grip)
        frames(20)
        val at = placeOf(right).center
        val hand = photo()
        saveForInspection(hand, "split_dark_board")
        assertTrue("the original is seen", line(hand, left, home, PaperColors.WHITE) > own * 0.9f)
        letGo()
        arrived()
        assertEquals(listOf(listOf(2), listOf(2)), counts())
        compose.runOnUiThread { right.controller.clearSelection() }
        rest()
        val laid = line(photo(), right, at, BOARD)
        assertTrue("$laid px", laid > 100)
        assertEquals("on the finger as where it lies", laid.toFloat(), line(hand, right, at, BOARD).toFloat(), laid * 0.1f)
    }

    private fun onDisk(doc: String): Int = runBlocking {
        app.pageStore.flushAll()
        app.pages.getPages(doc).sumOf { page -> app.pageStore.withPage(doc, page.id) { NativeEngine.pageElementCount(it.handle, NativeEngine.KIND_ALL) } }
    }

    /** The finger goes, and in the same moment the half goes it was let go in. */
    @Test
    fun theHalfIsClosedAsItIsLetGo() {
        two()
        pull(take(left()) + grip, steps = 2)
        pull(point(right(), 300f, 300f))
        letGo()
        act { close() }
        arrived()
        assertEquals(1, canvases().size)
        assertEquals("the original stays, and the copy is a whole one or none", 2, onDisk(a.id))
        assertTrue(onDisk(b.id) in listOf(0, 2))
    }

    @Test
    fun theHalfOfTheSameNotebookIsClosedAsItIsLetGo() {
        two(second = { a.id }) { runBlocking { app.pages.addPage(a.id) } }
        val (left, right) = canvases()
        compose.runOnUiThread { right.controller.scrollToPage(1, animate = false) }
        rest()
        pull(take(left) + grip, steps = 2)
        pull(point(right, 300f, 300f, 1))
        letGo()
        act { close() }
        arrived()
        assertEquals(2, counts().single().sum())
        assertEquals("once", 2, onDisk(a.id))
    }

    /** What the other half shows goes while something hangs over it: another notebook, none, or the page is deleted. */
    @Test
    fun theOtherHalfShowsAnotherNotebookMeanwhile() {
        two()
        pull(take(left()) + grip, steps = 2)
        pull(point(right(), 300f, 300f))
        val third = notebook("Drittes", PaperTemplate.BLANK)
        act { open(third.id) }
        // until it is there the half still shows the one before, and that one would rightly get what is let go on it
        framesUntil("the third one is shown") { canvases().getOrNull(1)?.controller?.docId == third.id }
        frames(30)
        letGo()
        arrived()
        assertEquals(2, onDisk(a.id))
        assertEquals("nothing came to the one that has gone", 0, onDisk(b.id))
        assertTrue(onDisk(third.id) in listOf(0, 2))
    }

    @Test
    fun thePageUnderItIsDeleted() {
        two(second = { a.id }) { runBlocking { app.pages.addPage(a.id) } }
        val (left, right) = canvases()
        compose.runOnUiThread { right.controller.scrollToPage(1, animate = false) }
        rest()
        pull(take(left) + grip, steps = 2)
        pull(point(right, 300f, 300f, 1))
        runBlocking { app.pages.deletePages(a.id, listOf(right.controller.slots[1].id)) }
        frames(30)
        letGo()
        arrived()
        assertEquals(listOf(listOf(2), listOf(2)), counts())
        assertEquals(2, onDisk(a.id))
    }

    /** Both halves show what the pages have, however often it goes to and fro: nothing old is left in a tile of one of them. */
    @Test
    fun toAndFroBothHalvesShowTheSame() {
        two(second = { a.id }) { runBlocking { app.pages.addPage(a.id) } }
        val (left, right) = canvases()
        compose.runOnUiThread { right.controller.scrollToPage(1, animate = false) }
        rest()
        fun dark(): Int = photo().let { bmp -> (0 until bmp.height step 2).sumOf { y -> (0 until bmp.width step 2).count { x -> Color.red(bmp.getPixel(x, y)) < 100 } } }
        fun assertHalves(message: String, vararg there: Int) {
            assertEquals(message, listOf(there.toList(), there.toList()), counts())
            compose.runOnUiThread { canvases().forEach { it.controller.clearSelection() } }
            rest()
            val was = dark()
            compose.runOnUiThread {
                for (c in canvases().map { it.controller }) {
                    for (ps in c.slots) c.tiles.invalidate(ps.slot, -Float.MAX_VALUE, -Float.MAX_VALUE, Float.MAX_VALUE, Float.MAX_VALUE)
                    c.host?.invalidatePages()
                }
            }
            rest()
            assertEquals("$message: what the tiles show", dark().toFloat(), was.toFloat(), 40f)
        }
        fun step(message: String, vararg there: Int, what: () -> Unit) {
            compose.runOnUiThread(what)
            arrived()
            assertHalves(message, *there)
        }
        pull(take(left) + grip, steps = 2)
        pull(point(right, 300f, 300f, 1))
        letGo()
        arrived()
        assertHalves("there", 0, 2)
        step("undone", 2, 0) { left.controller.undo() }
        step("redone", 0, 2) { right.controller.redo() }
        pull(take(right) + grip, steps = 2)
        pull(point(left, 250f, 350f))
        letGo()
        arrived()
        assertHalves("back", 2, 0)
        step("back undone", 0, 2) { left.controller.undo() }
        step("all undone", 2, 0) { left.controller.undo() }
        step("redone twice at once", 2, 0) { right.controller.redo(); right.controller.redo() }
        assertEquals(2, onDisk(a.id))
    }

    private companion object {
        val GREEN = 0xFF00A050.toInt()
        val BOARD = 0xFF1B1B1B.toInt()
    }
}
