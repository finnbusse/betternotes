package de.finnbusse.betternotes.app

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.v2.runAndroidComposeUiTest
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.finnbusse.betternotes.testing.Devices
import de.finnbusse.betternotes.testing.TestApp
import de.finnbusse.betternotes.testing.screenshot
import de.finnbusse.betternotes.testing.testContainer
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The library that stays closed after an interrupted restore, as the user sees it. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "de-" + Devices.TABLET)
class LibraryGateScreenshotTest {
    private fun closed(name: String, dark: Boolean = false) {
        val app = testContainer()
        app.libraryState.value = LibraryState.BLOCKED
        screenshot("library_closed_$name", app, dark) { LibraryGate(app) {} }
    }

    @Test fun tablet() = closed("tablet")

    @Test fun tabletDark() = closed("tablet_dark", dark = true)

    /** Large type on a low window: the button can still be reached. */
    @OptIn(ExperimentalTestApi::class)
    @Test
    @Config(qualifiers = "de-w640dp-h280dp-land-xhdpi", fontScale = 1.8f)
    fun theButtonCanAlwaysBeReached() {
        val app = testContainer()
        app.libraryState.value = LibraryState.BLOCKED
        runAndroidComposeUiTest<ComponentActivity> {
            setContent { TestApp(app) { LibraryGate(app) {} } }
            onNodeWithText("Erneut versuchen").performScrollTo().assertIsDisplayed()
        }
    }

    @Test @Config(qualifiers = "de-" + Devices.PHONE) fun phone() = closed("phone")

    @Test @Config(qualifiers = "de-" + Devices.PHONE) fun phoneDark() = closed("phone_dark", dark = true)
}
