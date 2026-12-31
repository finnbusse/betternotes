package de.finnbusse.betternotes.feature.editor.canvas

import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.widget.EditText
import androidx.compose.ui.geometry.Offset
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.ElementJson
import de.finnbusse.betternotes.core.model.LassoMode
import de.finnbusse.betternotes.core.model.TextPayload
import de.finnbusse.betternotes.core.model.TextSpan
import de.finnbusse.betternotes.core.model.Tool
import de.finnbusse.betternotes.core.model.ToolState
import de.finnbusse.betternotes.feature.editor.EditorEvent
import de.finnbusse.betternotes.feature.editor.TextFormat
import de.finnbusse.betternotes.feature.editor.render.BoxItem
import de.finnbusse.betternotes.testing.Devices
import de.finnbusse.betternotes.testing.testContainer
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/** Items from earlier reviews: chrome API additions and known canvas gaps, against the real engine. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = Devices.TABLET)
class CanvasReviewItemsE2ETest {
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

    private fun tools(t: (ToolState) -> ToolState) {
        h.controller.updateTools(t)
        h.idle()
    }

    private fun lasso(l: Float, t: Float, r: Float, b: Float) {
        tools { it.copy(active = Tool.LASSO, lassoMode = LassoMode.FREEFORM) }
        h.stroke(trace(l, t, r, t, r, b, l, b, l, t, step = 6f))
    }

    private fun boxes(): List<BoxItem> = BoxItem.parse(NativeEngine.elementsJson(h.handle, NativeEngine.KIND_IMAGE or NativeEngine.KIND_TEXT))

    private fun editText(): EditText? = (0 until h.view.childCount).map { h.view.getChildAt(it) }.filterIsInstance<EditText>().firstOrNull()

    @Test
    fun selectionReportsStrokeStyleAndContextImageLandsWherePressed() {
        h.stroke(trace(150f, 200f, 250f, 200f))
        lasso(120f, 170f, 290f, 240f)
        val sel = h.controller.selection.value!!
        assertEquals(0xFF1F1F1F.toInt(), sel.strokeColor)
        assertEquals(1.4f, sel.strokeWidth, 0.01f)
        h.controller.recolorSelection(0xFFD9483B.toInt())
        assertEquals(0xFFD9483B.toInt(), h.controller.selection.value!!.strokeColor)
        assertTrue(h.controller.scaleSelectionStrokeWidth(2f))
        assertEquals(2.8f, h.controller.selection.value!!.strokeWidth, 0.01f)
        val steps = generateSequence { h.controller.scaleSelectionStrokeWidth(1f / 1.25f) }.take(60).takeWhile { it }.count()
        val thinnest = h.controller.selection.value!!.strokeWidth
        assertTrue("it ends where it can still be seen, as the slider does: $thinnest after $steps steps", steps > 5 && thinnest >= 0.3f && thinnest / 1.25f < 0.3f)
        assertTrue(h.controller.scaleSelectionStrokeWidth(1.25f))
        assertTrue(h.controller.selection.value!!.strokeWidth > thinnest)
        generateSequence { h.controller.scaleSelectionStrokeWidth(1.25f) }.take(60).takeWhile { it }.count()
        assertEquals("and as thick as the slider goes", 27f, h.controller.selection.value!!.strokeWidth, 3f)
        h.controller.clearSelection()

        val file = File(app.context.cacheDir, "blue.png")
        Bitmap.createBitmap(60, 60, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.BLUE) }
            .let { b -> file.outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) } }
        h.controller.insertImage(Uri.fromFile(file), Offset(h.sx(420f), h.sy(150f)))
        waitUntil(message = "image") { h.count(NativeEngine.KIND_IMAGE) == 1 }
        val b = boxes().single().bounds
        assertEquals(420f, (b[0] + b[2]) / 2f, 1f)
        assertEquals(150f, (b[1] + b[3]) / 2f, 1f)
        assertNull("an image has no stroke style", h.controller.selection.value!!.strokeColor)
    }

    @Test
    fun rotatedSelectionKeepsItsRotatedFrame() {
        h.stroke(trace(150f, 200f, 300f, 200f, 300f, 260f))
        lasso(120f, 170f, 330f, 290f)
        val sel = h.controller.selectionState
        val s0 = h.controller.selection.value!!.bounds
        // rotate by 45 degrees: the rotate handle travels from 12 to half past one o'clock
        val cx = (s0.left + s0.right) / 2f
        val cy = (s0.top + s0.bottom) / 2f
        val r = cy - (s0.top - 30f * h.controller.density)
        val arc = (0..8).map { k -> val a = -PI / 2 + PI / 4 * k / 8; Pt(cx + (r * cos(a)).toFloat(), cy + (r * sin(a)).toFloat()) }
        h.stroke(arc, screen = true, batch = 1)
        assertEquals(PI / 4, Affine.rotation(sel.frameM).toDouble(), 0.03)
        val w0 = sel.frame[2] - sel.frame[0]
        val h0 = sel.frame[3] - sel.frame[1]

        // the rotated bottom-right corner is a handle: dragging it outwards scales along the frame axes
        val m = sel.frameM
        val px = Affine.mapX(m, sel.frame[2], sel.frame[3])
        val py = Affine.mapY(m, sel.frame[2], sel.frame[3])
        val ccx = Affine.mapX(m, (sel.frame[0] + sel.frame[2]) / 2f, (sel.frame[1] + sel.frame[3]) / 2f)
        val ccy = Affine.mapY(m, (sel.frame[0] + sel.frame[2]) / 2f, (sel.frame[1] + sel.frame[3]) / 2f)
        val len = hypot(px - ccx, py - ccy)
        val ux = (px - ccx) / len
        val uy = (py - ccy) / len
        val sx0 = h.sx(px)
        val sy0 = h.sy(py)
        assertEquals(SelectionGeometry.BOTTOM_RIGHT, sel.hit(sx0, sy0))
        val pull = 30f * h.controller.viewport.scale
        h.stroke(listOf(Pt(sx0, sy0), Pt(sx0 + ux * pull / 2, sy0 + uy * pull / 2), Pt(sx0 + ux * pull, sy0 + uy * pull)), screen = true, batch = 1)
        assertEquals("still rotated", PI / 4, Affine.rotation(sel.frameM).toDouble(), 0.03)
        assertTrue("frame grew (${sel.frame.toList()})", sel.frame[2] - sel.frame[0] > w0 + 10f && sel.frame[3] - sel.frame[1] > h0 + 5f)
        assertEquals(1, h.count(NativeEngine.KIND_STROKE))

        // a new selection starts axis aligned again
        h.controller.clearSelection()
        lasso(20f, 20f, 560f, 370f)
        assertTrue(Affine.isIdentity(sel.frameM))
    }

    @Test
    fun textBoxWidthAfterAMoveFollowsTheFinger() {
        val id = NativeEngine.elementAdd(h.handle, NativeEngine.KIND_TEXT, floatArrayOf(1f, 0f, 0f, 1f, 150f, 250f), 200f, 30f, ElementJson.encodeToString(TextPayload.serializer(), TextPayload(text = "Width")), 0L)
        h.controller.refreshBoxes(h.slot(), force = true)
        h.controller.selectById(h.slot(), id)
        val sel = h.controller.selectionState
        // move it 100 pt to the right
        val cy = (sel.frame[1] + sel.frame[3]) / 2f
        val cx = (sel.frame[0] + sel.frame[2]) / 2f
        h.stroke(listOf(Pt(h.sx(cx), h.sy(cy)), Pt(h.sx(cx + 50f), h.sy(cy)), Pt(h.sx(cx + 100f), h.sy(cy))), screen = true, batch = 1)
        val moved = boxes().single().bounds
        assertEquals(250f - h.penSlop, moved[0], 1f)
        // pull the right edge handle 20 pt outwards
        val rx = Affine.mapX(sel.frameM, sel.frame[2], cy)
        val ry = Affine.mapY(sel.frameM, sel.frame[2], cy)
        assertEquals(SelectionGeometry.RIGHT, sel.hit(h.sx(rx), h.sy(ry)))
        h.stroke(listOf(Pt(h.sx(rx), h.sy(ry)), Pt(h.sx(rx + 10f), h.sy(ry)), Pt(h.sx(rx + 20f), h.sy(ry))), screen = true, batch = 1)
        val box = boxes().single()
        assertEquals("width follows the finger (${box.element.w})", 220f - h.penSlop, box.element.w, 1f)
        assertEquals(250f - h.penSlop, box.bounds[0], 2f)
    }

    @Test
    fun recolouringAMixedSelectionKeepsCharacterColours() {
        h.stroke(trace(150f, 200f, 250f, 200f))
        val red = 0xFFD9483B.toInt()
        val payload = TextPayload(text = "Hello world", spans = listOf(TextSpan(0, 5, color = red)))
        val id = NativeEngine.elementAdd(h.handle, NativeEngine.KIND_TEXT, floatArrayOf(1f, 0f, 0f, 1f, 150f, 250f), 200f, 30f, ElementJson.encodeToString(TextPayload.serializer(), payload), 0L)
        h.controller.refreshBoxes(h.slot(), force = true)
        lasso(120f, 170f, 380f, 300f)
        assertEquals(2, h.controller.selection.value!!.count)
        val blue = 0xFF1B4FD8.toInt()
        h.controller.recolorSelection(blue)
        val mixed = boxes().single().text!!
        assertEquals(blue, mixed.color)
        assertEquals("character colour kept", red, mixed.spans.single().color)

        // recolouring the text box alone is deliberate: the whole text takes the colour
        h.controller.selectById(h.slot(), id)
        h.controller.recolorSelection(blue)
        val alone = boxes().single().text!!
        assertTrue(alone.spans.all { it.color == null })
        // one undo step each
        h.controller.undo()
        assertEquals(red, boxes().single().text!!.spans.single().color)
    }

    @Test
    fun textEditingReportsHighlightAndKeepsLongPressInside() {
        val events = mutableListOf<EditorEvent>()
        h.controller.scope.launch { h.controller.events.collect { events += it } }
        tools { it.copy(active = Tool.TEXT) }
        h.tap(150f, 200f, kind = PointerKind.STYLUS)
        val et = editText()!!
        et.setText("Hello world")
        et.setSelection(0, 5)
        h.controller.applyTextFormat(TextFormat.Highlight(0xFFFFE14D.toInt()))
        assertEquals(0xFFFFE14D.toInt(), h.controller.textEdit.value!!.highlight)
        et.setSelection(8)
        assertNull(h.controller.textEdit.value!!.highlight)

        // a finger long press inside the box being edited belongs to the text field
        val box = h.controller.textEdit.value!!.bounds
        val inside = Pt(h.controller.toPageX(h.slot(), box.left + 20f), h.controller.toPageY(h.slot(), box.center.y))
        h.longPress(inside.x, inside.y)
        assertFalse(events.toString(), events.any { it is EditorEvent.ContextMenu })
        assertSame(et, editText())
        // outside, the canvas context menu opens
        h.longPress(400f, 330f)
        assertTrue(events.toString(), events.any { it is EditorEvent.ContextMenu })
    }

    @Test
    fun inkMutationsKeepParsedTextBoxes() {
        NativeEngine.elementAdd(h.handle, NativeEngine.KIND_TEXT, floatArrayOf(1f, 0f, 0f, 1f, 150f, 250f), 200f, 30f, ElementJson.encodeToString(TextPayload.serializer(), TextPayload(text = "Keep me")), 0L)
        h.controller.refreshBoxes(h.slot(), force = true)
        val item = h.slot().boxes.single()
        h.stroke(trace(100f, 100f, 300f, 120f))
        h.controller.undo()
        assertSame("box items survive ink edits (their text layout stays cached)", item, h.slot().boxes.single())
    }
}
