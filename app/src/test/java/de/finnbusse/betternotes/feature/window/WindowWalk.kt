package de.finnbusse.betternotes.feature.window

import android.app.Activity
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.net.Uri
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import android.widget.EditText
import androidx.activity.ComponentActivity
import androidx.annotation.PluralsRes
import androidx.annotation.StringRes
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.ScrollAxisRange
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureScreenRoboImage
import de.finnbusse.betternotes.BetterNotesApp
import de.finnbusse.betternotes.MainActivity
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.appContainer
import de.finnbusse.betternotes.core.model.AppSettings
import de.finnbusse.betternotes.core.model.ThemeMode
import de.finnbusse.betternotes.core.model.ToolbarAnchor
import de.finnbusse.betternotes.feature.editor.canvas.CanvasHostView
import de.finnbusse.betternotes.feature.editor.canvas.resetSettings
import de.finnbusse.betternotes.feature.editor.canvas.warmUpNativeGraphics
import de.finnbusse.betternotes.feature.handwriting.FakeBackend
import de.finnbusse.betternotes.feature.handwriting.HandwritingRecognizer
import de.finnbusse.betternotes.feature.settings.FakeSharedFolder
import de.finnbusse.betternotes.feature.settings.backup.TabletCopy
import de.finnbusse.betternotes.feature.widget.Launcher
import de.finnbusse.betternotes.testing.WindowHand
import de.finnbusse.betternotes.testing.waitFor
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Before
import org.junit.Rule
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowLooper

/** The windows the app is walked through in, as qualifiers for `@Config`. */
internal object Windows {
    /** The tablet the app is made for, lying. */
    const val TABLET = "de-w1707dp-h971dp-land-hdpi"
    const val TABLET_ENGLISH = "en-w1707dp-h971dp-land-hdpi"
    const val PHONE = "de-w412dp-h915dp-port-xhdpi"
    const val PHONE_LYING = "de-w915dp-h412dp-land-xhdpi"
    const val SMALL_UPRIGHT = "de-w800dp-h1280dp-port-mdpi"
    const val SMALL_LYING = "de-w1280dp-h800dp-land-mdpi"
}

/**
 * Walks through the real app by touch and takes a picture of every state it comes to rest in
 * (`build/outputs/roborazzi/window/<window>/<area>/<number>_<name>.png`), with a table of all places
 * and sizes beside it. What the [rules][WindowRule] find in the pictures is told at the end.
 */
internal abstract class WindowWalk {
    @get:Rule
    val compose = createEmptyComposeRule()

    protected val context: Context = ApplicationProvider.getApplicationContext()
    protected lateinit var app: AppContainer
    protected lateinit var library: PupilsLibrary
    protected lateinit var scenario: ActivityScenario<out ComponentActivity>
    protected val hand = WindowHand { activity }

    /** Reads the handwriting; the model for German is there. */
    protected val backend = FakeBackend(downloaded = setOf("de-DE"))

    private var folder = ""
    private var least = 44f
    protected val way = ArrayList<String>()
    private val failures = ArrayList<Throwable>()
    private val found = LinkedHashMap<Pair<WindowRule, String>, MutableList<String>>()
    private var keyboard = 0

    @Before
    fun openApp() {
        warmUpNativeGraphics()
        DialogWidth.asOnADevice(context)
        app = context.appContainer
        runBlocking { (context as BetterNotesApp).startUp.join() }
        resetSettings(app)
        library = PupilsLibrary(app)
        Launcher(context).shadow.setRequestPinAppWidgetSupported(true)
        put("handwriting", HandwritingRecognizer(app.scope, MutableStateFlow("de-DE"), backend))
        put("tabletCopy", TabletCopy(app, FakeSharedFolder()))
    }

    /** Puts what the real tablet has and a test cannot have into the app, before anything uses it. */
    protected fun put(part: String, value: Any) = AppContainer::class.java.getDeclaredField("$part\$delegate").apply { isAccessible = true }.set(app, lazyOf(value))

    // ----------------------------------------------------------------- the walk

    /**
     * Opens the app in the window that is called [name] with the settings of its owner ([set] changes
     * them) and goes [through] the [area]. Everything that went wrong on the way is thrown at the end.
     */
    protected fun walk(name: String, area: String, dark: Boolean = true, fontScale: Float = 1f, intent: Intent = start(), set: (AppSettings) -> AppSettings = { it }, through: () -> Unit) {
        folder = "build/outputs/roborazzi/window/$name/$area"
        bars()
        if (fontScale != 1f) RuntimeEnvironment.setFontScale(fontScale)
        least = if (isPhone) 48f else 44f
        runBlocking {
            app.settings.update {
                set(
                    it.copy(
                        themeMode = if (dark) ThemeMode.DARK else ThemeMode.LIGHT, dynamicColor = true, toolbarAnchor = ToolbarAnchor.TOP,
                        stylusSeen = true, onboardingDone = true, displayName = NAME, pagePanelOpen = false,
                    ),
                )
            }
        }
        File(folder).deleteRecursively()
        ActivityScenario.launch<ComponentActivity>(intent).use {
            scenario = it
            through()
        }
        tell()
    }

    /** Another window of the app, opened by [intent], is in front meanwhile. */
    protected fun during(intent: Intent, through: () -> Unit) {
        val behind = scenario
        ActivityScenario.launch<ComponentActivity>(intent).use {
            scenario = it
            settle(10)
            through()
        }
        scenario = behind
    }

    /** One part of the walk that begins at [from]. What does not work in it is told at the end; the parts behind it are seen all the same. */
    protected fun part(name: String, from: () -> Unit = {}, steps: () -> Unit) {
        try {
            way.clear()
            from()
            way.clear()
            steps()
        } catch (e: Throwable) {
            failures += AssertionError("$name, after ${way.joinToString(", ")}: ${e.message?.lineSequence()?.firstOrNull()}", e)
            runCatching { picture("000_failed_${name.replace(' ', '_')}") }
            println("$folder: failed in $name after $way\n${e.stackTraceToString().lineSequence().take(12).joinToString("\n")}")
        }
    }

    private fun tell() {
        val known = javaClass.getResourceAsStream(KNOWN)?.bufferedReader()?.readLines().orEmpty().filterNot { it.isBlank() || it.startsWith("#") }.toSet()
        val fresh = found.filterKeys { (rule, what) -> "$rule ${if (rule == WindowRule.REACH) "${least.roundToInt()} " else ""}${what.replace(NUMBER, "#")}" !in known }
        failures.firstOrNull()?.let { first ->
            failures.drop(1).forEach(first::addSuppressed)
            throw AssertionError("${failures.size} parts of the walk failed:\n" + failures.joinToString("\n") { it.message.orEmpty() }, first)
        }
        if (fresh.isNotEmpty()) throw AssertionError("not as it must be:\n" + fresh.entries.joinToString("\n") { (key, where) -> "${key.first} ${key.second}: ${where.joinToString("; ")}" })
    }

    // --------------------------------------------------------------- the pictures

    /** The picture [number] of this window, once everything has come to rest; it is held against the rules. */
    protected fun keep(number: Int, name: String) {
        rest()
        val file = "${number.toString().padStart(3, '0')}_$name"
        picture(file)
        val contents = contents()
        contents.findings(least).forEach { finding ->
            found.getOrPut(finding.rule to finding.what) { ArrayList() } += "$file ${finding.measure}"
            File("$folder/findings.tsv").appendText("$file\t${finding.rule}\t${finding.what}\t${finding.measure}\n")
        }
        File("$folder/$file.tsv").writeText(contents.table())
        File("$folder/way.tsv").appendText("$file\t${way.joinToString(" > ")}\n")
    }

    @OptIn(ExperimentalRoborazziApi::class)
    private fun picture(file: String) {
        val path = "$folder/$file.png"
        captureScreenRoboImage(path)
        if (keyboard > 0) paintKeyboard(File(path))
    }

    /** There is no keyboard here that could be seen, only the room it takes. */
    private fun paintKeyboard(file: File) {
        val picture = BitmapFactory.decodeFile(file.path).copy(Bitmap.Config.ARGB_8888, true)
        Canvas(picture).drawRect(0f, picture.height - keyboard.toFloat(), picture.width.toFloat(), picture.height.toFloat(), Paint().apply { color = 0xFF2A2C31.toInt() })
        file.outputStream().use { picture.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun contents(): WindowContents {
        val any = SemanticsMatcher("anything") { true }
        val texts = compose.onAllNodes(any and (SemanticsMatcher.keyIsDefined(SemanticsProperties.Text) or SemanticsMatcher.keyIsDefined(SemanticsProperties.ContentDescription) or SemanticsMatcher.keyIsDefined(SemanticsProperties.EditableText)), useUnmergedTree = true).fetchSemanticsNodes(atLeastOneRootRequired = false)
        val taps = compose.onAllNodes(hasClickAction()).fetchSemanticsNodes(atLeastOneRootRequired = false)
        val metrics = activity.resources.displayMetrics
        // The greeting of Start leaves with the list below it, whatever the time of day.
        val greetings = listOf(R.string.library_greeting_morning_name, R.string.library_greeting_day_name, R.string.library_greeting_evening_name, R.string.library_greeting_night_name).map { text(it, NAME) }
        lateinit var contents: WindowContents
        compose.runOnUiThread { contents = WindowContents(texts, taps, metrics.density, metrics.widthPixels / metrics.density, metrics.heightPixels / metrics.density, greetings.toSet()) }
        return contents
    }

    // ------------------------------------------------------------------ waiting

    protected fun settle(rounds: Int = 6) = repeat(rounds) {
        compose.waitForIdle()
        Thread.sleep(25)
        ShadowLooper.idleMainLooper(30, TimeUnit.MILLISECONDS)
    }

    /** Waits until nothing moves any more and all pages are drawn. */
    protected fun rest() {
        settle()
        repeat(4) {
            for (host in canvases()) {
                val view = host.controller.viewport
                if (!view.hasSize) continue
                compose.runOnUiThread {
                    val canvas = Canvas(Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888))
                    host.controller.renderer.drawPages(canvas)
                    host.controller.renderer.drawOverlay(canvas)
                }
                compose.waitFor("the pages") { host.controller.isRenderIdle && host.controller.images.isIdle && !host.controller.animator.isRunning }
            }
            settle(3)
        }
    }

    /** Lets [millis] go by for whoever only waits. */
    protected fun letPass(millis: Long) {
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(millis)
        settle(3)
    }

    protected fun await(what: SemanticsMatcher) = compose.waitFor(what.description) { nodes(what).isNotEmpty() }
    protected fun await(@StringRes what: Int) = await(said(text(what)))
    protected fun awaitGone(what: SemanticsMatcher) = compose.waitFor("no ${what.description}") { nodes(what).isEmpty() }

    // ----------------------------------------------------------------- what is there

    protected val activity: ComponentActivity
        get() {
            var found: ComponentActivity? = null
            scenario.onActivity { found = it }
            return found!!
        }

    protected fun text(@StringRes id: Int, vararg with: Any): String = context.getString(id, *with)
    protected fun many(@PluralsRes id: Int, count: Int, vararg with: Any): String = context.resources.getQuantityString(id, count, *with)

    protected val isPhone: Boolean get() = context.resources.configuration.smallestScreenWidthDp < 600

    /** Whatever says exactly [words], written or read out. */
    protected fun said(words: String) = named("„$words“", hasText(words) or hasContentDescription(words))
    protected fun said(@StringRes words: Int) = said(text(words))

    /** Whatever has [words] somewhere in what it says. */
    protected fun containing(words: String) = named("„… $words …“", hasText(words, substring = true) or hasContentDescription(words, substring = true))

    /** What says [words] and stands beside the column of the library, not in it. */
    protected fun card(words: String): SemanticsMatcher {
        val width = context.resources.configuration.screenWidthDp
        val column = when {
            width < 600 -> 0
            isThere(R.string.library_nav_collapse) -> 240
            else -> 60
        }
        val density = context.resources.displayMetrics.density
        return named("„$words“", said(words) and SemanticsMatcher("beside the column") { it.positionInRoot.x >= column * density })
    }

    /** What is read out begins with [words]. */
    protected fun describedAs(words: String) = SemanticsMatcher("$words …") { node -> node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().any { it.startsWith(words) } }

    protected fun isChosen() = SemanticsMatcher("chosen") { it.config.getOrNull(SemanticsProperties.Selected) == true || it.config.getOrNull(SemanticsProperties.ToggleableState) == ToggleableState.On }

    /** Something in the uppermost [height] dp of the window. */
    protected fun atTop(height: Int = 90) = SemanticsMatcher("at the top") { it.boundsInRoot.bottom <= height * context.resources.displayMetrics.density }

    protected fun named(name: String, what: SemanticsMatcher) = SemanticsMatcher(name) { what.matches(it) }

    /**
     * The closed drawer of the phone waits beside the window with everything in it, and a list makes the
     * next one of its things before it has a place: no finger finds either.
     */
    private val here = SemanticsMatcher("in the window") { node ->
        node.layoutInfo.isPlaced &&
            (node.positionInRoot.x + node.size.width > 0 || generateSequence(node.parent) { it.parent }.any { SemanticsProperties.HorizontalScrollAxisRange in it.config })
    }

    private fun all(what: SemanticsMatcher) = compose.onAllNodes(what and here)

    protected fun nodes(what: SemanticsMatcher): List<SemanticsNode> = all(what).fetchSemanticsNodes(atLeastOneRootRequired = false)
    protected fun isThere(what: SemanticsMatcher): Boolean = nodes(what).isNotEmpty()
    protected fun isThere(@StringRes what: Int): Boolean = isThere(said(text(what)))

    /** The canvases from left to right, from top to bottom. */
    protected fun canvases(): List<CanvasHostView> {
        val found = ArrayList<CanvasHostView>()
        fun find(v: View) {
            if (v is CanvasHostView && v.isAttachedToWindow) found += v
            if (v is ViewGroup) for (i in 0 until v.childCount) find(v.getChildAt(i))
        }
        scenario.onActivity { find(it.window.decorView) }
        fun place(v: View) = IntArray(2).also(v::getLocationInWindow)
        return found.sortedWith(compareBy({ place(it)[1] }, { place(it)[0] }))
    }

    protected fun awaitEditor(docId: String) = compose.waitFor("the notebook") {
        canvases().any { it.controller.docId == docId && it.controller.slots.any { slot -> slot.engine != null } }
    }

    // ------------------------------------------------------------------ touching

    /** What can be tapped and is [what]; of several the one in the window in front, there the last or the first ([first]). */
    private fun tappable(what: SemanticsMatcher, first: Boolean = false, onto: SemanticsMatcher = hasClickAction()): SemanticsNodeInteraction {
        val wanted = what and onto
        bring(wanted)
        compose.waitFor(what.description) { nodes(wanted).isNotEmpty() }
        val windows = WindowInspector.getGlobalWindowViews()
        val order = nodes(wanted).map { node -> (node.root as? ViewRootForTest)?.view?.rootView.let(windows::indexOf) }
        val front = order.max()
        return all(wanted)[if (first) order.indexOf(front) else order.lastIndexOf(front)]
    }

    /** A list only has what is in sight: looks for [what] further down when it is not there after a moment. */
    private fun bring(what: SemanticsMatcher) {
        repeat(10) {
            if (nodes(what).isNotEmpty()) return
            settle(2)
        }
        for (i in nodes(hasScrollToNodeAction()).indices.reversed()) {
            runCatching { all(hasScrollToNodeAction())[i].performScrollToNode(what) }
            settle(3)
            if (nodes(what).isNotEmpty()) return
        }
    }

    private fun SemanticsNodeInteraction.inSight(): SemanticsNodeInteraction = apply {
        val node = fetchSemanticsNode()
        val isCut = node.boundsInRoot.let { it.width < node.size.width - 1 || it.height < node.size.height - 1 }
        val scrolls = generateSequence(node.parent) { it.parent }.any { SemanticsActions.ScrollBy in it.config }
        if (isCut && scrolls) {
            performScrollTo()
            settle(3)
        }
    }

    protected fun tap(what: SemanticsMatcher, first: Boolean = false) {
        way += what.description
        tappable(what, first).inSight().performClick()
        settle(8)
    }

    protected fun tap(words: String, first: Boolean = false) = tap(said(words), first)
    protected fun tap(@StringRes words: Int, first: Boolean = false) = tap(text(words), first)

    /** A finger rests on [what] until its menu comes. */
    protected fun hold(what: SemanticsMatcher, first: Boolean = false) {
        way += "hold ${what.description}"
        tappable(what, first).inSight().performTouchInput { longClick() }
        settle(8)
    }

    /** Takes [what] and holds it over the middle of [over]; [then] it is let go there. */
    protected fun carry(what: SemanticsMatcher, over: SemanticsMatcher, then: () -> Unit) {
        way += "drag ${what.description} onto ${over.description}"
        val from = tappable(what, first = true).inSight()
        val to = tappable(over, first = true).fetchSemanticsNode().boundsInRoot.center
        drag(from.fetchSemanticsNode().boundsInRoot.center, to, then = then)
    }

    /** A finger takes what is at [from] to [to], both in px of the window in front; [then] it lets go. Whatever has to be [held] first is. */
    protected fun drag(from: Offset, to: Offset, held: Boolean = true, then: () -> Unit = {}) {
        val window = windows().last()
        compose.runOnUiThread { hand.touch(window, 0, MotionEvent.TOOL_TYPE_FINGER, from.x, from.y) }
        if (held) {
            repeat(50) { compose.mainClock.advanceTimeByFrame() }
            settle(3)
        }
        for (i in 1..20) {
            compose.runOnUiThread { hand.slide(window, 0 to (from.x + (to.x - from.x) * i / 20 to from.y + (to.y - from.y) * i / 20)) }
            compose.mainClock.advanceTimeByFrame()
        }
        settle(8)
        then()
        compose.runOnUiThread { hand.lift(0) }
        settle(12)
    }

    /** Scrolls the list in front until [what] is in sight. */
    protected fun scrollTo(what: SemanticsMatcher) {
        way += "scroll to ${what.description}"
        val lists = all(hasScrollToNodeAction())
        val at = nodes(hasScrollToNodeAction()).indexOfLast { list -> list.size.height > 200 }
        if (at >= 0 && nodes(what).isEmpty()) lists[at].performScrollToNode(what)
        runCatching { all(what)[0].performScrollTo() }
        settle(4)
    }

    /** Scrolls the list in front as far as it goes. */
    protected fun toTheEnd() {
        way += "scroll to the end"
        scrollUntil(2_000f) { it.value() >= it.maxValue() }
    }

    /** Scrolls the list in front back to where it begins. */
    protected fun toTheStart() {
        way += "scroll to the start"
        scrollUntil(-2_000f) { it.value() <= 0f }
    }

    private fun scrollUntil(step: Float, arrived: (ScrollAxisRange) -> Boolean) {
        val lists = named("a list", SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange) and SemanticsMatcher.keyIsDefined(SemanticsActions.ScrollBy))
        val at = nodes(lists).indexOfLast { list -> list.size.height > 200 }
        for (i in 1..40) {
            if (arrived(nodes(lists)[at].config[SemanticsProperties.VerticalScrollAxisRange])) break
            all(lists)[at].performSemanticsAction(SemanticsActions.ScrollBy) { scroll -> scroll(0f, step) }
            settle(3)
        }
        settle(4)
    }

    /** Writes [words] into the field in front, or into the one that is number [into] there. */
    protected fun type(words: String, replace: Boolean = false, into: Int? = null) {
        way += "type „${words.replace('\n', ' ')}“"
        val anything = SemanticsMatcher("a field") { true }
        val field = if (into == null) tappable(hasSetTextAction(), onto = anything) else all(hasSetTextAction())[into].inSight()
        if (replace) field.performTextReplacement(words) else field.performTextInput(words)
        settle(10)
    }

    /** Writes [words] into the text box that is open on the page. */
    protected fun typeOnPage(words: String) {
        way += "type „${words.replace('\n', ' ')}“"
        fun find(v: View): EditText? = v as? EditText ?: (v as? ViewGroup)?.let { group -> (0 until group.childCount).firstNotNullOfOrNull { find(group.getChildAt(it)) } }
        compose.waitFor("a text box on the page") { find(activity.window.decorView) != null }
        compose.runOnUiThread { find(activity.window.decorView)!!.append(words) }
        settle(10)
    }

    /** The key of the keyboard that starts the search. */
    protected fun searchKey() {
        way += "the search key"
        tappable(hasSetTextAction(), onto = SemanticsMatcher("a field") { true }).performImeAction()
        settle(10)
    }

    /** The system was asked for a file: it answers with [uris]. */
    protected fun picked(vararg uris: Uri) {
        way += "pick ${uris.joinToString { it.lastPathSegment.orEmpty() }}"
        scenario.onActivity {
            val asked = generateSequence { shadowOf(it).nextStartedActivityForResult }.last()
            val answer = Intent().apply {
                data = uris.first()
                clipData = ClipData.newRawUri(null, uris.first()).apply { uris.drop(1).forEach { uri -> addItem(ClipData.Item(uri)) } }
            }
            shadowOf(it).receiveResult(asked.intent, Activity.RESULT_OK, answer)
        }
        settle(15)
    }

    /** The windows of the app that are open, the one in front last. */
    protected fun windows(): List<View> = WindowInspector.getGlobalWindowViews()

    protected fun back() {
        way += "back"
        val front = windows().last()
        if (front === activity.window.decorView) {
            compose.runOnUiThread { activity.onBackPressedDispatcher.onBackPressed() }
        } else {
            val now = SystemClock.uptimeMillis()
            compose.runOnUiThread {
                front.dispatchKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK, 0))
                front.dispatchKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK, 0))
            }
        }
        settle(8)
    }

    /** Closes every menu, sheet and dialog. */
    protected fun closeAll() {
        repeat(6) {
            if (windows().size <= 1) return
            back()
        }
    }

    /** The app is asked for something from outside while it is open. */
    protected fun hand(intent: Intent) {
        way += intent.action.orEmpty().substringAfterLast('.')
        scenario.onActivity { InstrumentationRegistry.getInstrumentation().callActivityOnNewIntent(it, intent) }
        settle(10)
    }

    protected fun start(action: String = Intent.ACTION_MAIN, vararg extras: Pair<String, String>): Intent =
        Intent(context, MainActivity::class.java).setAction(action).apply { extras.forEach { (key, value) -> putExtra(key, value) } }

    // ------------------------------------------------------------------ the display

    /** The room a keyboard takes, [height] dp; 0: it is gone. */
    protected fun keyboard(height: Int) {
        val px = (height * activity.resources.displayMetrics.density).toInt()
        keyboard = px
        val front = windows().last()
        compose.runOnUiThread {
            val ime = WindowInsetsCompat.Type.ime()
            val content = front.findViewById<ViewGroup>(android.R.id.content) ?: front
            val before = ViewCompat.getRootWindowInsets(front) ?: WindowInsetsCompat.CONSUMED
            val insets = WindowInsetsCompat.Builder(before).setInsets(ime, Insets.of(0, 0, 0, px)).setVisible(ime, px > 0).build()
            ViewCompat.setOnApplyWindowInsetsListener(content) { _, _ -> insets }
            ViewCompat.dispatchApplyWindowInsets(content, insets)
        }
        settle(6)
    }

    /** A status bar and the line one swipes to go home. */
    private fun bars() {
        val ui = Class.forName("org.robolectric.shadows.SystemUi")
        val display = ui.getMethod("systemUiForDefaultDisplay").apply { isAccessible = true }.invoke(null)
        val status = Class.forName("org.robolectric.shadows.SystemUi\$StatusBarBehavior")
        val navigation = Class.forName("org.robolectric.shadows.SystemUi\$NavigationBarBehavior")
        ui.getMethod("setBehavior", status, navigation).apply { isAccessible = true }
            .invoke(display, ui.getField("STANDARD_STATUS_BAR").apply { isAccessible = true }.get(null), ui.getField("GESTURAL_NAVIGATION").apply { isAccessible = true }.get(null))
    }

    protected fun Activity.dp(value: Float): Float = value * resources.displayMetrics.density

    /** The middle of what can be tapped and is [of], brought into sight. */
    protected fun middle(of: SemanticsMatcher): Offset = tappable(of).inSight().fetchSemanticsNode().boundsInRoot.center

    protected companion object {
        const val NAME = "Finn"

        /**
         * What the rules are known to find: the rule, for [WindowRule.REACH] the dp that are asked for, and the
         * thing, with # for every number and every colour. A line goes with the fault it names.
         */
        const val KNOWN = "/window/known.txt"
        val NUMBER = Regex("#[0-9A-F]{6}|\\d+")
    }
}
