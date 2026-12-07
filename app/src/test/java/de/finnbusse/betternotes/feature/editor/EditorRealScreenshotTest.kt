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

    private fun show(name: String, dark: Boolean, paper: Int, pageText: TextFont? = null) {
        warmUpNativeGraphics()
        app = testContainer()
        resetSettings(app)
        val doc = runBlocking {
            app.library.createDocument(DocumentType.NOTEBOOK, "Thermodynamics", spec = PageSpec(595f, 842f, PaperTemplate.RULED, paper))
        }
        val page = runBlocking { app.pages.getFirstPage(doc.id)!! }
        if (pageText != null) {
            // a little pencil in the margin next to the typed page
            RealInk.fill(app, doc.id, page.id) {
                RealInk.scribble(it, NativeEngine.BRUSH_PENCIL, 0xFF3A3A3C.toInt(), 1.4f, 300f, 530f, 254f, seed = 11f)
                RealInk.scribble(it, NativeEngine.BRUSH_PENCIL, 0xFF3A3A3C.toInt(), 1.4f, 300f, 470f, 274f, amp = 3f, seed = 57f, tilt = 1.3f)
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
        if (pageText != null) writePageText(c, pageText)
        // Render every visible tile before capturing (tiles arrive asynchronously).
        val probe = Bitmap.createBitmap(c.viewport.width.toInt().coerceAtLeast(1), c.viewport.height.toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        repeat(20) {
            c.renderer.drawPages(Canvas(probe))
            waitUntil(message = "tiles") { c.tiles.isIdle }
            compose.waitForIdle()
        }
        captureScreenRoboImage("build/outputs/roborazzi/$name.png")
    }

    /**
     * Page text on the first page in [font] (the font belongs to the whole story), typed through
     * the editor: a heading-like first line, a paragraph, a bulleted list and a closing line.
     */
    private fun writePageText(c: CanvasEditorController, font: TextFont) {
        c.startPageText()
        compose.waitForIdle()
        c.applyTextFormat(TextFormat.Font(font))
        val et = editText() ?: error("not editing")
        et.text.insert(0, "${fontName(font)} – the first law\n" +
            "The change in internal energy of a closed system equals the heat added to it minus the work it does. " +
            "Energy is neither created nor destroyed; it only changes its form.\n" +
            "Heat Q > 0 flows into the system\nWork W > 0 is done by the system\n" +
            "Sign conventions differ between physics and chemistry.")
        compose.waitForIdle()
        waitUntil(message = "flow settled") { !c.pageText.busy }
        c.finishTextEditing()
        compose.waitForIdle()
        waitUntil(message = "editing finished") { !c.pageText.busy && c.textEdit.value == null }
    }

    private fun fontName(font: TextFont) = when (font) {
        TextFont.SANS -> "Google Sans Flex"
        TextFont.SERIF -> "Newsreader"
        TextFont.MONO -> "Google Sans Code"
        TextFont.HAND -> "Caveat"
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
    fun pageTextSans() = show("editor_real_page_text_sans", dark = false, paper = PaperColors.WHITE, pageText = TextFont.SANS)

    @Test
    fun pageTextSerif() = show("editor_real_page_text_serif", dark = false, paper = PaperColors.WHITE, pageText = TextFont.SERIF)

    @Test
    fun pageTextMono() = show("editor_real_page_text_mono", dark = true, paper = PaperColors.WHITE, pageText = TextFont.MONO)

    @Test
    fun pageTextHand() = show("editor_real_page_text_hand", dark = false, paper = PaperColors.WHITE, pageText = TextFont.HAND)

    @Test
    fun pageTextDarkPaper() = show("editor_real_page_text_dark_paper", dark = true, paper = PaperColors.SLATE, pageText = TextFont.SERIF)

    @Test
    fun light() = show("editor_real_light", dark = false, paper = PaperColors.WHITE)

    @Test
    fun dark() = show("editor_real_dark", dark = true, paper = PaperColors.WHITE)

    @Test
    fun darkPaper() = show("editor_real_dark_paper", dark = true, paper = PaperColors.SLATE)
}
