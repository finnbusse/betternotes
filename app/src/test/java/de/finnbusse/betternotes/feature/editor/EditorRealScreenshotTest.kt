package de.finnbusse.betternotes.feature.editor

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.captureScreenRoboImage
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.core.model.DocumentType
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

    private fun show(name: String, dark: Boolean, paper: Int) {
        warmUpNativeGraphics()
        app = testContainer()
        resetSettings(app)
        val doc = runBlocking {
            app.library.createDocument(DocumentType.NOTEBOOK, "Thermodynamics", spec = PageSpec(595f, 842f, PaperTemplate.RULED, paper))
        }
        val page = runBlocking { app.pages.getFirstPage(doc.id)!! }
        RealInk.fill(app, doc.id, page.id)
        val c = CanvasEditorController(app, doc.id, null)
        controller = c
        compose.setContent {
            TestApp(app, dark) {
                EditorScaffold(doc.id, c, onBack = {}, onSwitchDocument = {}, onOpenInNewWindow = {})
            }
        }
        compose.waitForIdle()
        waitUntil(message = "page") { c.slots.isNotEmpty() && c.slots[0].engine != null && c.host != null && c.viewport.hasSize }
        // Render every visible tile before capturing (tiles arrive asynchronously).
        val probe = Bitmap.createBitmap(c.viewport.width.toInt().coerceAtLeast(1), c.viewport.height.toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        repeat(20) {
            c.renderer.drawPages(Canvas(probe))
            waitUntil(message = "tiles") { c.tiles.isIdle }
            compose.waitForIdle()
        }
        captureScreenRoboImage("build/outputs/roborazzi/$name.png")
    }

    @Test
    fun light() = show("editor_real_light", dark = false, paper = PaperColors.WHITE)

    @Test
    fun dark() = show("editor_real_dark", dark = true, paper = PaperColors.WHITE)

    @Test
    fun darkPaper() = show("editor_real_dark_paper", dark = true, paper = PaperColors.SLATE)
}
