package de.finnbusse.betternotes.feature.editor

import android.view.ViewGroup
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.core.model.ToolbarAnchor
import de.finnbusse.betternotes.feature.audio.AudioState
import de.finnbusse.betternotes.testing.Devices
import de.finnbusse.betternotes.testing.pretendAudio
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** What the page panel, the keyboard and the bars leave of two halves: each stays large enough to work in, and what one looks for is in sight. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "de-${Devices.TABLET}")
internal class SplitRoomE2ETest : SplitTouchBase() {
    private fun two(fraction: Float = 0.5f, more: () -> Unit = {}) {
        open(SplitViewState(), content = more)
        act { open(b.id); settleAt(fraction) }
        rest()
    }

    private fun ask(more: () -> Unit = {}) {
        open(SplitViewState(), content = more)
        act { choose(SplitSide.END) }
        rest()
        assertTrue(isThere(hasText("Was kommt dazu?")))
    }

    private fun places(matcher: SemanticsMatcher): List<Rect> = compose.onAllNodes(matcher).fetchSemanticsNodes().map { it.boundsInWindow }
    private fun isThere(matcher: SemanticsMatcher) = places(matcher).isNotEmpty()
    private fun shown() = canvases().map { it.controller.docId }

    private fun press(matcher: SemanticsMatcher) {
        val node = compose.onAllNodes(matcher and hasClickAction()).fetchSemanticsNodes().first()
        compose.runOnUiThread { node.config[SemanticsActions.OnClick].action!!() }
        rest()
    }

    /** The page number of the half with the notebook called [title]. */
    private fun number(title: String) = hasContentDescription(title) and hasText("1 / 1")
    private fun pages() = press(hasContentDescription(text(R.string.editor_pages)))

    /** Where the panel begins; the edge of the window without it. */
    private fun panel() = places(hasText("Seiten") and hasClickAction().not()).singleOrNull()?.left ?: window.width.toFloat()
    private fun hasPanel() = panel() < window.width

    private fun keyboard(height: Int) {
        val ime = WindowInsetsCompat.Type.ime()
        val insets = WindowInsetsCompat.Builder().setInsets(ime, Insets.of(0, 0, 0, height)).setVisible(ime, height > 0).build()
        compose.runOnUiThread {
            val content = compose.activity.findViewById<ViewGroup>(android.R.id.content)
            // Also when a view that has just come asks for them.
            ViewCompat.setOnApplyWindowInsetsListener(content) { _, _ -> insets }
            ViewCompat.dispatchApplyWindowInsets(content, insets)
        }
        rest()
    }

    private fun audio(state: AudioState) {
        app.pretendAudio(state)
        rest()
    }

    private fun recording(docId: String, paused: Boolean = false) = AudioState.Recording(docId, "r", 0, 134_000, 0.6f, paused)

    /** While the keyboard is there for the search of the chooser, nothing lies over the field and what it finds; the other notebook keeps its room. */
    @Test
    fun theSearchStaysInSightAboveTheKeyboard() {
        ask { notebook("Chemie", PaperTemplate.DOTTED) }
        for (anchor in listOf(ToolbarAnchor.BOTTOM, ToolbarAnchor.TOP, ToolbarAnchor.START)) {
            act { choose(SplitSide.END) }
            runBlocking { app.settings.update { it.copy(toolbarAnchor = anchor) } }
            rest()
            press(hasText("Alle Hefte"))
            val room = of(a.id)!!.controller.viewport.padBottom
            keyboard(420)
            awaitNode(hasSetTextAction()).performTextInput("Chem")
            rest()
            val field = places(hasSetTextAction()).single()
            val hit = places(hasText("Chemie") and hasSetTextAction().not()).first()
            val chrome = listOf(R.string.editor_tool_pen, R.string.editor_tool_eraser, R.string.editor_tool_text, R.string.editor_tool_pan)
                .flatMap { places(hasContentDescription(text(it), substring = true) and hasClickAction()) } + places(number("Mechanik"))
            for (place in listOf(field, hit)) {
                assertTrue("$anchor: $place is above the keyboard", place.bottom <= 800 - 420)
                assertTrue("$anchor: nothing of $chrome lies on $place", chrome.none(place::overlaps))
            }
            assertEquals("$anchor: the page beside it stays as it is", room, of(a.id)!!.controller.viewport.padBottom, 0.5f)
            keyboard(0)
            assertTrue("$anchor: everything is back", isThere(number("Mechanik")) && isThere(hasContentDescription(text(R.string.editor_tool_eraser), substring = true)))
            act { stopChoosing() }
            rest()
        }
    }

    /** Under the keyboard there is no room for a search: the lower half gets some above it, and the page in the upper one stays where it is. */
    @Test
    @Config(qualifiers = "de-w800dp-h1280dp-port-mdpi")
    fun uprightTheSearchHasRoomAboveTheKeyboard() {
        ask { notebook("Chemie", PaperTemplate.DOTTED) }
        press(hasText("Alle Hefte"))
        val page = of(a.id)!!
        val before = page.height
        fun look() = page.controller.viewport.run { listOf(docX(0f), docY(0f), scale) }
        val seen = look()
        keyboard(540)
        awaitNode(hasSetTextAction()).performTextInput("Chem")
        rest()
        val field = places(hasSetTextAction()).single()
        val hit = places(hasText("Chemie") and hasSetTextAction().not()).first()
        assertTrue("$field, $hit", field.height >= 40f && field.bottom < hit.top && hit.bottom <= 1280 - 540)
        val less = page.height
        assertTrue("both halves share what is left", less < before - 200)
        assertEquals("nothing moves in the upper one", seen, look())
        press(hasText("Chemie") and hasSetTextAction().not())
        assertTrue(shown().size == 2 && split.choosing == null)
        assertEquals("the halves go with the keyboard", less, page.height)
        keyboard(0)
        assertEquals(before, page.height)
        assertEquals(seen, look())
    }

    /** Beside the question one goes on working, with a keyboard too: then it is there for the page. */
    @Test
    fun oneMayTypeBesideTheQuestion() {
        ask()
        act { activate(SplitSide.START) }
        val page = of(a.id)!!
        compose.runOnUiThread { page.controller.insertText() }
        waitUntil(message = "editing") { frame(); page.controller.textEdit.value != null }
        rest()
        keyboard(420)
        assertTrue("${page.controller.viewport.padBottom}", page.controller.viewport.padBottom >= 420f)
        assertNotNull(page.controller.textEdit.value)
        assertEquals("the question stays", SplitSide.END, split.choosing)
        compose.runOnUiThread { page.controller.finishTextEditing() }
        keyboard(0)
        assertTrue(page.controller.viewport.padBottom < 420f)
    }

    /** The panel takes its room from the desk: what is left is shared as before. */
    @Test
    fun bothHalvesMakeRoomForThePanel() {
        two(fraction = 2f / 3f)
        val (first, second) = shown().map { of(it)!! }
        pages()
        val left = panel()
        assertTrue("$left", left in 900f..1100f)
        val seen = left - placeOf(second).left
        assertEquals("two thirds of what is left", 2f, first.width / seen, 0.12f)
        assertTrue("$seen", seen >= 300f)
        pages()
        rest()
        assertEquals(2f, first.width / second.width.toFloat(), 0.05f)
    }

    @Test
    @Config(qualifiers = "de-w840dp-h700dp-land-mdpi")
    fun bothHalvesMakeRoomForThePanelInTheNarrowestWindow() {
        two()
        val (first, second) = shown().map { of(it)!! }
        pages()
        val seen = panel() - placeOf(second).left
        assertEquals("evenly", first.width.toFloat(), seen, 24f)
        assertTrue("$seen", seen >= 240f)
    }

    /** One above the other they keep their heights: the panel lies beside both. */
    @Test
    @Config(qualifiers = "de-w800dp-h1280dp-port-mdpi")
    fun uprightThePanelLiesBesideBoth() {
        two()
        val before = shown().map { of(it)!!.height }
        pages()
        assertTrue(hasPanel())
        assertEquals(before, shown().map { of(it)!!.height })
    }

    /** The number of the notebook beside it shows the pages of that one, and only the second tap closes them. */
    @Test
    fun aPageNumberShowsThePagesOfItsNotebook() {
        two()
        assertEquals(SplitSide.END, split.activeSide)
        press(number("Vokabeln"))
        assertTrue("its own opens the panel", hasPanel())
        press(number("Mechanik"))
        assertEquals(SplitSide.START, split.activeSide)
        assertTrue("that of the other one keeps it open", hasPanel())
        press(number("Mechanik"))
        assertFalse("and its own closes it", hasPanel())
        press(number("Vokabeln"))
        assertTrue("closed, that of the other one opens it", hasPanel())
    }

    /** Whose pages the panel shows is written there as long as there are two. */
    @Test
    fun thePanelSaysWhosePagesItShows() {
        two()
        pages()
        fun named(title: String) = places(hasText(title) and hasClickAction().not()).any { it.left >= panel() - 1f }
        assertTrue(named("Vokabeln") && !named("Mechanik"))
        act { activate(SplitSide.START) }
        frame(3)
        assertTrue("one fades over the other", named("Vokabeln") && named("Mechanik"))
        rest()
        assertTrue(named("Mechanik") && !named("Vokabeln"))
        act { closeSide(SplitSide.END, own) }
        rest()
        assertTrue("alone it is clear whose they are", hasPanel() && !named("Mechanik"))
    }

    /** A bar that comes lies above the question, not on it. */
    @Test
    fun theQuestionMakesRoomForTheRecording() {
        ask()
        audio(recording(a.id))
        val bar = places(hasContentDescription(text(R.string.audio_stop_recording))).single()
        val title = places(hasText("Was kommt dazu?")).single()
        val cross = places(hasContentDescription("Schließen")).single()
        assertTrue("$title, $cross below $bar", title.top >= bar.bottom && cross.top >= bar.bottom)
        audio(AudioState.Idle)
        assertTrue(places(hasText("Was kommt dazu?")).single().top < title.top)
    }

    /** Whoever asks for a notebook does not look for a word meanwhile, and the other way round. */
    @Test
    fun searchAndQuestionTakeTurns() {
        two()
        fun find() {
            press(hasContentDescription(text(R.string.action_more)))
            press(hasContentDescription(text(R.string.editor_menu_find)))
        }
        fun searches() = isThere(hasSetTextAction())
        find()
        assertTrue(searches())
        act { choose(SplitSide.END) }
        rest()
        assertFalse(searches())
        assertTrue(isThere(hasText("Welches Heft stattdessen?")))
        find()
        assertTrue(searches())
        assertNull(split.choosing)
        assertEquals(listOf(a.id, b.id), shown())
    }

    /** A half that asks has nothing to be shown alone. */
    @Test
    fun aHalfThatAsksIsNotShownAlone() {
        ask()
        fun actions() = compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.CustomActions)).fetchSemanticsNodes()
            .flatMap { it.config.getOrNull(SemanticsActions.CustomActions).orEmpty() }.map { it.label }
        assertTrue("Nur das linke Heft zeigen" in actions())
        assertFalse("Nur das rechte Heft zeigen" in actions())
        handle().let { startAt(it); touch(android.view.MotionEvent.ACTION_DOWN, it.x, it.y); frame(3); release() }
        rest()
        assertTrue(isThere(hasContentDescription("Nur das linke Heft zeigen")) && isThere(hasContentDescription("Hefte tauschen")))
        assertFalse(isThere(hasContentDescription("Nur das rechte Heft zeigen")))
        press(hasContentDescription("Nur das linke Heft zeigen"))
        assertEquals(listOf(a.id), shown())
        assertFalse(split.isSplit)
    }

    /** Beside a second notebook the plus asks in the half one works in; once more it shows everything there is. */
    @Test
    fun thePlusAsksInItsHalf() {
        two()
        press(hasContentDescription(text(R.string.editor_tab_open)))
        assertEquals(SplitSide.END, split.choosing)
        assertTrue(isThere(hasText("Welches Heft stattdessen?")))
        press(hasContentDescription(text(R.string.editor_tab_open)))
        assertTrue(isThere(hasSetTextAction()))
        assertEquals(SplitSide.END, split.choosing)
    }

    /** A new notebook is one tap away, in the half that asked. */
    @Test
    fun aNewNotebookForTheHalf() {
        ask()
        val before = runBlocking { app.library.observeDocuments().first() }.map { it.id }
        press(hasText("Neues Heft"))
        waitUntil(message = "two notebooks") { frame(); canvases().size == 2 }
        rest()
        val new = runBlocking { app.library.observeDocuments().first() }.map { it.id }.single { it !in before }
        assertEquals(listOf(a.id, new), shown())
        assertNull(split.choosing)
        assertTrue("one writes in it", split.secondActive)
    }

    /** With two notebooks in sight the bar of the recording says whose it is. */
    @Test
    fun theRecordingSaysWhoseItIs() {
        two()
        audio(recording(a.id))
        fun named() = isThere(hasText("Aufnahme · Mechanik"))
        assertTrue(named())
        act { closeSide(SplitSide.END, own) }
        rest()
        assertFalse(named())
        assertTrue(isThere(hasContentDescription(text(R.string.audio_stop_recording))))
    }

    /** Nothing but the handle is left in focus mode: a recording that runs is seen and heard there. */
    @Test
    fun aRecordingIsSeenInFocusMode() {
        open(SplitViewState())
        press(hasContentDescription(text(R.string.action_more)))
        press(hasText(text(R.string.editor_menu_focus)))
        val handle = hasContentDescription(text(R.string.editor_focus_exit))
        fun says() = compose.onNode(handle).fetchSemanticsNode().config.getOrNull(SemanticsProperties.StateDescription)
        val place = places(handle).single()
        fun reds(): Int {
            val picture = shot()
            var n = 0
            for (x in place.left.toInt() until place.right.toInt()) for (y in place.top.toInt() until place.bottom.toInt()) {
                val c = picture.getPixel(x, y)
                if (android.graphics.Color.red(c) > 150 && android.graphics.Color.green(c) < 90) n++
            }
            picture.recycle()
            return n
        }
        assertNull(says())
        assertEquals(0, reds())
        audio(recording(a.id))
        assertEquals("Aufnahme läuft", says())
        val runs = reds()
        assertTrue("$runs", runs > 40)
        // the pen makes the handle step back; that something is recorded stays as clear as it was
        startAt(Offset(400f, 400f))
        touch(android.view.MotionEvent.ACTION_DOWN, 400f, 400f, android.view.MotionEvent.TOOL_TYPE_STYLUS)
        carry(Offset(620f, 420f), steps = 30, tool = android.view.MotionEvent.TOOL_TYPE_STYLUS)
        frame(20)
        assertEquals(runs, reds())
        release(android.view.MotionEvent.TOOL_TYPE_STYLUS)
        audio(recording(a.id, paused = true))
        assertEquals("Aufnahme pausiert", says())
        assertEquals(0, reds())
        press(handle)
        assertTrue(isThere(hasContentDescription(text(R.string.audio_stop_recording))))
    }
}
