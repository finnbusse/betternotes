package de.finnbusse.betternotes.feature.editor

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.captureScreenRoboImage
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.core.model.PageSpec
import de.finnbusse.betternotes.core.model.PaperColors
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.core.ui.components.BnListGroup
import de.finnbusse.betternotes.feature.editor.canvas.CanvasEditorController
import de.finnbusse.betternotes.feature.editor.canvas.EditorCanvas
import de.finnbusse.betternotes.feature.editor.canvas.MakeRoom
import de.finnbusse.betternotes.feature.editor.canvas.PageGuests
import de.finnbusse.betternotes.feature.editor.canvas.PointerKind
import de.finnbusse.betternotes.feature.editor.canvas.RoomHost
import de.finnbusse.betternotes.feature.editor.canvas.RoomStep
import de.finnbusse.betternotes.feature.editor.canvas.RoomTick
import de.finnbusse.betternotes.feature.editor.canvas.resetSettings
import de.finnbusse.betternotes.feature.editor.chrome.MakeRoomGrip
import de.finnbusse.betternotes.feature.editor.chrome.MeasurePillHost
import de.finnbusse.betternotes.feature.editor.chrome.MeasurePillState
import de.finnbusse.betternotes.feature.editor.chrome.MenuRow
import de.finnbusse.betternotes.feature.editor.chrome.PopoverMenu
import de.finnbusse.betternotes.feature.editor.chrome.rows.MakeRoomRow
import de.finnbusse.betternotes.testing.HandwrittenPage
import de.finnbusse.betternotes.testing.HandwrittenPage.STEP
import de.finnbusse.betternotes.testing.HandwrittenPage.line
import de.finnbusse.betternotes.testing.RealInk
import de.finnbusse.betternotes.testing.TestApp
import de.finnbusse.betternotes.testing.testContainer
import de.finnbusse.betternotes.testing.waitFor
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

private const val TABLET = "de-w1280dp-h800dp-land-xhdpi"
private const val PHONE = "de-w412dp-h915dp-port-xhdpi"

/** Making room as it is seen in the editor, on the seventh page of a notebook: real chrome, real ink. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = TABLET)
class MakeRoomScreenshotTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private lateinit var app: AppContainer
    private lateinit var c: CanvasEditorController
    private lateinit var room: MakeRoom
    private val pill = MeasurePillState()
    private lateinit var guests: PageGuests
    private var frame by mutableIntStateOf(0)
    private var steps = 0

    @After
    fun tearDown() {
        if (::room.isInitialized) room.dispose()
        if (::c.isInitialized) c.dispose()
    }

    private fun notebook(dark: Boolean = false, template: PaperTemplate = PaperTemplate.RULED, paper: Int = PaperColors.WHITE, behind: (Long) -> Unit = {}, write: (Long) -> Unit) {
        app = testContainer()
        resetSettings(app)
        val doc = runBlocking {
            app.library.createDocument(DocumentType.NOTEBOOK, "Physik Q2", spec = PageSpec(595f, 842f, template, paper)).also { d ->
                repeat(PAGES - 1) { app.pages.addPage(d.id, spec = PageSpec(595f, 842f, template, paper)) }
            }
        }
        val pages = runBlocking { app.pages.getPages(doc.id) }
        RealInk.fill(app, doc.id, pages[PAGE].id, write)
        RealInk.fill(app, doc.id, pages[PAGE + 1].id, behind)
        c = CanvasEditorController(app, doc.id, null)
        guests = PageGuests({ c.readOnly }) { frame++ }
        room = MakeRoom(
            c, guests, pill,
            object : RoomHost {
                override fun record(step: RoomStep) {
                    steps++
                }
                override fun tell(text: String, show: (() -> Unit)?) = Unit
                override fun feel(tick: RoomTick) = Unit
            },
        )
        compose.setContent {
            TestApp(app, dark) {
                EditorScaffold(doc.id, c, onBack = {}, onSwitchDocument = {}, onOpenInNewWindow = {}, canvas = { modifier, padding ->
                    Box(modifier) {
                        EditorCanvas(c, Modifier.fillMaxSize(), padding)
                        // what the canvas does itself, above its pages
                        Spacer(
                            Modifier.fillMaxSize().drawBehind {
                                if (frame >= 0) drawIntoCanvas {
                                    room.drawInk(it.nativeCanvas)
                                    guests.draw(it.nativeCanvas)
                                }
                            },
                        )
                        MakeRoomGrip(room.grip)
                        MeasurePillHost(pill, { listOf(Rect(0f, 0f, size(), c.viewport.padTop - 12f * c.density), Rect(0f, c.viewport.height - c.viewport.padBottom + 12f * c.density, size(), c.viewport.height.toFloat())) })
                    }
                })
            }
        }
        compose.waitForIdle()
        compose.waitFor("pages") { c.slots.size == PAGES && c.host != null && c.viewport.hasSize }
        c.scrollToPage(PAGE, animate = false)
        compose.waitFor("the page") { c.slots[PAGE].engine != null }
    }

    private fun size() = c.viewport.width.toFloat()

    /** Lays the page with its upper edge at [top] dp and its left one at [left] dp or in the middle, [scale] dp per pt large. */
    private fun view(top: Float, scale: Float = SCALE, left: Float = Float.NaN) {
        c.animator.stop()
        val vp = c.viewport
        vp.scale = scale * c.density
        vp.tx = (if (left.isNaN()) (vp.width - 595f * vp.scale) / 2 else left * c.density) - c.pageLeft(c.slots[PAGE]) * vp.scale
        vp.ty = top * c.density - c.pageTop(c.slots[PAGE]) * vp.scale
        c.onViewportChanged()
        c.onViewportSettled()
        room.reposition()
        guests.onViewSettled()
        tiles()
    }

    private fun tiles() {
        val probe = Bitmap.createBitmap(c.viewport.width, c.viewport.height, Bitmap.Config.ARGB_8888)
        repeat(12) {
            c.renderer.drawPages(Canvas(probe))
            room.checkLeaving()
            room.drawInk(Canvas(probe))
            compose.waitFor("tiles") { c.isRenderIdle && room.isIdle }
        }
    }

    private fun settle() {
        do {
            compose.waitFor("pictures") { room.isIdle }
            tiles()
        } while (guests.step(0.016f))
        room.reposition()
        frame++
        compose.waitForIdle()
    }

    private fun open(y: Float, x: Float = 300f) {
        val slot = c.slots[PAGE]
        room.look(c.toScreenX(slot, x), c.toScreenY(slot, y))
        compose.waitFor("a gap") { room.canOpen }
        check(room.open())
        settle()
    }

    /** Pulls by [by] pt; the finger stays there. */
    private fun pull(by: Float) {
        val (x, y) = room.grip.x to room.grip.y
        check(guests.claim(x, y, PointerKind.FINGER))
        for (i in 1..8) {
            guests.move(x, y + by * c.viewport.scale * i / 8)
            guests.step(0.016f)
        }
        settle()
    }

    private fun capture(name: String) {
        frame++
        compose.waitForIdle()
        captureScreenRoboImage("build/outputs/roborazzi/room_$name.png")
    }

    // ---------------------------------------------------------------- the pictures of the design

    @Test
    fun lightBeforeAndPulled() {
        notebook { HandwrittenPage.write(it, SHORTER) }
        view(TOP)
        open(line(6) + OFF)
        capture("before")
        pull(2 * STEP)
        capture("pulled")
    }

    @Test
    fun linesThatGoToANewPage() {
        notebook(behind = { HandwrittenPage.write(it, listOf(HandwrittenPage.NEXT_PAGE)) }) { HandwrittenPage.write(it) }
        view(END)
        open(line(19) - 1.5f)
        pull(3 * STEP)
        capture("to_new_page")
        guests.end(room.grip.x, room.grip.y, 0f, 0f, tap = false, cancelled = false)
        compose.waitFor("the new page") { steps == 1 && room.isIdle && c.slots.size == PAGES + 1 }
        pill.hide()
        settle()
        capture("after")
    }

    @Test
    fun blackPaperInLight() {
        notebook(paper = PaperColors.INK) { HandwrittenPage.write(it, SHORTER, ink = WHITE_INK) }
        view(TOP)
        open(line(6) + OFF)
        pull(2 * STEP)
        capture("black_paper_light")
    }

    @Test
    fun blackPaperInDark() {
        notebook(dark = true, paper = PaperColors.INK) { HandwrittenPage.write(it, SHORTER, ink = WHITE_INK) }
        view(TOP)
        open(line(6) + OFF)
        pull(2 * STEP)
        capture("black_paper_dark")
    }

    @Test
    fun darkWithPaleLines() {
        notebook(dark = true, paper = PaperColors.SLATE, behind = { HandwrittenPage.write(it, listOf(HandwrittenPage.NEXT_PAGE), ink = WHITE_INK) }) {
            HandwrittenPage.write(it, ink = WHITE_INK)
        }
        view(END)
        open(line(19) - 1.5f)
        pull(3 * STEP)
        capture("to_new_page_dark")
    }

    // ---------------------------------------------------------------- other papers

    @Test
    fun squared() {
        notebook(template = PaperTemplate.GRID) { HandwrittenPage.write(it, SHORTER) }
        view(TOP)
        open(line(6) + OFF)
        pull(3 * PaperTemplate.GRID.defaultSpacing)
        capture("squared")
    }

    @Test
    fun blank() {
        notebook(template = PaperTemplate.BLANK) { HandwrittenPage.write(it, SHORTER) }
        view(TOP)
        open(line(6) + OFF)
        pull(1.5f / 2.54f * 72f)
        capture("blank")
    }

    @Test
    fun twoColumns() {
        notebook(template = PaperTemplate.BLANK) {
            // one after the other, as a pupil writes them
            HandwrittenPage.write(it, SHORTER - 1, scale = 0.46f, dx = 20f, dy = 20f)
            HandwrittenPage.write(it, SHORTER - 1, scale = 0.46f, dx = 305f, dy = 20f, later = 3600)
        }
        view(TOP)
        open(line(6) * 0.46f + 24f, x = 420f)
        pull(60f)
        capture("two_columns")
    }

    @Test
    @Config(qualifiers = PHONE)
    fun phone() {
        notebook { HandwrittenPage.write(it, SHORTER) }
        view(74.7f, 1.064f, left = -36f)
        open(line(6) + OFF)
        pull(2 * STEP)
        capture("phone")
    }

    // ---------------------------------------------------------------- menu and movement

    @Test
    fun menu() {
        compose.setContent {
            TestApp(testContainer()) {
                Box(Modifier.padding(24.dp)) {
                    PopoverMenu(width = 232.dp) {
                        BnListGroup {
                            MenuRow("Textfeld", icon = R.drawable.ms_text_fields, onClick = {})
                            MenuRow("Haftnotiz", icon = R.drawable.ms_sticky_note_2, onClick = {})
                            MenuRow("Foto", icon = R.drawable.ms_image, onClick = {})
                            MakeRoomRow({})
                        }
                    }
                }
            }
        }
        captureScreenRoboImage("build/outputs/roborazzi/room_menu.png")
    }

    /** Frames of 16 ms one below the other: pulled over the way from one printed line to the next, and let go short of the second. */
    @Test
    @Config(qualifiers = "de-w800dp-h600dp-land-mdpi")
    fun filmOfAPull() {
        notebook { HandwrittenPage.write(it) }
        view(TOP, 1.2f)
        open(line(6) + OFF)
        val w = c.viewport.width
        val top = room.grip.y.toInt() - 30
        val strip = Bitmap.createBitmap(w, FILM_HEIGHT * FILM, Bitmap.Config.ARGB_8888)
        val screen = Bitmap.createBitmap(w, c.viewport.height, Bitmap.Config.ARGB_8888)
        val (x, y) = room.grip.x to room.grip.y
        check(guests.claim(x, y, PointerKind.FINGER))
        for (i in 0 until FILM) {
            val by = STEP * c.viewport.scale * (0.2f + 1.45f * i / PULLED)
            if (i < PULLED) guests.move(x, y + by) else if (i == PULLED) guests.end(x, y + by, 0f, 200f, tap = false, cancelled = false)
            guests.step(0.016f)
            c.renderer.drawPages(Canvas(screen))
            room.drawInk(Canvas(screen))
            guests.draw(Canvas(screen))
            Canvas(strip).drawBitmap(screen, android.graphics.Rect(0, top, w, top + FILM_HEIGHT - 4), android.graphics.Rect(0, i * FILM_HEIGHT, w, (i + 1) * FILM_HEIGHT - 4), null)
        }
        java.io.File("build/outputs/roborazzi").mkdirs()
        java.io.File("build/outputs/roborazzi/room_film.png").outputStream().use { strip.compress(Bitmap.CompressFormat.PNG, 100, it) }
        settle()
    }

    private companion object {
        /** Without the last two lines: two more fit on the page. */
        val SHORTER = HandwrittenPage.rows - listOf(27, 28)
        const val PAGES = 24
        const val PAGE = 6

        /** dp per pt; the upper edge of the page in dp when it begins, and when its end is in view. */
        const val SCALE = 1.69f
        const val TOP = 92f
        const val END = -970f

        /** Where the menu was opened, below a printed line (pt). */
        const val OFF = 7.8f
        const val WHITE_INK = 0xFFF1EFEA.toInt()
        const val FILM = 20
        const val PULLED = 10
        const val FILM_HEIGHT = 110
    }
}
