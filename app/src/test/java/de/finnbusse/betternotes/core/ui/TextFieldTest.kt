package de.finnbusse.betternotes.core.ui

import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.SoftwareKeyboardController
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.core.ui.components.BnTextField
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** "Fertig" on the keyboard: a field that has nothing to do then, such as a search, puts the keyboard away. */
@RunWith(AndroidJUnit4::class)
class TextFieldTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private var hidden = 0
    private var done = 0
    private val keyboard = object : SoftwareKeyboardController {
        override fun show() = Unit
        override fun hide() {
            hidden++
        }
    }

    private fun pressDone(onDone: (() -> Unit)?) {
        compose.setContent {
            CompositionLocalProvider(LocalSoftwareKeyboardController provides keyboard) { BnTextField(TextFieldValue("Mathe"), {}, onDone = onDone) }
        }
        compose.onNode(hasSetTextAction()).performClick()
        compose.onNode(hasSetTextAction()).performImeAction()
        compose.waitForIdle()
    }

    @Test
    fun withNothingToDoTheKeyboardGoes() {
        pressDone(null)
        assertEquals(1, hidden)
    }

    @Test
    fun whoHasSomethingToDoDecidesAboutTheKeyboard() {
        pressDone { done++ }
        assertEquals(1 to 0, done to hidden)
    }
}
