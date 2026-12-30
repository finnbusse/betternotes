package de.finnbusse.betternotes.feature.editor.canvas

import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.widget.EditText
import androidx.compose.ui.geometry.Offset
import de.finnbusse.betternotes.core.model.EraserMode
import de.finnbusse.betternotes.core.model.LassoMode
import de.finnbusse.betternotes.core.model.PaperColors
import de.finnbusse.betternotes.core.model.ShapeKind
import de.finnbusse.betternotes.core.model.Tool
import de.finnbusse.betternotes.core.model.ToolState
import de.finnbusse.betternotes.feature.editor.EditorEvent
import de.finnbusse.betternotes.feature.editor.render.BoxItem
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import java.io.File
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.testing.Devices
import de.finnbusse.betternotes.testing.testContainer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The real canvas (view + controller + tiles) driving the real Rust engine with synthetic input. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = Devices.TABLET)
class CanvasEngineE2ETest {
    private lateinit var app: AppContainer
    private lateinit var h: CanvasHarness

    @Before
    fun setUp() {
        app = testContainer()
        resetSettings(app)
        h = CanvasHarness(app, newNotebook(app).id)
    }

    @After
    fun tearDown() {
        h.close()
        app.db.close()
    }

    @Test
    fun penStrokeIsWetWhileDownThenStoredRenderedSavedAndUndoable() {
        val pts = trace(100f, 200f, 300f, 220f, 320f, 320f)
        var wetInk = 0
        h.stroke(pts) {
            val overlay = h.renderOverlay()
            wetInk = h.countPixels(overlay, 90f, 190f, 330f, 330f) { isVisible(it) }
        }
        assertTrue("wet ink drawn while the pen is down ($wetInk px)", wetInk > 100)
        assertEquals(1, h.count(NativeEngine.KIND_STROKE))

        val screen = h.renderPages()
        val dryInk = h.countPixels(screen, 90f, 190f, 330f, 330f) { isDark(it) }
        assertTrue("tiles contain the ink ($dryInk px)", dryInk > 100)
        // no ink far away from the stroke
        assertEquals(0, h.countPixels(screen, 400f, 500f, 550f, 700f) { isDark(it) })

        // saved by the debounced PageStore save
        val file = app.files.pageFile(h.docId, h.slot().id)
        waitUntil(message = "page saved") { file.exists() && !NativeEngine.pageIsDirty(h.handle) }

        assertTrue(h.controller.canUndo.value)
        h.controller.undo()
        assertEquals(0, h.count(NativeEngine.KIND_STROKE))
        assertEquals(0, h.countPixels(h.renderPages(), 90f, 190f, 330f, 330f) { isDark(it) })
        assertTrue(h.controller.canRedo.value)
        h.controller.redo()
        assertEquals(1, h.count(NativeEngine.KIND_STROKE))
        assertTrue(h.countPixels(h.renderPages(), 90f, 190f, 330f, 330f) { isDark(it) } > 100)
        assertFalse(h.controller.canRedo.value)
        // the committed wet stroke is gone once the tiles show it
        h.renderPages()
        assertEquals(0, h.countPixels(h.renderOverlay(), 90f, 190f, 330f, 330f) { Color.alpha(it) > 0 })
    }

    @Test
    fun everyPressOnUndoTakesSomethingBackAlsoOnAPageWithMoreStepsThanAreKept() {
        repeat(104) { i -> h.stroke(trace(60f + i % 13 * 35f, 60f + i / 13 * 60f, 80f + i % 13 * 35f, 90f + i / 13 * 60f)) }
        assertEquals(104, h.count(NativeEngine.KIND_STROKE))
        while (h.controller.canUndo.value) {
            val before = h.count(NativeEngine.KIND_STROKE)
            h.controller.undo()
            assertEquals("a press", before - 1, h.count(NativeEngine.KIND_STROKE))
        }
        assertEquals("the engine keeps a hundred", 4, h.count(NativeEngine.KIND_STROKE))
        while (h.controller.canRedo.value) h.controller.redo()
        assertEquals(104, h.count(NativeEngine.KIND_STROKE))
    }

    // ------------------------------------------------------------------ helpers

    private fun tools(t: (ToolState) -> ToolState) {
        h.controller.updateTools(t)
        h.idle()
    }

    private fun boxes(): List<BoxItem> = BoxItem.parse(NativeEngine.elementsJson(h.handle, NativeEngine.KIND_IMAGE or NativeEngine.KIND_TEXT))

    private fun selBounds(): FloatArray = FloatArray(4).also { assertTrue(NativeEngine.selectionBounds(h.handle, it) != 0) }

    private fun lasso(l: Float, t: Float, r: Float, b: Float) {
        tools { it.copy(active = Tool.LASSO, lassoMode = LassoMode.FREEFORM) }
        h.stroke(trace(l, t, r, t, r, b, l, b, l, t, step = 6f))
    }

    private fun yellowish(c: Int) = Color.red(c) > 180 && Color.green(c) > 160 && Color.blue(c) < 140 && Color.alpha(c) > 200

    private fun collectEvents(): MutableList<EditorEvent> {
        val out = mutableListOf<EditorEvent>()
        h.controller.scope.launch { h.controller.events.collect { out += it } }
        h.idle()
        return out
    }

    private fun editText(): EditText? = (0 until h.view.childCount).map { h.view.getChildAt(it) }.filterIsInstance<EditText>().firstOrNull()

    // ------------------------------------------------------------------ highlighter

    @Test
    fun highlighterIsItsOwnLayerAndMultipliesOverInkOnLightPaper() {
        h.stroke(trace(100f, 300f, 400f, 300f))
        tools { it.copy(active = Tool.HIGHLIGHTER, highlighterStraighten = false) }
        h.stroke(trace(100f, 300f, 400f, 302f))
        assertEquals(1, h.count(NativeEngine.KIND_STROKE))
        assertEquals(1, h.count(NativeEngine.KIND_HIGHLIGHT))
        val bmp = h.renderPages().also { saveForInspection(it, "hl_light") }
        assertTrue("highlighter visible", h.countPixels(bmp, 120f, 290f, 380f, 296f) { yellowish(it) } > 200)
        // multiply: the pen ink under the highlighter stays dark
        assertTrue("ink under highlighter stays dark", h.countPixels(bmp, 120f, 299f, 380f, 301f) { isDark(it) } > 100)
        h.controller.undo()
        assertEquals(0, h.count(NativeEngine.KIND_HIGHLIGHT))
        assertEquals(0, h.countPixels(h.renderPages(), 120f, 290f, 380f, 296f) { yellowish(it) })
    }

    @Test
    fun highlighterShowsOnDarkPaper() {
        h.close()
        h = CanvasHarness(app, newNotebook(app, paper = PaperColors.INK).id)
        tools { it.copy(active = Tool.HIGHLIGHTER, highlighterStraighten = false) }
        h.stroke(trace(100f, 300f, 400f, 302f))
        val bmp = h.renderPages().also { saveForInspection(it, "hl_dark") }
        // the translucent highlighter lightens the dark paper with its hue
        val lit = h.countPixels(bmp, 120f, 294f, 380f, 306f) { Color.red(it) > 120 && Color.green(it) > 100 && Color.blue(it) < Color.red(it) }
        assertTrue("highlighter visible on dark paper ($lit)", lit > 200)
        val paper = bmp.getPixel(h.sx(200f).toInt(), h.sy(200f).toInt())
        assertTrue("paper stays dark", Color.red(paper) < 40)
    }

    // ------------------------------------------------------------------ erasers

    @Test
    fun strokeEraserRemovesWholeStrokesAndIsUndoable() {
        h.stroke(trace(100f, 200f, 400f, 200f))
        h.stroke(trace(100f, 330f, 400f, 330f))
        assertEquals(2, h.count(NativeEngine.KIND_STROKE))
        tools { it.copy(active = Tool.ERASER, eraserMode = EraserMode.STROKE) }
        h.stroke(trace(250f, 150f, 250f, 250f))
        assertEquals(1, h.count(NativeEngine.KIND_STROKE))
        val bmp = h.renderPages().also { saveForInspection(it, "eraser") }
        assertEquals(0, h.countPixels(bmp, 100f, 190f, 400f, 210f) { isDark(it) })
        assertTrue(h.countPixels(bmp, 100f, 320f, 400f, 340f) { isDark(it) } > 100)
        h.controller.undo()
        assertEquals(2, h.count(NativeEngine.KIND_STROKE))
        assertTrue(h.countPixels(h.renderPages(), 100f, 190f, 400f, 210f) { isDark(it) } > 100)
    }

    @Test
    fun pixelEraserCutsStrokes() {
        h.stroke(trace(100f, 300f, 400f, 300f))
        tools { it.copy(active = Tool.ERASER, eraserMode = EraserMode.PIXEL, eraserRadius = 10f) }
        h.stroke(trace(250f, 250f, 250f, 350f))
        assertEquals(2, h.count(NativeEngine.KIND_STROKE))
        val bmp = h.renderPages()
        assertEquals(0, h.countPixels(bmp, 244f, 290f, 256f, 310f) { isDark(it) })
        assertTrue(h.countPixels(bmp, 120f, 290f, 220f, 310f) { isDark(it) } > 50)
        assertTrue(h.countPixels(bmp, 280f, 290f, 380f, 310f) { isDark(it) } > 50)
        h.controller.undo()
        assertEquals(1, h.count(NativeEngine.KIND_STROKE))
    }

    @Test
    fun stylusEraserEndAndButtonErase() {
        h.stroke(trace(100f, 200f, 400f, 200f))
        h.stroke(trace(100f, 330f, 400f, 330f))
        h.stroke(trace(250f, 150f, 250f, 250f), kind = PointerKind.ERASER)
        assertEquals(1, h.count(NativeEngine.KIND_STROKE))
        h.stroke(trace(250f, 300f, 250f, 360f), button = true)
        assertEquals(0, h.count(NativeEngine.KIND_STROKE))
        assertEquals(Tool.PEN, h.controller.effectiveTool.value)
    }

    // ------------------------------------------------------------------ selection

    @Test
    fun lassoSelectMoveScaleRotateCommit() {
        h.stroke(trace(150f, 200f, 250f, 200f, 250f, 260f))
        lasso(120f, 170f, 290f, 290f)
        val sel = h.controller.selection.value
        assertNotNull(sel)
        assertEquals(1, sel!!.count)
        val b0 = selBounds()
        // the selected stroke is skipped by the tiles and drawn by the sprite
        waitUntil(message = "sprite") { h.countPixels(h.renderOverlay(), 150f, 195f, 250f, 205f) { isDark(it) } > 50 }
        assertEquals(0, h.countPixels(h.renderPages(), 150f, 195f, 250f, 205f) { isDark(it) })

        // move by dragging the body
        val cx = (sel.bounds.left + sel.bounds.right) / 2f
        val cy = (sel.bounds.top + sel.bounds.bottom) / 2f
        val dx = 100f * h.controller.viewport.scale
        h.stroke(listOf(Pt(cx, cy), Pt(cx + dx / 3, cy), Pt(cx + 2 * dx / 3, cy), Pt(cx + dx, cy)), screen = true, batch = 1)
        val b1 = selBounds()
        assertEquals(b0[0] + 100f - h.penSlop, b1[0], 1.5f)
        assertEquals(b0[1], b1[1], 1.5f)
        assertEquals(1, h.count(NativeEngine.KIND_STROKE))

        // scale with the bottom-right corner
        val s1 = h.controller.selection.value!!.bounds
        val grow = 50f * h.controller.viewport.scale
        h.stroke(listOf(Pt(s1.right, s1.bottom), Pt(s1.right + grow / 2, s1.bottom + grow / 2), Pt(s1.right + grow, s1.bottom + grow)), screen = true, batch = 1)
        val b2 = selBounds()
        assertTrue("scaled (${b2.toList()} vs ${b1.toList()})", b2[2] - b2[0] > b1[2] - b1[0] + 20f)

        // rotate by 90 degrees with the rotate handle
        val s2 = h.controller.selection.value!!.bounds
        val ccx = (s2.left + s2.right) / 2f
        val ccy = (s2.top + s2.bottom) / 2f
        val r = ccy - (s2.top - 30f * h.controller.density)
        val arc = (0..12).map { k -> val a = Math.toRadians(-90.0 + 90.0 * k / 12); Pt(ccx + (r * Math.cos(a)).toFloat(), ccy + (r * Math.sin(a)).toFloat()) }
        h.stroke(arc, screen = true, batch = 1)
        val b3 = selBounds()
        // width and height swap
        assertEquals(b2[3] - b2[1], b3[2] - b3[0], 3f)
        assertEquals(b2[2] - b2[0], b3[3] - b3[1], 3f)

        // commit: tapping outside clears the selection, the stroke is in the tiles at its new place
        h.tap(500f, 700f)
        assertNull(h.controller.selection.value)
        val bmp = h.renderPages()
        assertTrue(h.countPixels(bmp, b3[0], b3[1], b3[2], b3[3]) { isDark(it) } > 50)
        assertEquals(0, h.countPixels(bmp, 150f, 195f, 240f, 205f) { isDark(it) })
        // every transform is one undo step
        h.controller.undo(); h.controller.undo(); h.controller.undo()
        val back = FloatArray(4)
        NativeEngine.pageContentBounds(h.handle, back)
        assertEquals(b0[0], back[0], 1.5f)
        assertEquals(b0[2], back[2], 1.5f)
    }

    @Test
    fun recolourDuplicateCopyPasteDelete() {
        h.stroke(trace(150f, 200f, 250f, 200f))
        lasso(120f, 170f, 290f, 240f)
        h.controller.recolorSelection(0xFFD9483B.toInt())
        h.controller.clearSelection()
        val bmp = h.renderPages().also { saveForInspection(it, "recolor") }
        val red = h.countPixels(bmp, 150f, 195f, 250f, 205f) { Color.red(it) > 150 && Color.green(it) < 110 && Color.alpha(it) > 200 }
        assertTrue("recoloured ($red)", red > 50)

        lasso(120f, 170f, 290f, 240f)
        h.controller.duplicateSelection()
        assertEquals(2, h.count(NativeEngine.KIND_STROKE))
        assertEquals(1, h.controller.selection.value!!.count)

        h.controller.copySelection()
        assertTrue(h.controller.canPaste.value)
        h.controller.paste(Offset(h.sx(300f), h.sy(330f)))
        assertEquals(3, h.count(NativeEngine.KIND_STROKE))
        val pb = selBounds()
        assertEquals(330f, (pb[1] + pb[3]) / 2f, 3f)
        waitUntil(message = "pasted sprite") { h.countPixels(h.renderScreen(), 240f, 320f, 360f, 340f) { Color.alpha(it) > 200 && Color.red(it) > 150 && Color.green(it) < 110 } > 30 }

        h.controller.deleteSelection()
        assertEquals(2, h.count(NativeEngine.KIND_STROKE))
        assertNull(h.controller.selection.value)
        h.controller.undo()
        assertEquals(3, h.count(NativeEngine.KIND_STROKE))
    }

    // ------------------------------------------------------------------ shapes

    @Test
    fun shapeToolDrawsCleanRectangle() {
        tools { it.copy(active = Tool.SHAPE, shapeKind = ShapeKind.RECTANGLE) }
        h.stroke(trace(100f, 100f, 180f, 160f, 300f, 250f))
        assertEquals(1, h.count(NativeEngine.KIND_STROKE))
        val b = FloatArray(4)
        assertTrue(NativeEngine.pageContentBounds(h.handle, b))
        assertEquals(100f, b[0], 3f)
        assertEquals(100f, b[1], 3f)
        assertEquals(300f, b[2], 3f)
        assertEquals(250f, b[3], 3f)
        val bmp = h.renderPages()
        // edges are ink, the centre is empty
        assertTrue(h.countPixels(bmp, 150f, 97f, 250f, 103f) { isDark(it) } > 50)
        assertTrue(h.countPixels(bmp, 97f, 150f, 103f, 200f) { isDark(it) } > 30)
        assertEquals(0, h.countPixels(bmp, 130f, 130f, 270f, 220f) { isDark(it) })
    }

    @Test
    fun holdToShapeStraightensALine() {
        val wobbly = (0..60).map { k -> Pt(100f + k * 5f, 300f + if (k % 10 < 5) 5f else -5f) }
        h.stroke(wobbly, holdMs = 600)
        assertEquals(1, h.count(NativeEngine.KIND_STROKE))
        val b = FloatArray(4)
        NativeEngine.pageContentBounds(h.handle, b)
        assertTrue("snapped to a straight line (${b.toList()})", b[3] - b[1] < 6f)
    }

    @Test
    fun undoGivesBackTheLineBeforeTheShape() {
        val wobbly = (0..60).map { k -> Pt(100f + k * 5f, 300f + if (k % 10 < 5) 5f else -5f) }
        h.stroke(wobbly, holdMs = 600)
        val b = FloatArray(4)
        fun height(): Float {
            NativeEngine.pageContentBounds(h.handle, b)
            return b[3] - b[1]
        }
        h.controller.undo()
        assertEquals("the line as the hand drew it", 1, h.count(NativeEngine.KIND_STROKE))
        assertTrue("${height()} pt high", height() > 9f)
        h.controller.undo()
        assertEquals(0, h.count(NativeEngine.KIND_STROKE))
        assertFalse(h.controller.canUndo.value)
        h.controller.redo()
        assertTrue(height() > 9f)
        h.controller.redo()
        assertTrue(height() < 6f)
        assertFalse(h.controller.canRedo.value)
    }

    // ------------------------------------------------------------------ boxes

    @Test
    fun textBoxAddEditUndo() {
        tools { it.copy(active = Tool.TEXT) }
        h.tap(150f, 300f, kind = PointerKind.STYLUS)
        val et = editText()
        assertNotNull("editing overlay", et)
        assertNotNull(h.controller.textEdit.value)
        et!!.setText("Hello")
        h.controller.finishTextEditing()
        h.idle()
        assertNull(editText())
        assertEquals(1, h.count(NativeEngine.KIND_TEXT))
        assertEquals("Hello", boxes().single().text!!.text)
        val ink = h.countPixels(h.renderPages(), 140f, 270f, 260f, 330f) { isDark(it) }
        assertTrue("text drawn ($ink)", ink > 20)

        // edit the payload
        h.tap(170f, 300f, kind = PointerKind.STYLUS)
        val et2 = editText()
        assertNotNull(et2)
        et2!!.setText("Hello world")
        h.controller.finishTextEditing()
        assertEquals("Hello world", boxes().single().text!!.text)
        h.controller.undo()
        assertEquals("Hello", boxes().single().text!!.text)
        h.controller.undo()
        assertEquals(0, h.count(NativeEngine.KIND_TEXT))
        h.controller.redo()
        assertEquals("Hello", boxes().single().text!!.text)
    }

    @Test
    fun imageAndStickerInsert() {
        val file = File(app.context.cacheDir, "red.png")
        val src = Bitmap.createBitmap(80, 40, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED) }
        file.outputStream().use { src.compress(Bitmap.CompressFormat.PNG, 100, it) }
        h.controller.insertImage(Uri.fromFile(file))
        waitUntil(message = "image") { h.count(NativeEngine.KIND_IMAGE) == 1 }
        val sel = h.controller.selection.value
        assertNotNull(sel)
        assertTrue(sel!!.singleImageId != 0L)
        val item = boxes().single()
        assertEquals(2f, item.element.w / item.element.h, 0.05f)
        val reds = {
            val bmp = h.renderScreen()
            h.countPixels(bmp, item.bounds[0] + 4, item.bounds[1] + 4, item.bounds[2] - 4, item.bounds[3] - 4) { Color.red(it) > 200 && Color.green(it) < 60 }
        }
        waitUntil(message = "image pixels") { reds() > 500 }
        h.controller.clearSelection()
        waitUntil(message = "image pixels after deselect") { reds() > 500 }
        h.controller.undo()
        assertEquals(0, h.count(NativeEngine.KIND_IMAGE))

        h.controller.insertSticker("sticker:arrow_curve")
        assertEquals(1, h.count(NativeEngine.KIND_IMAGE))
        val st = boxes().single()
        assertEquals("sticker:arrow_curve", st.image!!.asset)
        assertTrue(st.element.w <= CanvasEditorController.STICKER_SIZE + 0.5f)
    }

    // ------------------------------------------------------------------ input routing

    @Test
    fun stylusOnlyModeFingerPansAndStylusDraws() {
        val before = h.controller.viewport.docY(0f)
        h.stroke(trace(300f, 500f, 300f, 300f), kind = PointerKind.FINGER)
        assertEquals(0, h.count())
        assertTrue("finger panned", h.controller.viewport.docY(0f) > before + 50f)
        h.stroke(trace(100f, 500f, 300f, 500f))
        assertEquals(1, h.count(NativeEngine.KIND_STROKE))
    }

    @Test
    fun fingerDrawsUntilAStylusIsSeen() {
        h.configure({ it.copy(stylusSeen = false) })
        h.stroke(trace(100f, 300f, 300f, 300f), kind = PointerKind.FINGER)
        assertEquals(1, h.count(NativeEngine.KIND_STROKE))
        h.stroke(trace(100f, 400f, 300f, 400f))
        waitUntil(message = "stylus seen") { app.settings.settings.value.stylusSeen && !h.controller.input.classifier.fingerDraws }
        h.stroke(trace(100f, 500f, 300f, 450f), kind = PointerKind.FINGER)
        assertEquals(2, h.count(NativeEngine.KIND_STROKE))
    }

    @Test
    fun stylusPansWithPanTool() {
        tools { it.copy(active = Tool.PAN) }
        val before = h.controller.viewport.docY(0f)
        h.stroke(trace(300f, 500f, 300f, 300f))
        assertEquals(0, h.count())
        assertTrue(h.controller.viewport.docY(0f) > before + 50f)
    }

    @Test
    fun twoFingerTapUndoesThreeFingerTapRedoes() {
        h.stroke(trace(100f, 300f, 300f, 300f))
        h.multiTap(listOf(400f to 400f, 600f to 400f))
        assertEquals(0, h.count())
        h.multiTap(listOf(400f to 400f, 500f to 400f, 600f to 400f))
        assertEquals(1, h.count())
    }

    @Test
    fun palmsAndFingersNearTheStylusAreRejected() {
        h.configure({ it.copy(fingerDrawing = true) })
        // a large contact is a palm
        h.stroke(trace(100f, 300f, 300f, 300f), kind = PointerKind.FINGER, major = 400f)
        assertEquals(0, h.count())
        // a finger right after the stylus lifted is the writing hand
        h.configure({ it.copy(fingerDrawing = false) })
        h.stroke(trace(100f, 200f, 300f, 200f), gapMs = 50)
        val before = h.controller.viewport.docY(0f)
        h.stroke(trace(100f, 500f, 100f, 300f), kind = PointerKind.FINGER)
        assertEquals(1, h.count())
        assertEquals(before, h.controller.viewport.docY(0f), 0.01f)
    }

    @Test
    fun fingerLongPressOpensContextMenu() {
        val events = collectEvents()
        h.longPress(300f, 400f)
        assertTrue(events.toString(), events.any { it is EditorEvent.ContextMenu && !it.onSelection })
    }

    // ------------------------------------------------------------------ two windows

    @Test
    fun closingAWindowDropsUndoStepsOfPagesOnlyItHeld() {
        runBlocking { repeat(11) { app.pages.addPage(h.docId) } }
        waitUntil(message = "pages") { h.controller.slots.size == 12 }
        h.controller.scrollToPage(8, animate = false)
        waitUntil(message = "page 8 loaded") { h.slot(8).engine != null }
        h.stroke(trace(100f, 200f, 300f, 220f), index = 8)
        assertEquals(1, h.count(NativeEngine.KIND_STROKE, index = 8))
        // window B opens at the first page (no persisted view state)
        runBlocking { app.library.setViewState(h.docId, 0, null) }
        val b = CanvasHarness(app, h.docId)
        try {
            waitUntil(message = "B pages") { b.controller.slots.size == 12 }
            assertNull("window B never loaded page 8", b.slot(8).engine)
            h.close()
            b.idle()
            assertFalse("the closed window's steps are gone", b.controller.canUndo.value)
            assertFalse(b.controller.canRedo.value)
        } finally {
            b.close()
        }
    }

    @Test
    fun twoWindowsOnOneDocumentStayInSync() {
        val b = CanvasHarness(app, h.docId)
        try {
            assertEquals(2, SharedPages.controllerCount(h.docId))
            // window B has rendered (and cached) the empty page
            assertEquals(0, b.countPixels(b.renderPages(), 90f, 190f, 330f, 240f) { isDark(it) })
            h.stroke(trace(100f, 200f, 300f, 220f))
            assertEquals(1, b.count(NativeEngine.KIND_STROKE))
            assertTrue("window B shows the stroke drawn in A", b.countPixels(b.renderPages(), 90f, 190f, 330f, 240f) { isDark(it) } > 100)
            assertTrue(b.controller.canUndo.value)

            // one history for the document: undo anywhere pops the newest step
            b.stroke(trace(100f, 300f, 300f, 300f))
            h.controller.undo()
            assertEquals(1, h.count(NativeEngine.KIND_STROKE))
            assertEquals(0, b.countPixels(b.renderPages(), 90f, 290f, 330f, 310f) { isDark(it) })
            b.controller.undo()
            assertEquals(0, h.count(NativeEngine.KIND_STROKE))
            assertEquals(0, h.countPixels(h.renderPages(), 90f, 190f, 330f, 240f) { isDark(it) })
            assertTrue(h.controller.canRedo.value)
            assertFalse(h.controller.canUndo.value)
            h.controller.redo()
            h.controller.redo()
            assertEquals(2, b.count(NativeEngine.KIND_STROKE))
            assertTrue(b.countPixels(b.renderPages(), 90f, 290f, 330f, 310f) { isDark(it) } > 100)

            // a selection replaced in the other window is forgotten here
            lasso(80f, 180f, 340f, 250f)
            assertEquals(1, h.controller.selection.value?.count)
            b.controller.selectAllOnCurrentPage()
            assertEquals(2, b.controller.selection.value?.count)
            assertNull(h.controller.selection.value)
            // B moves its selection: A sees the strokes at their new place
            b.controller.deleteSelection()
            assertEquals(0, h.count(NativeEngine.KIND_STROKE))
            assertEquals(0, h.countPixels(h.renderPages(), 90f, 190f, 330f, 310f) { isDark(it) })
        } finally {
            b.close()
        }
        assertEquals(1, SharedPages.controllerCount(h.docId))
    }
}
