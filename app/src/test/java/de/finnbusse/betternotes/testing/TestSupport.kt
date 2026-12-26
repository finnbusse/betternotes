package de.finnbusse.betternotes.testing

import android.os.Looper
import android.os.SystemClock
import android.content.Context
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import com.github.takahirom.roborazzi.RoborazziComposeCaptureOption
import com.github.takahirom.roborazzi.RoborazziComposeOptions
import com.github.takahirom.roborazzi.captureRoboImage
import de.finnbusse.betternotes.BetterNotesApp
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.app.LocalAppContainer
import de.finnbusse.betternotes.core.data.db.AppDatabase
import de.finnbusse.betternotes.core.model.AccentColor
import de.finnbusse.betternotes.core.model.ThemeMode
import de.finnbusse.betternotes.core.ui.theme.BetterNotesTheme
import de.finnbusse.betternotes.core.ui.theme.BnTheme
import de.finnbusse.betternotes.feature.audio.AudioState
import de.finnbusse.betternotes.feature.editor.canvas.waitUntil
import de.finnbusse.betternotes.feature.editor.canvas.warmUpNativeGraphics
import java.time.Duration
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.robolectric.Shadows.shadowOf

/** Robolectric qualifiers for the form factors we design for. Use with `@Config(qualifiers = …)`. */
object Devices {
    /** 11" tablet, landscape, 1280 x 800 dp. */
    const val TABLET = "w1280dp-h800dp-land-mdpi"
    const val TABLET_PORTRAIT = "w800dp-h1280dp-port-mdpi"

    /** Half of a tablet in split screen. */
    const val SPLIT = "w640dp-h800dp-port-mdpi"
    const val PHONE = "w412dp-h915dp-port-xhdpi"
}

/** A fresh container backed by an in-memory database, with graphics that work on every thread. */
fun testContainer(): AppContainer {
    warmUpNativeGraphics()
    val context = quietContext()
    return AppContainer(context, AppDatabase.inMemory(context))
}

/**
 * The context of the app, for a test that makes its own container on it.
 *
 * The app started by the test runner has a library of its own in the same folders, and that one is
 * empty: what a test puts there would look lost to it, and it would bring it back, deleted pages
 * included. (On a device there is one container per process, see [BetterNotesApp].) So its start is
 * over when this returns. What it does some seconds later is not waited for: tests of that start it
 * themselves.
 */
fun quietContext(): Context {
    val context = ApplicationProvider.getApplicationContext<Context>()
    (context as? BetterNotesApp)?.let { app ->
        runBlocking {
            withTimeout(20_000) {
                app.startUp.join()
                app.quietly.cancelAndJoin()
            }
        }
    }
    return context
}

/**
 * Ends the [models] of a test that has set Dispatchers.Main for them, and waits for what they still do:
 * Main may be taken back only when none of them is on it any more.
 */
fun endAll(models: List<ViewModel>) = runBlocking {
    withTimeout(20_000) { models.forEach { it.viewModelScope.coroutineContext.job.cancelAndJoin() } }
}

/** What a start-up provider does on a device: from now on the app knows whether it is in front. */
fun followTheApp(context: Context) {
    val companion = ProcessLifecycleOwner.Companion
    companion.javaClass.declaredMethods.single { it.name.startsWith("init") }.apply { isAccessible = true }.invoke(companion, context)
}

/**
 * Waits until [condition] holds while the app goes on: the main looper, and the frames and
 * coroutines of the composition (what the database or a worker brings in is seen only then).
 */
fun ComposeTestRule.waitFor(message: String, timeoutMs: Long = 20_000, condition: () -> Boolean) =
    waitUntil(timeoutMs, message) {
        waitForIdle()
        condition()
    }

/** App theme + container, as `MainActivity` provides them. Brand colours (no wallpaper colours) for stable images. */
@Composable
fun TestApp(
    container: AppContainer,
    dark: Boolean = false,
    accent: AccentColor = AccentColor.INK,
    content: @Composable () -> Unit,
) {
    BetterNotesTheme(if (dark) ThemeMode.DARK else ThemeMode.LIGHT, dynamicColor = false, accent = accent) {
        CompositionLocalProvider(LocalAppContainer provides container) {
            Surface(Modifier.fillMaxSize(), color = BnTheme.backdrop, content = content)
        }
    }
}

/** Lets what moves into its place arrive before the picture is taken: without a clock of its own it shows the first frame. */
private object Arrived : RoborazziComposeCaptureOption {
    override fun beforeCapture() = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(2))
    override fun afterCapture() = Unit
}

/**
 * Renders [content] full screen and writes `app/build/outputs/roborazzi/<name>.png`, once everything
 * in it has come to rest.
 * The test class needs `@RunWith(AndroidJUnit4::class)`, `@GraphicsMode(GraphicsMode.Mode.NATIVE)`
 * and a `@Config(qualifiers = Devices.…)`.
 */
fun screenshot(
    name: String,
    container: AppContainer = testContainer(),
    dark: Boolean = false,
    content: @Composable () -> Unit,
) {
    captureRoboImage("build/outputs/roborazzi/$name.png", roborazziComposeOptions = RoborazziComposeOptions { addOption(Arrived) }) {
        TestApp(container, dark, content = content)
    }
}

/**
 * As if [this] app had been in use for [days] days: the trash and the earlier states believe that
 * so much time has passed (`RetentionClock`; without it everything is as fresh as the installation).
 */
fun AppContainer.usedFor(days: Long) {
    val now = System.currentTimeMillis()
    val passed = days * 24 * 60 * 60 * 1000
    val uptime = SystemClock.elapsedRealtime()
    files.trashClock.parentFile!!.mkdirs()
    files.trashClock.writeText("""{"wall":$now,"elapsed":$passed,"uptime":$uptime,"boot":-1,"stretches":[{"wall":${now - passed},"elapsed":0}]}""")
    trash.clock.reload()
}

/** Has the app say that it is recording or playing like this. Nothing is: there is no microphone. */
@Suppress("UNCHECKED_CAST")
internal fun AppContainer.pretendAudio(state: AudioState) {
    val core = audio.javaClass.getDeclaredField("core").apply { isAccessible = true }.get(audio)!!
    val field = core.javaClass.getDeclaredField("_state").apply { isAccessible = true }
    (field.get(core) as MutableStateFlow<AudioState>).value = state
}
