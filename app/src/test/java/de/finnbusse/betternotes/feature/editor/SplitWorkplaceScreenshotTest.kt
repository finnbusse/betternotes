package de.finnbusse.betternotes.feature.editor

import android.graphics.Bitmap
import android.os.Looper
import android.view.MotionEvent
import android.view.ViewGroup
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performTextInput
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.core.data.db.RecordingEntity
import de.finnbusse.betternotes.core.model.ToolbarAnchor
import de.finnbusse.betternotes.feature.audio.AudioState
import de.finnbusse.betternotes.testing.pretendAudio
import java.time.Duration
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** A full workplace, state by state: dark, white paper, the tools at the top, the page panel open, nine tabs. For looking at. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "de-w1280dp-h800dp-land-mdpi")
internal class SplitWorkplaceScreenshotTest : SplitPictures() {
    private fun place(dark: Boolean = true) {
        lay(SplitViewState(), dark = dark) {
            shelf("Chemie", "Vokabeln Englisch", "Geschichte", "Physik Praktikum", "Deutsch", "Informatik", "Religion")
        }
        runBlocking { app.settings.update { it.copy(toolbarAnchor = ToolbarAnchor.TOP) } }
        rest()
        press(hasContentDescription(text(R.string.editor_pages)))
    }

    private fun press(matcher: SemanticsMatcher) {
        val node = compose.onAllNodes(matcher and hasClickAction()).fetchSemanticsNodes().first()
        compose.runOnUiThread { node.config[SemanticsActions.OnClick].action!!() }
        rest()
    }

    private fun tap(at: Offset) {
        touch(MotionEvent.ACTION_DOWN, at.x, at.y)
        frame(4)
        touch(MotionEvent.ACTION_UP, at.x, at.y)
        rest()
    }

    private fun keep(name: String) {
        pass(6)
        rest()
        save("work_$name")
    }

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

    /** The recording has ended, and what is said about it has gone again. */
    private fun quiet() {
        audio(AudioState.Idle)
        waitUntil(message = "the message to go") {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(200))
            frame(12)
            compose.onAllNodes(hasText("Aufnahme gespeichert")).fetchSemanticsNodes().isEmpty()
        }
        rest()
    }

    private fun playing() = AudioState.Playing(RecordingEntity("r", a.id, null, "Zellatmung", "r.m4a", 0, 1_832_000), 612_000, playing = true)

    private fun recording(paused: Boolean = false) = AudioState.Recording(a.id, "r", 0, 134_000, 0.6f, paused)

    private fun states(size: String) {
        place()
        keep("${size}_one")
        act { open(b.id) }
        frame(44)
        drawn()
        save("work_${size}_named")
        rest()
        keep("${size}_two")
        act { activate(SplitSide.START); settleAt(2f / 3f) }
        rest()
        keep("${size}_two_thirds")
        act { settleAt(1f / 3f) }
        rest()
        keep("${size}_third")
        act { settleAt(0.5f) }
        rest()
        tap(handle())
        keep("${size}_divider_menu")
        tap(Offset(200f, window.height - 120f))
        hold("Analysis II")
        release()
        rest()
        keep("${size}_half_menu")
        tap(Offset(200f, window.height - 120f))
        audio(recording())
        keep("${size}_recording")
        act { choose(SplitSide.END) }
        rest()
        keep("${size}_recording_asks")
        quiet()
        keep("${size}_asks")
        press(hasText("Alle Hefte"))
        keyboard(window.height * 45 / 100)
        awaitNode(hasSetTextAction()).performTextInput("Ch")
        rest()
        keep("${size}_searches")
        keyboard(0)
        act { stopChoosing() }
        rest()
        audio(playing())
        keep("${size}_playing")
    }

    @Test
    fun wide() = states("1280")

    @Test
    @Config(qualifiers = "de-w840dp-h700dp-land-mdpi")
    fun narrow() = states("840")

    @Test
    @Config(qualifiers = "de-w800dp-h1280dp-port-mdpi")
    fun upright() = states("upright")

    /** What moves, with the panel beside it. */
    @Test
    fun onTheirWay() {
        place()
        act { open(b.id) }
        film("work_film_opening", watch(16, each = 2))
        rest()
        act { swap() }
        film("work_film_swapping", watch(20, each = 2))
        rest()
        val from = handle()
        touch(MotionEvent.ACTION_DOWN, from.x, from.y)
        val way = ArrayList<Bitmap>()
        pull(from, from.x + 380f, steps = 40) { if (it % 4 == 0) way += photo() }
        touch(MotionEvent.ACTION_UP, from.x + 380f, from.y)
        film("work_film_closing", way + watch(14, each = 2))
        rest()
        hold("Chemie")
        way.clear()
        carry(Offset(700f, 460f), steps = 24) { if (it % 3 == 0) way += photo() }
        frame(20)
        way += photo()
        release()
        film("work_film_laid", way + watch(15, each = 2))
    }

    /** Only the handle is left, and that something is recorded. */
    @Test
    fun focus() = focus(dark = true)

    @Test
    fun focusLight() = focus(dark = false)

    private fun focus(dark: Boolean) {
        val theme = if (dark) "" else "_light"
        place(dark)
        press(hasContentDescription(text(R.string.action_more)))
        press(hasText(text(R.string.editor_menu_focus)))
        audio(recording())
        keep("focus_recording$theme")
        save("work_focus_handle$theme", Bitmap.createScaledBitmap(Bitmap.createBitmap(photo(), window.width - 120, 0, 120, 100), 720, 600, true))
        audio(recording(paused = true))
        save("work_focus_handle_paused$theme", Bitmap.createScaledBitmap(Bitmap.createBitmap(photo(), window.width - 120, 0, 120, 100), 720, 600, true))
    }
}
