package de.finnbusse.betternotes.feature.editor

import android.os.SystemClock
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.testing.Devices
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The shortcuts of a keyboard go on working after something has been typed on the page or into a field. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "de-${Devices.TABLET}")
internal class EditorKeysE2ETest : SplitTouchBase() {
    private fun ctrlZ() {
        val now = SystemClock.uptimeMillis()
        for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) compose.runOnUiThread {
            compose.activity.dispatchKeyEvent(KeyEvent(now, now, action, KeyEvent.KEYCODE_Z, 0, KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON))
        }
        frame(3)
    }

    private fun field(view: View): EditText? = when (view) {
        is EditText -> view
        is ViewGroup -> (0 until view.childCount).firstNotNullOfOrNull { field(view.getChildAt(it)) }
        else -> null
    }

    private fun writeAndUndo() {
        val page = of(a.id)!!
        val before = count(page)
        write(page, line(300f)) { frame() }
        waitUntil(message = "written") { frame(); count(page) == before + 1 }
        ctrlZ()
        assertEquals(before, count(page))
    }

    @Test
    fun afterTyping() {
        open(SplitViewState())
        val page = of(a.id)!!
        compose.runOnUiThread { page.controller.insertText() }
        waitUntil(message = "editing") { frame(); page.controller.textEdit.value != null }
        rest()
        compose.runOnUiThread { field(page)!!.text.insert(0, "Hallo") }
        frame(4)
        assertNotNull("the text keeps its field", page.controller.textEdit.value)
        assertEquals(true, field(page)!!.isFocused)
        compose.runOnUiThread { page.controller.finishTextEditing() }
        rest()
        writeAndUndo()
    }

    @Test
    fun afterSearchingInTheChooser() {
        open(SplitViewState())
        act { choose(SplitSide.END) }
        rest()
        awaitNode(hasText(text(R.string.editor_chooser_all))).performClick()
        rest()
        awaitNode(hasSetTextAction()).performClick()
        rest()
        awaitNode(hasSetTextAction()).performTextInput("Voka")
        rest()
        act { stopChoosing() }
        rest()
        writeAndUndo()
    }
}
