package de.finnbusse.betternotes.feature.editor.canvas

import android.graphics.Bitmap
import android.graphics.Color
import android.widget.EditText
import androidx.compose.ui.geometry.Offset
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.AppSettings
import de.finnbusse.betternotes.core.model.ElementJson
import de.finnbusse.betternotes.core.model.EraserMode
import de.finnbusse.betternotes.core.model.PageSpec
import de.finnbusse.betternotes.core.model.PaperColors
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.core.model.PenConfig
import de.finnbusse.betternotes.core.model.PenStyle
import de.finnbusse.betternotes.core.model.ShapeKind
import de.finnbusse.betternotes.core.model.TextPayload
import de.finnbusse.betternotes.core.model.Tool
import de.finnbusse.betternotes.core.model.ToolState
import de.finnbusse.betternotes.feature.editor.InkAdaption
import de.finnbusse.betternotes.feature.editor.TextFormat
import de.finnbusse.betternotes.feature.editor.render.InkContrast
import de.finnbusse.betternotes.feature.settings.backup.BackupManager
import de.finnbusse.betternotes.feature.settings.backup.RestoreResult
import de.finnbusse.betternotes.testing.Backdrops
import de.finnbusse.betternotes.testing.Devices
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

/**
 * The last word is the user's: ink and text are shown exactly in the chosen colour when he says
 * so, for everything (settings), for what a pen writes, and for what he selects.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = Devices.TABLET)
internal class InkOverrideE2ETest : BackdropCanvas() {
    private val light = InkContrast.ON_DARK
    private val red = 0xFFD9483B.toInt()
    private val c get() = h.controller

    private fun act(change: () -> Unit) {
        change()
        h.idle()
        waitUntil(message = "ground") { c.isRenderIdle }
    }

    private fun setting(adapt: Boolean) = act {
        // not blocking: a change of the tools still on its way to the same store needs the main thread
        app.scope.launch { app.settings.update { it.copy(adaptInk = adapt) } }
        waitUntil(message = "setting") { app.settings.settings.value.adaptInk == adapt }
    }

    private fun select(vararg ids: Long) = act {
        c.selectionState.clear()
        assertEquals(ids.size, NativeEngine.selectIds(h.handle, ids, FloatArray(4)))
        c.selectionState.refresh(h.slot())
    }

    private fun strokes(): LongArray {
        NativeEngine.selectAll(h.handle, NativeEngine.KIND_STROKE, FloatArray(4))
        return NativeEngine.selectionIds(h.handle).also { NativeEngine.selectionClear(h.handle, FloatArray(4)) }
    }

    private fun adaption() = c.selection.value!!.adaption
    private fun assertCanvas(what: String, expected: Int, x: Float, y: Float) = assertEquals("$what at $x, $y", hex(expected), hex(at(screen(), x, y)))
    private fun lit(b: Bitmap, l: Float, t: Float, r: Float, bottom: Float) = h.countPixels(b, l, t, r, bottom) { Color.red(it) > 190 && Color.green(it) > 190 && Color.blue(it) > 180 }

    private fun storedBytes(): ByteArray {
        runBlocking { assertTrue(app.pageStore.flushAll()) }
        return app.files.pageFile(docId, h.slot().id).readBytes()
    }

    @Test
    fun theSettingShowsEverythingAsChosenAtOnceAndChangesNothing() {
        openNotebook(PaperColors.INK)
        pen(black)
        line(60f, 200f, 540f, 200f)
        image("sheet.png", Backdrops.worksheet(), 200f, 120f, 330f, 100f)
        text("HHHHHHHH", 60f, 260f, 200f, 40f, size = 20f)
        val before = screen()
        assertCanvas("adapted", light, 100f, 200f)
        assertTrue(lit(before, 60f, 260f, 200f, 300f) > 100)
        val bytes = storedBytes()
        val thumb = runBlocking { app.thumbnails.load(page(), 595) }!!
        assertEquals(hex(light), hex(thumb.getPixel(100, 200)))

        setting(false)
        assertInk("as chosen, on the paper and on the image", black, 100f to 200f, 300f to 200f)
        assertEquals("the text too", 0, lit(screen(), 60f, 260f, 200f, 300f))
        val plain = runBlocking { app.thumbnails.load(page(), 595) }!!
        assertTrue("cached thumbnails follow", Color.red(plain.getPixel(100, 200)) < 60)

        setting(true)
        assertTrue("everything is back", screen().sameAs(before))
        assertEquals(hex(light), hex(runBlocking { app.thumbnails.load(page(), 595) }!!.getPixel(100, 200)))
        assertArrayEquals("nothing stored changed", bytes, storedBytes())
        // and while it is off the pen shows what it writes
        setting(false)
        val wet = line(60f, 330f, 540f, 330f, 300f to 330f)
        assertEquals(hex(black), hex(wet[0]))
    }

    @Test
    fun aPenWithoutAdaptingWritesExactlyItsColour() {
        openNotebook(PaperColors.INK)
        PenStyle.entries.forEachIndexed { i, style ->
            tools { it.copy(active = Tool.PEN, penStyle = style, adaptInk = false).withPen(PenConfig(black, 6f)) }
            val y = 80f + i * 30f
            val wet = line(60f, y, 540f, y, 300f to y)
            assertTrue("$style wet: ${hex(wet[0])}", Color.red(wet[0]) < 60)
            assertTrue("$style dry", Color.red(at(screen(), 300f, y)) < 60)
        }
        // a drawn shape and a stroke that snaps to one
        tools { it.copy(active = Tool.SHAPE, shapeKind = ShapeKind.LINE).withPen(PenConfig(black, 6f)) }
        line(60f, 220f, 540f, 220f)
        tools { it.copy(active = Tool.PEN, penStyle = PenStyle.FELT, holdToShape = true).withPen(PenConfig(black, 6f)) }
        h.stroke(trace(60f, 250f, 540f, 250f), holdMs = 900)
        assertInk("shapes", black, 300f to 220f, 300f to 250f)
        // text boxes: by a tap and from the menu
        tools { it.copy(active = Tool.TEXT) }
        h.stroke(listOf(Pt(80f, 300f)))
        assertTrue(c.textEditor.isEditing)
        assertTrue(c.textEditor.currentPayload()!!.exactColor)
        act { c.finishTextEditing() }
        c.insertText(TextPayload(), Offset(h.sx(80f), h.sy(300f)))
        assertTrue(c.textEditor.currentPayload()!!.exactColor)
        act { c.finishTextEditing() }
        assertFalse("part of the stored tool settings", runBlocking { waitUntil(message = "stored") { !app.settings.toolState.value.adaptInk }; app.settings.toolState.value.adaptInk })

        // switched on again it holds for what comes next; what was written stays
        tools { it.copy(active = Tool.PEN, adaptInk = true, holdToShape = false).withPen(PenConfig(black, 6f)) }
        line(60f, 340f, 540f, 340f)
        assertInk("adapts again", light, 300f to 340f)
        assertInk("exact as before", black, 300f to 220f)
    }

    @Test
    fun selectedInkAndTextIsSwitchedInOneStep() {
        openNotebook(PaperColors.INK)
        pen(black)
        line(60f, 200f, 540f, 200f)
        pen(red)
        line(60f, 230f, 540f, 230f)
        val text = text("HHHHHHHH", 60f, 260f, 200f, 40f, size = 20f)
        val (ink, coloured) = strokes().toList()

        select(coloured)
        assertEquals("coloured ink never adapts", InkAdaption.NONE, adaption())
        select(ink)
        assertEquals(InkAdaption.AUTOMATIC, adaption())
        select(text)
        assertEquals(InkAdaption.AUTOMATIC, adaption())
        assertEquals("the swatch of the text", black, c.selection.value!!.strokeColor)

        select(ink, coloured, text)
        assertEquals(InkAdaption.AUTOMATIC, adaption())
        val saved = storedBytes()
        act { c.setSelectionAdapts(false) }
        assertEquals(InkAdaption.EXACT, adaption())
        act { c.clearSelection() }
        assertInk("exact", black, 300f to 200f)
        assertInk("red is red", red, 300f to 230f)
        assertEquals(0, lit(screen(), 60f, 260f, 200f, 300f))
        assertFalse("a change of the notes", saved.contentEquals(storedBytes()))

        // one step back, one forward
        act { c.undo() }
        assertInk("undone", light, 300f to 200f)
        assertTrue(lit(screen(), 60f, 260f, 200f, 300f) > 100)
        act { c.redo() }
        assertInk("redone", black, 300f to 200f)
        assertEquals(0, lit(screen(), 60f, 260f, 200f, 300f))

        // a part of the selection adapts: the whole counts as automatic, and one tap makes it exact
        pen(black)
        line(60f, 330f, 540f, 330f)
        val new = strokes().first { it != ink && it != coloured }
        select(ink, new)
        assertEquals("mixed", InkAdaption.AUTOMATIC, adaption())
        act { c.setSelectionAdapts(false) }
        assertEquals(InkAdaption.EXACT, adaption())
        act { c.setSelectionAdapts(true) }
        assertEquals(InkAdaption.AUTOMATIC, adaption())
        act { c.clearSelection() }
        assertInk("automatic again", light, 300f to 200f, 300f to 330f)
    }

    @Test
    fun aSwatchChangesTheColourAndKeepsTheState() {
        openNotebook(PaperColors.INK)
        image("sheet.png", Backdrops.worksheet(), 200f, 120f, 330f, 230f)
        pen(black)
        line(60f, 200f, 540f, 200f)
        pen(red)
        line(60f, 320f, 540f, 320f)
        val (ink, coloured) = strokes().toList()
        select(ink)
        // two taps: whatever colour he wants at a place where the automatic is wrong
        act { c.setSelectionAdapts(false) }
        act { c.recolorSelection(white) }
        assertEquals(InkAdaption.EXACT, adaption())
        act { c.clearSelection() }
        assertInk("white, also on the white image", white, 100f to 200f, 300f to 200f)
        // the red stroke joins: exact as a whole, so it stays exact when it turns black
        select(ink, coloured)
        assertEquals(InkAdaption.EXACT, adaption())
        val steps = NativeEngine.pageRevision(h.handle)
        act { c.recolorSelection(black) }
        assertTrue(NativeEngine.pageRevision(h.handle) > steps)
        assertEquals(InkAdaption.EXACT, adaption())
        act { c.clearSelection() }
        assertInk("exactly black", black, 100f to 200f, 100f to 320f)
        act { c.undo() }
        assertInk("in one step", white, 100f to 200f)
        assertInk("in one step", red, 100f to 320f)
        // automatic ink stays automatic
        select(coloured)
        act { c.setSelectionAdapts(true) }
        act { c.recolorSelection(black) }
        assertEquals(InkAdaption.AUTOMATIC, adaption())
    }

    @Test
    fun exactInkStaysExactWhateverHappensToIt() {
        openNotebook(PaperColors.INK)
        tools { it.copy(adaptInk = false).withPen(PenConfig(black, 6f)) }
        line(60f, 80f, 540f, 80f)
        tools { it.copy(adaptInk = true) }
        // a part of it is erased
        tools { it.copy(active = Tool.ERASER, eraserMode = EraserMode.PIXEL, eraserRadius = 9f) }
        h.stroke(trace(300f, 60f, 300f, 100f))
        assertEquals(2, h.count(NativeEngine.KIND_STROKE))
        assertInk("both parts", black, 200f to 80f, 400f to 80f)
        // duplicated, moved
        select(*strokes())
        act { c.duplicateSelection() }
        act {
            NativeEngine.selectionTransform(h.handle, floatArrayOf(1f, 0f, 0f, 1f, 0f, 60f), FloatArray(4))
            c.applied(h.slot(), floatArrayOf(0f, 60f, 595f, 200f), 1)
        }
        assertEquals(InkAdaption.EXACT, adaption())
        // copied to another notebook with dark paper
        c.copySelection()
        act { c.clearSelection() }
        assertInk("the copy", black, 200f to 156f, 400f to 156f)
        runBlocking { assertTrue(app.pageStore.flushAll()) }
        val first = docId
        harness!!.close()
        docId = newNotebook(app, PaperColors.INK).id
        harness = CanvasHarness(app, docId)
        act { c.paste(Offset(h.sx(300f), h.sy(200f))) }
        assertEquals(InkAdaption.EXACT, adaption())
        act { c.clearSelection() }
        assertInk("pasted", black, 200f to 200f, 400f to 200f)
        runBlocking { assertTrue(app.pageStore.flushAll()) }
        harness!!.close()

        // backup and restore
        val backup = BackupManager(app)
        val archive = runBlocking { ByteArrayOutputStream().also { backup.exportTo(it) }.toByteArray() }
        runBlocking {
            app.library.deleteDocumentsPermanently(listOf(first))
            assertTrue(backup.restoreFrom(ByteArrayInputStream(archive), archive.size.toLong()) {} is RestoreResult.Success)
        }
        docId = first
        harness = CanvasHarness(app, docId)
        assertInk("restored", black, 200f to 80f, 400f to 80f, 200f to 156f)
        select(*strokes())
        assertEquals(InkAdaption.EXACT, adaption())
    }

    /** The text of all page-text frames, page by page. */
    private fun frames(): List<TextPayload> = c.slots.mapNotNull { ps ->
        c.loadNow(ps)
        c.refreshBoxes(ps, force = true)
        ps.boxes.firstOrNull { it.text?.flow != null }?.text
    }

    private fun type(text: String) {
        val field = (0 until h.view.childCount).map { h.view.getChildAt(it) }.filterIsInstance<EditText>().single()
        for (part in text.chunked(400)) {
            field.text.insert(field.selectionEnd, part)
            waitUntil(message = "flow settled") { h.idle(); !c.pageText.busy && c.slots.none { it.engine == null && c.pageText.wants(it.id) } }
        }
    }

    @Test
    fun pageTextCanBeExactOnAllItsPages() {
        openNotebook(PaperColors.WHITE)
        tools { it.copy(adaptInk = false) }
        c.startPageText()
        assertTrue("begun with a pen that does not adapt", c.textEditor.currentPayload()!!.exactColor)
        assertEquals(InkAdaption.EXACT, c.textEdit.value!!.adaption)
        type("Ein langer Aufsatz über das Licht. ".repeat(260))
        waitUntil(message = "second page") { h.idle(); c.slots.size > 1 }
        act { c.finishTextEditing() }
        waitUntil(message = "settled") { h.idle(); !c.pageText.busy }
        assertTrue(frames().size > 1)
        assertTrue("all its pages", frames().all { it.exactColor })
        // while it is edited it can be switched, and back
        act { c.scrollToPage(0, animate = false); c.startPageText() }
        act { c.applyTextFormat(TextFormat.Adapt(true)) }
        assertEquals(InkAdaption.AUTOMATIC, c.textEdit.value!!.adaption)
        act { c.finishTextEditing() }
        assertTrue(frames().none { it.exactColor })
        act { c.undo() }
        assertTrue("one step", frames().all { it.exactColor })
    }

    @Test
    fun editedTextIsShownAsItIsSwitched() {
        openNotebook(PaperColors.INK)
        val id = text("HHHHHHHH", 60f, 200f, 200f, 40f, size = 20f)
        assertTrue(lit(screen(), 60f, 200f, 200f, 240f) > 100)
        c.textEditor.edit(h.slot(), id)
        assertEquals(InkAdaption.AUTOMATIC, c.textEdit.value!!.adaption)
        act { c.applyTextFormat(TextFormat.Adapt(false)) }
        assertEquals(InkAdaption.EXACT, c.textEdit.value!!.adaption)
        act { c.finishTextEditing() }
        assertEquals("exactly black", 0, lit(screen(), 60f, 200f, 200f, 240f))
        act { c.undo() }
        assertTrue(lit(screen(), 60f, 200f, 200f, 240f) > 100)
        // text that is coloured as a whole never adapts
        val coloured = text("rot", 60f, 260f, 200f, 40f, color = red)
        c.textEditor.edit(h.slot(), coloured)
        assertEquals(InkAdaption.NONE, c.textEdit.value!!.adaption)
        act { c.finishTextEditing() }
    }

    @Test
    fun recolouringAnExactSelectionMakesItsTextExactToo() {
        openNotebook(PaperColors.INK)
        tools { it.copy(adaptInk = false).withPen(PenConfig(black, 6f)) }
        line(60f, 200f, 540f, 200f)
        val note = text("HHHHHHHH", 60f, 260f, 200f, 40f, size = 20f, color = red)
        select(strokes().single(), note)
        assertEquals(InkAdaption.EXACT, adaption())
        act { c.recolorSelection(black) }
        assertEquals("the state stays", InkAdaption.EXACT, adaption())
        act { c.clearSelection() }
        assertInk("ink", black, 300f to 200f)
        assertEquals("the text is black as well", 0, lit(screen(), 60f, 260f, 200f, 300f))
        act { c.undo() }
        val back = h.slot().boxes.single().text!!
        assertEquals("in one step", red to false, back.color to back.exactColor)
    }

    @Test
    fun textReadFromInkLooksLikeThatInk() {
        openNotebook(PaperColors.INK)
        for ((state, colour) in listOf(false to black, true to red, true to black, false to 0xFF5F6368.toInt())) {
            tools { it.copy(active = Tool.PEN, adaptInk = state).withPen(PenConfig(colour, 6f)) }
            line(60f, 200f, 300f, 200f)
            // the pen was put to something else since
            tools { it.copy(adaptInk = !state).withPen(PenConfig(0xFF1B4FD8.toInt(), 6f)) }
            select(*strokes())
            act { c.replaceSelectionWithText("Licht") }
            val box = h.slot().boxes.single().text!!
            assertEquals(hex(colour), hex(box.color))
            if (InkContrast.isNeutral(colour)) assertEquals("%08X".format(colour), !state, box.exactColor)
            act { c.deleteSelection() }
        }
    }

    @Test
    fun settingsAndNotesOfOlderVersionsAdapt() {
        fun without(json: String) = JsonObject(Json.parseToJsonElement(json).jsonObject - "adaptInk" - "exactColor").toString()
        assertTrue(ElementJson.decodeFromString(ToolState.serializer(), without(Json.encodeToString(ToolState.serializer(), ToolState()))).adaptInk)
        assertTrue(ElementJson.decodeFromString(AppSettings.serializer(), without(Json.encodeToString(AppSettings.serializer(), AppSettings()))).adaptInk)
        val text = ElementJson.encodeToString(TextPayload.serializer(), TextPayload(text = "alt"))
        assertFalse("text boxes that adapt are written as before", "exactColor" in text)
        assertFalse(ElementJson.decodeFromString(TextPayload.serializer(), without(text)).exactColor)
        assertTrue(PageSpec(1f, 1f, PaperTemplate.BLANK, PaperColors.WHITE).paperColor == PaperColors.WHITE)
    }
}
