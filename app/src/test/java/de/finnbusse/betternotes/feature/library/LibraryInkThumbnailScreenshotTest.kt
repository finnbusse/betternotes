package de.finnbusse.betternotes.feature.library

import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.captureScreenRoboImage
import de.finnbusse.betternotes.feature.editor.canvas.warmUpNativeGraphics
import de.finnbusse.betternotes.feature.library.components.LocalLibraryClock
import de.finnbusse.betternotes.testing.RealInk
import de.finnbusse.betternotes.testing.TestApp
import de.finnbusse.betternotes.testing.testContainer
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.TimeUnit

/** The library with document thumbnails rendered from real engine pages (`library_ink_thumbnails.png`). */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "en-w1280dp-h800dp-land-mdpi")
class LibraryInkThumbnailScreenshotTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun thumbnailsShowInk() {
        warmUpNativeGraphics()
        val app = testContainer()
        LibraryTestData.seed(app)
        val docs = runBlocking { app.library.observeDocuments().first() }
        for (doc in docs) {
            val first = runBlocking { app.pages.getFirstPage(doc.id) } ?: continue
            if (first.isInfinite) continue
            RealInk.fill(app, doc.id, first.id)
        }
        compose.setContent {
            TestApp(app) {
                CompositionLocalProvider(LocalLibraryClock provides LibraryTestData.clock) {
                    LibraryShell(nav = LibraryNavigator(), onOpenDocument = { _, _ -> })
                }
            }
        }
        repeat(40) {
            compose.waitForIdle()
            Thread.sleep(50)
            ShadowLooper.idleMainLooper(50, TimeUnit.MILLISECONDS)
        }
        compose.waitForIdle()
        captureScreenRoboImage("build/outputs/roborazzi/library_ink_thumbnails.png")
        app.db.close()
    }
}
