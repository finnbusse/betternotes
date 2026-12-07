package de.finnbusse.betternotes.feature.editor

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.captureScreenRoboImage
import de.finnbusse.betternotes.app.AppContainer
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.core.model.TextFont
import de.finnbusse.betternotes.core.model.PageSpec
import de.finnbusse.betternotes.core.model.PaperColors
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.feature.editor.canvas.CanvasEditorController
import de.finnbusse.betternotes.feature.editor.canvas.resetSettings
import de.finnbusse.betternotes.feature.editor.canvas.waitUntil
import de.finnbusse.betternotes.feature.editor.canvas.warmUpNativeGraphics
import de.finnbusse.betternotes.testing.Devices
import de.finnbusse.betternotes.testing.RealInk
import de.finnbusse.betternotes.testing.TestApp
import de.finnbusse.betternotes.testing.testContainer
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The real editor: chrome around the real canvas, showing a page written through the real engine. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = Devices.TABLET)
class EditorRealScreenshotTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private lateinit var app: AppContainer
    private var controller: CanvasEditorController? = null

    @After
    fun tearDown() {
        // The composition still collects Room flows until the rule closes the activity: keep the
        // in-memory database open (it is dropped with the container).
        controller?.dispose()
    }

    private fun show(name: String, dark: Boolean, paper: Int, pageText: Boolean = false) {
        warmUpNativeGraphics()
        app = testContainer()
        resetSettings(app)
        val doc = runBlocking {
            app.library.createDocument(DocumentType.NOTEBOOK, "Thermodynamics", spec = PageSpec(595f, 842f, PaperTemplate.RULED, paper))
        }
        val page = runBlocking { app.pages.getFirstPage(doc.id)!! }
        if (pageText) {
            // a little pencil in the margin next to the typed page
            RealInk.fill(app, doc.id, page.id) {
                RealInk.scribble(it, NativeEngine.BRUSH_PENCIL, 0xFF3A3A3C.toInt(), 1.6f, 380f, 540f, 520f, seed = 11f)
                RealInk.scribble(it, NativeEngine.BRUSH_PENCIL, 0xFF3A3A3C.toInt(), 1.6f, 380f, 500f, 560f, seed = 57f, tilt = 1.3f)
            }
        } else {
            RealInk.fill(app, doc.id, page.id)
        }
        val c = CanvasEditorController(app, doc.id, null)
        controller = c
        compose.setContent {
            TestApp(app, dark) {
                EditorScaffold(doc.id, c, onBack = {}, onSwitchDocument = {}, onOpenInNewWindow = {})
            }
        }
        compose.waitForIdle()
        waitUntil(message = "page") { c.slots.isNotEmpty() && c.slots[0].engine != null && c.host != null && c.viewport.hasSize }
        if (pageText) writePageText(c)
        // Render every visible tile before capturing (tiles arrive asynchronously).
        val probe = Bitmap.createBitmap(c.viewport.width.toInt().coerceAtLeast(1), c.viewport.height.toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        repeat(20) {
            c.renderer.drawPages(Canvas(probe))
            waitUntil(message = "tiles") { c.tiles.isIdle }
            compose.waitForIdle()
        }
        captureScreenRoboImage("build/outputs/roborazzi/$name.png")
    }

    /** Page text on the first page: one paragraph in each of the four fonts, typed through the editor. */
    private fun writePageText(c: CanvasEditorController) {
        c.startPageText()
        compose.waitForIdle()
        val fonts = listOf(
            TextFont.SANS to "Sans – Google Sans Flex. The first law states that the change in internal energy equals heat added minus work done.",
            TextFont.SERIF to "Serif – Newsreader. Energy is neither created nor destroyed; it only changes its form.",
            TextFont.MONO to "Mono – Google Sans Code. dU = δQ − δW",
            TextFont.HAND to "Handwriting – Caveat. Remember: sign convention for W!",
        )
        fonts.forEachIndexed { i, (font, line) ->
            val et = editText() ?: error("not editing")
            val start = et.selectionEnd
            et.text.insert(start, if (i < fonts.lastIndex) line + "\n" else line)
            et.setSelection(start, start + line.length)
            c.applyTextFormat(TextFormat.Font(font))
            et.setSelection(et.text.length)
            compose.waitForIdle()
            waitUntil(message = "flow settled") { !c.pageText.busy }
        }
        c.finishTextEditing()
        compose.waitForIdle()
        waitUntil(message = "editing finished") { !c.pageText.busy && c.textEdit.value == null }
    }

    private fun editText(): EditText? {
        fun find(v: View): EditText? = when (v) {
            is EditText -> v
            is ViewGroup -> (0 until v.childCount).firstNotNullOfOrNull { find(v.getChildAt(it)) }
            else -> null
        }
        return find(compose.activity.window.decorView)
    }

    @Test
    fun pageTextLight() = show("editor_real_page_text", dark = false, paper = PaperColors.WHITE, pageText = true)

    @Test
    fun pageTextDarkPaper() = show("editor_real_page_text_dark_paper", dark = true, paper = PaperColors.SLATE, pageText = true)

    @Test
    fun light() = show("editor_real_light", dark = false, paper = PaperColors.WHITE)

    @Test
    fun dark() = show("editor_real_dark", dark = true, paper = PaperColors.WHITE)

    @Test
    fun darkPaper() = show("editor_real_dark_paper", dark = true, paper = PaperColors.SLATE)
}
