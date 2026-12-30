package de.finnbusse.betternotes.feature.window

import android.graphics.Bitmap
import android.view.MotionEvent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.MainActivity
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.core.data.db.RecordingEntity
import de.finnbusse.betternotes.core.model.AppSettings
import de.finnbusse.betternotes.core.model.Tool
import de.finnbusse.betternotes.core.model.ToolState
import de.finnbusse.betternotes.core.model.ToolbarAnchor
import de.finnbusse.betternotes.feature.audio.AudioState
import de.finnbusse.betternotes.feature.editor.canvas.CanvasHostView
import de.finnbusse.betternotes.feature.editor.chrome.hasOptions
import de.finnbusse.betternotes.feature.editor.chrome.toolLabel
import de.finnbusse.betternotes.feature.share.OtherApp
import de.finnbusse.betternotes.feature.widget.WidgetTestLibrary
import de.finnbusse.betternotes.testing.Backdrops
import de.finnbusse.betternotes.testing.pretendAudio
import de.finnbusse.betternotes.testing.waitFor
import java.io.ByteArrayOutputStream
import kotlin.math.cos
import kotlin.math.sin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The editor with one notebook: its bars, tools, panels, menus and everything that is laid over the page. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = Windows.TABLET)
internal class EditorWindowTest : WindowWalk() {
    @Before
    fun fillTablet() {
        Robolectric.setupContentProvider(OtherApp::class.java, OtherApp.AUTHORITY)
        OtherApp.reset()
        library.fill()
        library.openTabs()
        runBlocking { app.settings.updateToolState { ToolState() } }
    }

    private val withPanel: (AppSettings) -> AppSettings = { it.copy(pagePanelExpanded = true) }

    @Test
    fun tabletBars() = walk("tablet", "editor_bars", set = withPanel) {
        bars()
        docks()
        modes()
        sheets()
    }

    @Test
    fun tabletPages() = walk("tablet", "editor_pages", set = withPanel) {
        pages()
        earlierStates()
    }

    @Test
    fun tabletTools() = walk("tablet", "editor_tools", set = withPanel) { tools() }

    @Test
    fun tabletPage() = walk("tablet", "editor_page", set = withPanel) {
        insert()
        text()
        selection()
        find()
        audio()
        others()
    }

    @Test
    @Config(qualifiers = Windows.PHONE)
    fun phoneBars() = walk("phone", "editor_bars") {
        bars()
        docks()
        modes()
        sheets()
        tools()
    }

    @Test
    @Config(qualifiers = Windows.PHONE)
    fun phonePage() = walk("phone", "editor_page") {
        pages()
        earlierStates()
        insert()
        text()
        selection()
        find()
        audio()
        others()
    }

    @Test
    @Config(qualifiers = Windows.SMALL_UPRIGHT)
    fun smallUpright() = walk("small_upright", "editor", dark = false, set = withPanel) { mainScreens() }

    @Test
    @Config(qualifiers = Windows.SMALL_LYING)
    fun smallLying() = walk("small_lying", "editor", dark = false, set = withPanel) { mainScreens() }

    @Test
    @Config(qualifiers = Windows.TABLET_ENGLISH)
    fun tabletEnglish() = walk("tablet_english_large", "editor", fontScale = 1.3f, set = withPanel) { mainScreens() }

    private fun mainScreens() {
        bars()
        sheets()
        tools()
        text()
        audio()
    }

    // ------------------------------------------------------------------ getting there

    /** Opens [title] from the notes; on a tablet the pages come beside it. */
    private fun open(title: String = PupilsLibrary.PHYSICS, page: Int? = null) {
        closeAll()
        hand(start(MainActivity.ACTION_NOTES))
        val id = library.id(title)
        hand(if (page == null) start(MainActivity.ACTION_OPEN, MainActivity.EXTRA_DOC_ID to id) else start(MainActivity.ACTION_OPEN, MainActivity.EXTRA_DOC_ID to id, MainActivity.EXTRA_PAGE_ID to library.pages(title)[page].id))
        awaitEditor(id)
        if (!isPhone) panel(open = true)
        rest()
    }

    /** The panel with the pages stands beside the page on a tablet, and comes over it on a phone. */
    private fun panel(open: Boolean) {
        if (isPhone) {
            if (open) {
                tap(R.string.action_more)
                tap(R.string.editor_pages)
            }
        } else if (isThere(said(R.string.editor_pages) and isChosen()) != open) {
            tap(R.string.editor_pages)
        }
    }

    /** Takes [tool]; the one that is in the hand already would show its options. */
    private fun take(tool: Tool) {
        if (canvas.controller.tools.active != tool) tap(toolLabel(tool))
    }

    /** The menu „Mehr“ has it under its short name on the phone. */
    private val find get() = named("„${text(R.string.editor_menu_find)}“", said(R.string.editor_menu_find) or said(R.string.editor_menu_find_short))

    private fun audio(state: AudioState) = app.pretendAudio(state)

    private val canvas: CanvasHostView get() = canvases().first()

    /** The middle of the visible page, and how large a point of it is, in px of the canvas. */
    private fun onPage(x: Float, y: Float): Pair<Float, Float> {
        val controller = canvas.controller
        val slot = controller.slots[controller.currentPageIndex.value]
        return controller.toScreenX(slot, x) to controller.toScreenY(slot, y)
    }

    private fun circle(x: Float, y: Float, radiusX: Float, radiusY: Float) {
        val host = canvas
        fun at(i: Int) = (Math.PI * 2 * i / 40).let { onPage(x + radiusX * cos(it).toFloat(), y + radiusY * sin(it).toFloat()) }
        compose.runOnUiThread {
            val first = at(0)
            hand.touch(host, 0, MotionEvent.TOOL_TYPE_STYLUS, first.first, first.second)
            for (i in 1..40) hand.slide(host, 0 to at(i))
            hand.lift(0)
        }
        settle(8)
    }

    private fun touchPage(x: Float, y: Float) {
        val host = canvas
        val (px, py) = onPage(x, y)
        compose.runOnUiThread { hand.pen(host, px, py, px, py, steps = 2) }
        settle(8)
    }

    /** The view rests at the end of the notebook. */
    private fun isAtEnd(host: CanvasHostView): Boolean {
        val view = host.controller.viewport
        val range = FloatArray(2)
        view.tyRange(view.scale, range)
        return view.ty <= range[0] + 1
    }

    // ------------------------------------------------------------------ bars and menus

    private fun bars() {
        part("nine tabs", { open() }) {
            keep(501, "editor")
            tap(R.string.action_more)
            keep(502, "more")
            tap(R.string.editor_pages_adjust)
            letPass(500)
            keep(503, "more_options")
        }
        part("a tab", { open() }) {
            hold(tab(PupilsLibrary.PHYSICS))
            keep(504, "tab_menu")
            back()
            tap(tab(PupilsLibrary.PHYSICS))
            keep(505, "rename")
        }
        if (!isPhone) {
            part("the first tabs", { open(WidgetTestLibrary.ANALYSIS) }) {
                keep(506, "first_tab")
            }
            part("a long title", { open(PupilsLibrary.ENDLESS) }) {
                keep(507, "long_title")
            }
        }
        part("another document", { open() }) {
            tap(R.string.editor_tab_open)
            keep(508, "open_document")
            type("Phys")
            keep(509, "open_document_search")
        }
    }

    private fun tab(title: String) = if (isPhone) said(title) else named("the tab „$title“", said(title) and atTop())

    private fun docks() {
        for ((i, anchor) in listOf(ToolbarAnchor.BOTTOM, ToolbarAnchor.START, ToolbarAnchor.END).withIndex()) {
            part("the toolbar at $anchor", {
                runBlocking { app.settings.update { it.copy(toolbarAnchor = anchor) } }
                open()
            }) {
                keep(510 + i * 3, "toolbar_${anchor.name.lowercase()}")
                tap(R.string.editor_tool_pen)
                keep(511 + i * 3, "toolbar_${anchor.name.lowercase()}_pen")
                back()
                tap(R.string.editor_insert)
                keep(512 + i * 3, "toolbar_${anchor.name.lowercase()}_insert")
                if (anchor != ToolbarAnchor.START) return@part
                back()
                take(Tool.LASER)
                tap(R.string.editor_tool_laser)
                keep(524, "toolbar_start_laser")
                back()
                take(Tool.PEN)
            }
        }
        runBlocking { app.settings.update { it.copy(toolbarAnchor = ToolbarAnchor.TOP) } }
        part("the toolbar on its way", { open() }) {
            way += "drag the grip of the toolbar to the left edge"
            drag(middle(said(R.string.editor_toolbar_collapse)), Offset(activity.dp(30f), activity.window.decorView.height / 2f), held = false) { keep(523, "toolbar_dragging") }
            runBlocking { app.settings.update { it.copy(toolbarAnchor = ToolbarAnchor.TOP) } }
        }
        part("the toolbar put away", { open() }) {
            tap(R.string.editor_toolbar_collapse)
            keep(519, "toolbar_collapsed")
            tap(R.string.editor_toolbar_expand)
        }
    }

    private fun modes() {
        part("reading", { open() }) {
            tap(R.string.action_more)
            tap(R.string.editor_read_mode)
            keep(520, "reading")
            tap(R.string.editor_read_mode_end)
        }
        part("nothing but the page", { open() }) {
            tap(R.string.action_more)
            if (isPhone) {
                tap(R.string.editor_pages_adjust)
                letPass(500)
            }
            tap(R.string.editor_menu_focus)
            keep(521, "focus")
            tap(R.string.editor_focus_exit)
        }
        part("without the pages", { open() }) {
            if (!isPhone) {
                panel(open = false)
                keep(522, "without_the_pages")
                panel(open = true)
            }
        }
    }

    private fun sheets() {
        part("the paper", { open() }) {
            tap(R.string.action_more)
            tap(R.string.editor_pages_adjust)
            letPass(500)
            tap(R.string.editor_paper_title)
            keep(525, "paper")
        }
        part("sharing", { open() }) {
            tap(R.string.action_more)
            tap(R.string.action_share)
            keep(526, "share")
            tap(R.string.editor_export_png)
            tap(R.string.editor_export_current)
            keep(527, "share_picture")
        }
    }

    // ------------------------------------------------------------------ pages

    private fun card(number: Int) = named("page $number", SemanticsMatcher("") { node ->
        node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().any { Regex("${text(R.string.editor_contents_page, number)}(\\D.*)?").matches(it) }
    })

    private fun pages() {
        part("the pages", {
            open()
            panel(open = true)
        }) {
            keep(530, "pages")
            tap(R.string.editor_pages_add)
            keep(531, "pages_add")
            tap(R.string.editor_pages_add_paper)
            keep(532, "pages_add_paper")
        }
        part("the pages in one row", {
            open()
            panel(open = true)
        }) {
            if (!isPhone) {
                tap(R.string.editor_pages_panel_strip)
                keep(533, "pages_strip")
                tap(R.string.editor_pages_panel_grid)
            }
        }
        part("bookmarks", {
            open()
            panel(open = true)
        }) {
            tap(R.string.editor_pages_bookmarks)
            keep(534, "pages_bookmarks")
            tap(R.string.editor_pages_bookmarks)
        }
        part("no bookmarks", {
            open(WidgetTestLibrary.ANALYSIS)
            panel(open = true)
        }) {
            tap(R.string.editor_pages_bookmarks)
            keep(535, "pages_no_bookmarks")
            tap(R.string.editor_pages_bookmarks)
        }
        part("choosing pages", {
            open()
            panel(open = true)
        }) {
            tap(R.string.editor_pages_select)
            keep(536, "pages_choosing")
            tap(card(2))
            keep(537, "pages_one")
            tap(card(3))
            tap(card(4))
            keep(538, "pages_three")
            if (!isThere(R.string.editor_pages_copy_to)) {
                tap(R.string.action_more)
                keep(539, "pages_three_more")
            }
            tap(R.string.editor_pages_copy_to)
            keep(540, "pages_copy_to")
        }
        part("the paper of some pages", {
            open()
            panel(open = true)
        }) {
            tap(R.string.editor_pages_select)
            tap(card(4))
            if (!isThere(R.string.editor_pages_paper)) tap(R.string.action_more)
            tap(R.string.editor_pages_paper)
            keep(541, "pages_paper")
        }
        part("deleting pages", {
            open()
            panel(open = true)
        }) {
            tap(R.string.editor_pages_select)
            tap(card(5))
            tap(card(6))
            if (!isThere(R.string.action_delete)) tap(R.string.action_more)
            tap(R.string.action_delete)
            keep(542, "pages_delete")
            tap(R.string.action_delete)
            keep(543, "pages_deleted")
            tap(R.string.action_undo)
            letPass(12_000)
        }
        part("a page on its way", {
            open()
            panel(open = true)
        }) {
            val second = library.pages(PupilsLibrary.PHYSICS)[1].id
            carry(card(2), card(4)) { keep(546, "pages_dragging") }
            compose.waitFor("the page at its new place") { library.pages(PupilsLibrary.PHYSICS)[3].id == second }
            open()
        }
        part("the contents of a PDF", {
            open(WidgetTestLibrary.SCRIPT)
            panel(open = true)
        }) {
            keep(544, "pdf")
            tap(R.string.editor_contents)
            keep(545, "pdf_contents")
        }
    }

    private val anEarlierState = named("an earlier state", SemanticsMatcher("") { node -> node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { TIME in it.text } })

    private fun earlierStates() {
        part("what a page was like before", {
            closeAll()
            hand(start(MainActivity.ACTION_NOTES))
            library.earlierPages()
            open(page = 0)
            panel(open = true)
        }) {
            tap(R.string.editor_pages_select)
            tap(card(1))
            if (!isThere(R.string.undo_states)) {
                tap(R.string.action_more)
                keep(550, "pages_one_more")
            }
            tap(R.string.undo_states)
            await(anEarlierState)
            keep(551, "earlier_states")
            tap(anEarlierState)
            keep(552, "earlier_state")
        }
    }

    // ------------------------------------------------------------------ tools

    private fun tools() {
        part("the pen", { open() }) {
            take(Tool.PEN)
            tap(R.string.editor_tool_pen)
            keep(560, "pen")
        }
        for ((i, tool) in listOf(Tool.HIGHLIGHTER, Tool.ERASER, Tool.LASSO, Tool.SHAPE, Tool.TEXT, Tool.LASER).withIndex()) {
            val name = tool.name.lowercase()
            part("the tool $name", { open() }) {
                take(tool)
                keep(561 + 2 * i, "tool_$name")
                if (!tool.hasOptions(fullStrip = true)) return@part
                tap(toolLabel(tool))
                keep(562 + 2 * i, "tool_${name}_options")
            }
        }
        part("a colour", { open() }) {
            take(Tool.PEN)
            tap(chosenColor())
            keep(575, "color")
        }
    }

    /** The colour the pen has now, among those beside the tools. */
    private fun chosenColor() = named("the chosen colour", containing(text(R.string.editor_color_value, "").trim().removeSuffix("#")) and isChosen())

    // ------------------------------------------------------------------ on the page

    private fun insert() {
        part("inserting", { open() }) {
            tap(R.string.editor_insert)
            keep(580, "insert")
        }
        part("stickers", { open() }) {
            tap(R.string.editor_insert)
            tap(R.string.editor_insert_sticker)
            keep(581, "stickers")
            tap(R.string.editor_insert_emoji)
            keep(582, "stickers_emoji")
            tap(R.string.editor_stickers_own)
            keep(583, "stickers_own")
        }
        part("a photo", { open(page = EMPTY) }) {
            tap(R.string.editor_insert)
            tap(R.string.editor_insert_photo)
            picked(OtherApp.offer("Versuch.jpg", ByteArrayOutputStream().also { Backdrops.worksheet().compress(Bitmap.CompressFormat.JPEG, 80, it) }.toByteArray()))
            await(R.string.editor_selection_crop)
            keep(584, "picture_selected")
            tap(R.string.editor_selection_crop)
            keep(585, "picture_crop")
            tap(R.string.action_cancel)
        }
    }

    private fun text() {
        part("writing with the keyboard", { open(page = EMPTY + 1) }) {
            tap(R.string.editor_insert)
            tap(R.string.editor_insert_text)
            typeOnPage("Der waagerechte Wurf setzt sich aus zwei Bewegungen zusammen.")
            keyboard(340)
            keep(590, "text")
            val menus = listOf(
                R.string.editor_text_color to "color", R.string.editor_text_highlight to "highlight", R.string.editor_text_align to "align",
                R.string.editor_text_list to "list", R.string.editor_text_font to "font",
            )
            menus.forEachIndexed { i, (label, name) ->
                tap(label)
                keep(591 + i, "text_$name")
                // each touch of this one moves the text on, it has no menu
                if (label != R.string.editor_text_align) back()
            }
            keyboard(0)
            tap(R.string.action_done)
            keep(596, "text_done")
        }
        part("a note", { open(page = EMPTY + 2) }) {
            tap(R.string.editor_insert)
            tap(R.string.editor_insert_sticky)
            typeOnPage("Klausur am 14.12.!")
            keyboard(340)
            keep(597, "note")
            tap(R.string.editor_text_note)
            keep(598, "note_color")
            back()
            keyboard(0)
            tap(R.string.action_done)
        }
        part("text over the whole page", { open(page = EMPTY + 3) }) {
            tap(R.string.editor_insert)
            tap(R.string.editor_insert_page_text)
            typeOnPage("Zusammenfassung\nEin waagerechter Wurf besteht aus einer gleichförmigen Bewegung zur Seite und einem freien Fall nach unten.")
            keyboard(340)
            keep(599, "page_text")
            keyboard(0)
            tap(R.string.action_done)
        }
    }

    private fun selection() {
        part("ink in the lasso", { open(page = 0) }) {
            take(Tool.LASSO)
            circle(260f, 250f, 190f, 90f)
            await(R.string.editor_selection_cut)
            keep(600, "selection")
            tap(R.string.action_more)
            keep(601, "selection_more")
            back()
            tap(R.string.editor_selection_color)
            keep(602, "selection_color")
            tap(R.string.editor_selection_thicker)
            keep(603, "selection_thicker")
            tap(R.string.action_back)
            tap(R.string.editor_selection_copy)
            letPass(3_000)
        }
        part("what is copied", { open(page = EMPTY) }) {
            holdPage(300f, 270f)
            await(R.string.editor_insert_sticky)
            keep(604, "paste")
        }
        part("the pen again", { open() }) { take(Tool.PEN) }
    }

    /** A finger rests on the page until its menu comes. */
    private fun holdPage(x: Float, y: Float) {
        way += "hold the page"
        val host = canvas
        val (px, py) = onPage(x, y)
        compose.runOnUiThread { hand.touch(host, 0, MotionEvent.TOOL_TYPE_FINGER, px, py) }
        settle(30)
        compose.runOnUiThread { hand.lift(0) }
        settle(8)
    }

    private fun find() {
        part("searching in the notebook", { open(page = 0) }) {
            tap(R.string.action_more)
            tap(find)
            keep(610, "find")
            type("Energie")
            letPass(600)
            await(R.string.editor_find_kind_handwriting)
            keep(611, "find_found")
            keyboard(340)
            keep(612, "find_with_keyboard")
            keyboard(0)
            type("Photosynthese", replace = true)
            letPass(600)
            await(R.string.editor_find_none)
            keep(613, "find_nothing")
            tap(R.string.action_close)
        }
    }

    private fun recordings() {
        if (!isThere(R.string.editor_audio)) {
            tap(R.string.action_more)
            tap(R.string.audio_recordings)
        } else {
            tap(R.string.editor_audio)
        }
    }

    private fun audio() {
        val id = library.id(PupilsLibrary.PHYSICS)
        part("recordings", { open() }) {
            recordings()
            keep(620, "recordings")
            tap(R.string.audio_more_options)
            keep(621, "recording_menu")
            tap(R.string.action_rename)
            keep(622, "recording_rename")
            closeAll()
        }
        part("deleting a recording", { open() }) {
            recordings()
            tap(R.string.audio_more_options)
            tap(R.string.action_delete)
            keep(623, "recording_delete")
        }
        part("no recordings", { open(WidgetTestLibrary.ANALYSIS) }) {
            recordings()
            keep(624, "recordings_none")
        }
        part("recording", { open() }) {
            audio(AudioState.Recording(id, "r", 0, 134_000, 0.6f, paused = false))
            keep(625, "recording")
            audio(AudioState.Recording(id, "r", 0, 134_000, 0f, paused = true))
            keep(626, "recording_paused")
            recordings()
            keep(627, "recordings_while_recording")
            closeAll()
        }
        part("a recording is saved", { audio(AudioState.Idle) }) {
            keep(629, "recording_saved")
            letPass(12_000)
        }
        part("playing", { open() }) {
            audio(AudioState.Playing(RecordingEntity("rec1", id, null, "Stunde vom Montag", "rec1.m4a", 0, 2_712_000), 612_000, playing = true))
            keep(628, "playing")
            audio(AudioState.Idle)
        }
    }

    private fun others() {
        part("a whiteboard", { open(WidgetTestLibrary.IDEAS) }) {
            keep(630, "whiteboard")
            tap(R.string.action_more)
            keep(631, "whiteboard_more")
        }
        part("a new notebook", {
            closeAll()
            hand(start(MainActivity.ACTION_NEW_NOTEBOOK))
        }) {
            val id = runBlocking { app.library.observeTabs().first() }.last().docId
            awaitEditor(id)
            if (!isPhone) panel(open = true)
            keep(632, "new_notebook")
        }
        part("pulling on after the last page", { open(PupilsLibrary.SINGLE) }) {
            val host = canvas
            val x = host.width / 2f
            val low = host.height * 0.75f
            way += "to the end of the page"
            repeat(5) { if (!isAtEnd(host)) compose.runOnUiThread { hand.finger(host, x, low, x, host.height * 0.25f) }.also { settle(12) } }
            fun pull(from: Float, to: Float) = compose.runOnUiThread {
                for (i in 1..40) hand.slide(host, 0 to (x to low - activity.dp(from + (to - from) * i / 40)))
            }
            way += "pull on"
            compose.runOnUiThread { hand.touch(host, 0, MotionEvent.TOOL_TYPE_FINGER, x, low) }
            pull(0f, 70f)
            keep(635, "new_page_pull")
            pull(70f, 150f)
            keep(636, "new_page_far_enough")
            way += "let go"
            compose.runOnUiThread { hand.lift(0) }
            compose.waitFor("the new page") { library.pages(PupilsLibrary.SINGLE).size == 2 }
            keep(637, "new_page_added")
        }
        part("the first time a pen is seen", {
            runBlocking { app.settings.update { it.copy(stylusSeen = false) } }
            open(page = 8)
        }) {
            take(Tool.PEN)
            touchPage(200f, 200f)
            await(R.string.editor_stylus_hint)
            keep(633, "pen_seen")
            tap(R.string.action_ok)
        }
        part("one tab", {
            runBlocking { for (tab in app.library.observeTabs().first()) if (tab.docId != library.id(PupilsLibrary.PHYSICS)) app.library.closeTab(tab.docId) }
            open()
        }) {
            keep(634, "one_tab")
        }
        part("what a whiteboard was like before", {
            closeAll()
            hand(start(MainActivity.ACTION_NOTES))
            library.earlierBoards()
            open(WidgetTestLibrary.IDEAS)
        }) {
            tap(R.string.action_more)
            tap(R.string.editor_whiteboard_adjust)
            letPass(500)
            tap(R.string.undo_states)
            await(anEarlierState)
            keep(638, "whiteboard_earlier_states")
        }
    }

    private companion object {
        /** The first page of [PupilsLibrary.PHYSICS] nothing is written on yet. */
        const val EMPTY = 15
        val TIME = Regex(", \\d+:\\d\\d")
    }
}
