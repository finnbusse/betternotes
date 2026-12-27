package de.finnbusse.betternotes.feature.window

import android.view.MotionEvent
import androidx.compose.ui.geometry.Offset
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.MainActivity
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.core.data.db.RecordingEntity
import de.finnbusse.betternotes.core.model.AppSettings
import de.finnbusse.betternotes.core.model.Tool
import de.finnbusse.betternotes.core.model.ToolState
import de.finnbusse.betternotes.feature.audio.AudioState
import de.finnbusse.betternotes.feature.editor.canvas.CanvasHostView
import de.finnbusse.betternotes.feature.editor.chrome.toolLabel
import de.finnbusse.betternotes.feature.editor.graph.GraphLine
import de.finnbusse.betternotes.feature.editor.graph.GraphSession
import de.finnbusse.betternotes.feature.editor.graph.keys
import de.finnbusse.betternotes.feature.widget.WidgetTestLibrary
import de.finnbusse.betternotes.testing.pretendAudio
import de.finnbusse.betternotes.testing.waitFor
import kotlinx.coroutines.runBlocking
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The set square, making room, and a graph with its keyboard beside whatever else can be there. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = Windows.TABLET)
internal class GraphWindowTest : WindowWalk() {
    @Before
    fun fillTablet() {
        library.fill()
        library.openTabs()
        runBlocking { app.settings.updateToolState { ToolState() } }
    }

    private val strip: (AppSettings) -> AppSettings = { it.copy(pagePanelExpanded = false) }

    @Test
    fun tablet() = walk("tablet", "graph", set = strip) { all() }

    @Test
    @Config(qualifiers = Windows.TABLET_ENGLISH)
    fun tabletEnglish() = walk("tablet_english_large", "graph", dark = false, fontScale = 1.3f, set = strip) { all() }

    @Test
    @Config(qualifiers = Windows.PHONE)
    fun phone() = walk("phone", "graph") { all() }

    @Test
    @Config(qualifiers = Windows.PHONE_LYING)
    fun phoneLying() = walk("phone_lying", "graph") { all() }

    @Test
    @Config(qualifiers = Windows.SMALL_UPRIGHT)
    fun smallUpright() = walk("small_upright", "graph", dark = false, set = strip) { all() }

    @Test
    @Config(qualifiers = Windows.SMALL_LYING)
    fun smallLying() = walk("small_lying", "graph", set = strip) { withSound() }

    private fun all() {
        square()
        room()
        graph()
        withSound()
        if (!isPhone) besideAnother()
    }

    // ------------------------------------------------------------------- the parts

    private fun square() = part("the set square", ::open) {
        shapes()
        keep(800, "shapes")
        tap(R.string.set_square)
        compose.waitFor("the set square") { canvas.controller.setSquare.square != null }
        keep(801, "square")
    }

    private fun room() = part("making room", { open(page = 5) }) {
        hold(canvas.run { width * .55f to height * .7f })
        await(R.string.room_make)
        keep(810, "page_menu")
        tap(R.string.room_make)
        val grip = canvas.controller.makeRoom.grip
        compose.waitFor("the line") { grip.isShown }
        keep(811, "room")
        val by = 51f * canvas.controller.viewport.scale
        pull(grip.x to grip.y, dy = by) { keep(812, "room_pulled") }
        keep(813, "room_made")
    }

    private fun graph() {
        part("a graph with sliders", { begin("a x² + b") }) {
            keep(820, "graph_sliders")
            pull(knob('a'), dx = 60f) { keep(821, "graph_knob") }
            letPass(2_000)
            change { addFunction() }
            press("sin x")
            change { addDerivative(lines[0] as GraphLine.Function) }
            change { addTangent(lines[0] as GraphLine.Function) }
            keep(822, "graph_four")
        }
        part("its colour", { begin("x² − 3") }) {
            tap(text(R.string.graph_color_of, "f"))
            keep(823, "graph_color")
        }
        part("its units", { begin("x² − 3") }) {
            tap(R.string.graph_units)
            keep(824, "graph_units")
        }
        part("a mistake", { begin("2 · ( x + 3 −") }) {
            tap(R.string.action_done)
            keep(825, "graph_mistake")
        }
        part("the letters of a key", { begin("x") }) {
            // some keyboards have a key for each letter, the others one for all
            val named = said(text(R.string.graph_key_letter, "c"))
            val key = middle(if (isThere(named)) named else named("the key of the letters", describedAs(text(R.string.graph_key_letter, "").trim())))
            drag(key, key + Offset(6f, 0f)) { keep(826, "graph_letters") }
        }
        part("thrown away", { begin("a x² − 3") }) {
            tap(R.string.action_cancel)
            await(R.string.graph_discarded)
            keep(827, "graph_discarded")
        }
        part("done", { begin("a x² + b") }) {
            tap(R.string.action_done)
            letPass(2_000)
            keep(828, "graph_done")
            val spot = canvas.controller.knobs.spotsOf(slot()).first()
            pull(onPage(spot.x, spot.y), dx = 70f) { keep(829, "graph_done_knob") }
        }
    }

    /** The bar of a recording and that of the player, beside the keyboard: with free room beside the graph, and with none. */
    private fun withSound() {
        val id = library.id(PupilsLibrary.PHYSICS)
        for ((n, kind) in listOf(840 to "", 842 to "_page_full")) {
            part("while recording$kind", { app.pretendAudio(AudioState.Recording(id, "r", 0, 134_000, 0.6f, paused = false)); begin("a x² + b") }) { keep(n, "graph_recording$kind") }
            app.pretendAudio(AudioState.Idle)
            part("while playing$kind", {
                begin("a x² + b")
                app.pretendAudio(AudioState.Playing(RecordingEntity("rec1", id, null, "Stunde vom Montag", "rec1.m4a", 0, 2_712_000), 612_000, playing = true))
            }) {
                keep(n + 1, "graph_playing$kind")
                if (kind.isEmpty()) tap(R.string.action_done)
            }
            app.pretendAudio(AudioState.Idle)
        }
    }

    private fun besideAnother() = part("beside another notebook", { open(page = 4, pages = false) }) {
        tap(R.string.action_more)
        tap(R.string.editor_split_choose)
        tap(R.string.editor_chooser_all)
        tap(named("the notebook", said(WidgetTestLibrary.BIOLOGY) and !atTop()), first = true)
        awaitEditor(library.id(WidgetTestLibrary.BIOLOGY))
        rest()
        shapes()
        tap(R.string.graph_axes_title)
        compose.waitFor("the keyboard") { canvases().any { it.controller.graphs.session != null } }
        settle(12)
        press("a x² + b")
        keep(850, "graph_in_a_half")
    }

    // --------------------------------------------------------------- what is done

    private fun open() = open(page = 4)

    /** The notebook at its page [page], beside the panel of its [pages] or without that. */
    private fun open(page: Int, pages: Boolean = !isPhone) {
        // a part before this one may have left a graph, and an offer to bring it back goes along with whoever leaves
        val left = canvases().filter { it.controller.graphs.session != null }
        for (host in left) compose.runOnUiThread { host.controller.graphs.cancel() }
        if (left.isEmpty()) settle(4) else letPass(12_000)
        closeAll()
        hand(start(MainActivity.ACTION_NOTES))
        val id = library.id(PupilsLibrary.PHYSICS)
        hand(start(MainActivity.ACTION_OPEN, MainActivity.EXTRA_DOC_ID to id, MainActivity.EXTRA_PAGE_ID to library.pages(PupilsLibrary.PHYSICS)[page].id))
        awaitEditor(id)
        if (!isPhone && pages != isThere(said(R.string.editor_pages) and isChosen())) tap(R.string.editor_pages)
        rest()
    }

    private fun shapes() {
        if (canvases().none { it.controller.tools.active == Tool.SHAPE }) tap(toolLabel(Tool.SHAPE))
        tap(toolLabel(Tool.SHAPE))
    }

    private fun begin(formula: String) {
        open()
        shapes()
        tap(R.string.graph_axes_title)
        compose.waitFor("the keyboard") { canvas.controller.graphs.session != null }
        settle(12)
        press(formula)
    }

    private val canvas: CanvasHostView get() = canvases().first()
    private val session: GraphSession get() = canvases().firstNotNullOf { it.controller.graphs.session }

    private fun change(how: GraphSession.() -> Unit) {
        compose.runOnUiThread { session.how() }
        settle(6)
    }

    private fun press(formula: String) = change { keys(formula).forEach { type(it) } }

    private fun slot() = canvas.controller.run { slots[currentPageIndex.value] }
    private fun onPage(x: Float, y: Float): Pair<Float, Float> = canvas.controller.run { slot().let { toScreenX(it, x) to toScreenY(it, y) } }

    private fun knob(letter: Char): Pair<Float, Float> = session.run {
        val slider = sliders.first { it.letter == letter }
        onPage(originX + slider.place!!.x + slider.value.value.toFloat() * GraphSession.CENTIMETRE, originY + slider.place!!.y)
    }

    /** A finger rests [at] a point of the canvas until the menu of the page comes. */
    private fun hold(at: Pair<Float, Float>) {
        val host = canvas
        compose.runOnUiThread { hand.touch(host, 0, MotionEvent.TOOL_TYPE_FINGER, at.first, at.second) }
        settle(30)
        compose.runOnUiThread { hand.lift(0) }
        settle(8)
    }

    /** A finger goes so many px from a point of the canvas; [held] is what is seen of it before it is lifted. */
    private fun pull(from: Pair<Float, Float>, dx: Float = 0f, dy: Float = 0f, held: () -> Unit) {
        val host = canvas
        compose.runOnUiThread {
            hand.touch(host, 0, MotionEvent.TOOL_TYPE_FINGER, from.first, from.second)
            for (i in 1..24) hand.slide(host, 0 to (from.first + dx * i / 24 to from.second + dy * i / 24))
        }
        settle(4)
        held()
        compose.runOnUiThread { hand.lift(0) }
        letPass(1_500)
        settle(6)
    }
}
