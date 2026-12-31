package de.finnbusse.betternotes

import android.app.UiModeManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewTreeObserver
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.navigation.compose.rememberNavController
import de.finnbusse.betternotes.app.AppNavHost
import de.finnbusse.betternotes.app.EditorRoute
import de.finnbusse.betternotes.app.LibraryGate
import de.finnbusse.betternotes.app.LocalAppContainer
import de.finnbusse.betternotes.app.openFromOutside
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.core.model.ThemeMode
import de.finnbusse.betternotes.core.ui.theme.BetterNotesTheme
import de.finnbusse.betternotes.core.ui.theme.BnTheme
import de.finnbusse.betternotes.feature.editor.SplitViewState
import de.finnbusse.betternotes.feature.library.LibraryRequest
import de.finnbusse.betternotes.feature.library.QuickCreate
import de.finnbusse.betternotes.feature.welcome.Entrance
import de.finnbusse.betternotes.feature.welcome.closeWelcome
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private var importPdfUri by mutableStateOf<Uri?>(null)
    private var pending by mutableStateOf<EditorRoute?>(null)
    private var request by mutableStateOf<LibraryRequest?>(null)
    private var making: Making? = null

    /** It is known whether the app comes first or the welcome. */
    private var knowsWhatComes = false

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val container = appContainer
        container.upkeep.watch()
        container.presence.follow(ProcessLifecycleOwner.get())
        if (savedInstanceState == null) handleIntent(intent)
        holdFirstFrame()
        setContent {
            val settings = container.settings.settings.collectAsStateWithLifecycle()
            // Read apart from the rest: most settings change nothing in how everything looks.
            val themeMode by remember { derivedStateOf { settings.value.themeMode } }
            val dynamicColor by remember { derivedStateOf { settings.value.dynamicColor } }
            val accent by remember { derivedStateOf { settings.value.accent } }
            LaunchedEffect(themeMode) { applyNightMode(themeMode) }
            BetterNotesTheme(themeMode, dynamicColor, accent) {
                // The bar icons and the window background follow the app's resolved theme, not
                // only the system night mode (the user can force light/dark; uiMode changes do
                // not recreate the activity).
                val dark = BnTheme.isDark
                val backdrop = BnTheme.backdrop.toArgb()
                DisposableEffect(dark, backdrop) {
                    enableEdgeToEdge(
                        statusBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT) { dark },
                        navigationBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT) { dark },
                    )
                    window.setBackgroundDrawable(ColorDrawable(backdrop))
                    onDispose { }
                }
                CompositionLocalProvider(LocalAppContainer provides container) {
                    Surface(Modifier.fillMaxSize(), color = BnTheme.backdrop) {
                        val navController = rememberNavController()
                        LibraryGate(container) {
                            val split = rememberSaveable(saver = SplitViewState.Saver) { SplitViewState() }
                            // Only the welcome itself asks for the settings.
                            val isAsked = pending != null || importPdfUri != null || request.let { it != null && it !is LibraryRequest.Settings }
                            Entrance(navController, split, isAsked, onRequest = { request = it }, onKnown = { knowsWhatComes = true }) {
                                val route = pending
                                LaunchedEffect(route) {
                                    if (route != null) {
                                        navController.openFromOutside(container, route, split)
                                        pending = null
                                    }
                                }
                                AppNavHost(
                                    navController = navController,
                                    importPdfUri = importPdfUri,
                                    onImportHandled = { importPdfUri = null },
                                    split = split,
                                    request = request,
                                    onRequestHandled = { request = null },
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    /**
     * What the system shows at a start stays until it is known whether somebody new comes in: the empty library is not seen for a
     * moment before the welcome. When that takes long the window says itself that it does.
     */
    private fun holdFirstFrame() {
        val since = SystemClock.uptimeMillis()
        val content = findViewById<View>(android.R.id.content)
        content.viewTreeObserver.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                val isReady = knowsWhatComes || SystemClock.uptimeMillis() - since > LONGEST_HOLD_MS
                if (isReady) {
                    content.viewTreeObserver.removeOnPreDrawListener(this)
                    // Until now nobody saw that a tap has done something: a second one may still wait here and means the same.
                    making?.since = SystemClock.uptimeMillis()
                }
                return isReady
            }
        })
    }

    /**
     * Tells the system the app's night mode (Android 12+) so the window background of the next
     * cold start (drawn before Compose) already matches the chosen theme.
     */
    private fun applyNightMode(mode: ThemeMode) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        val manager = getSystemService(UiModeManager::class.java) ?: return
        val night = when (mode) {
            ThemeMode.SYSTEM -> UiModeManager.MODE_NIGHT_AUTO
            ThemeMode.LIGHT -> UiModeManager.MODE_NIGHT_NO
            ThemeMode.DARK -> UiModeManager.MODE_NIGHT_YES
        }
        runCatching { manager.setApplicationNightMode(night) }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    // Background work keeps out of the way of whoever touches the screen (see UserPresence).
    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        appContainer.presence.touched()
        return super.dispatchTouchEvent(ev)
    }

    override fun dispatchGenericMotionEvent(ev: MotionEvent): Boolean {
        appContainer.presence.touched()
        return super.dispatchGenericMotionEvent(ev)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        appContainer.presence.touched()
        return super.dispatchKeyEvent(event)
    }

    override fun onStop() {
        super.onStop()
        val container = appContainer
        container.news.isOpenedForSomething = false
        container.scope.launch {
            container.pageStore.flushAll()
            container.librarySafety.describe()
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        // The welcome once more ends with its window, also when the process goes on.
        if (isFinishing) appContainer.closeWelcome()
    }

    private fun handleIntent(intent: Intent?) {
        intent ?: return
        // From the recent apps comes the tap the app was started with. What that made is there by now.
        if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) intent.action = Intent.ACTION_MAIN
        val docId = intent.getStringExtra(EXTRA_DOC_ID)
        appContainer.news.isOpenedForSomething = docId != null || intent.action != Intent.ACTION_MAIN
        if (docId != null && intent.action == ACTION_NEW_PAGE) {
            intent.action = Intent.ACTION_MAIN
            make(ACTION_NEW_PAGE + docId) { EditorRoute(docId, runCatching { QuickCreate.freshPage(appContainer, docId) }.getOrNull()) }
            return
        }
        // A page only for whoever has just asked for it, not for the recent apps.
        if (docId != null) pending = EditorRoute(docId, intent.getStringExtra(EXTRA_PAGE_ID).takeIf { intent.action == ACTION_OPEN })
        libraryRequest(intent)?.let {
            intent.action = Intent.ACTION_MAIN
            request = it
            return
        }
        shortcutType(intent.action)?.let { type ->
            // Consumed once: a recreated activity must not create a second document.
            intent.action = Intent.ACTION_MAIN
            make(type.name) { runCatching { EditorRoute(QuickCreate.create(appContainer, type)) }.getOrNull() }
            return
        }
        // "Open with". What is shared with the app arrives in ShareActivity.
        if (intent.action == Intent.ACTION_VIEW) intent.data?.let { importPdfUri = it }
    }

    private class Making(val what: String, var since: Long, val job: Job)

    /** Opens what [create] makes. Two taps in a row on the same button ask for one of [what], not for two. */
    private fun make(what: String, create: suspend () -> EditorRoute?) {
        val now = SystemClock.uptimeMillis()
        making?.let { if (it.what == what && (it.job.isActive || now - it.since < DOUBLE_TAP_MS)) return }
        making = Making(
            what,
            now,
            lifecycleScope.launch {
                appContainer.awaitLibrary()
                pending = create()
            },
        )
    }

    companion object {
        /** Nobody is back on the home screen and taps a second time on purpose within this time. */
        private const val DOUBLE_TAP_MS = 1_000L

        /**
         * After this time a window without anything in it says more than the picture of the start. Android 14 and later take
         * that picture away after a second, whatever is there then, and the window would be black.
         */
        private const val LONGEST_HOLD_MS = 800L

        const val EXTRA_DOC_ID = "de.finnbusse.betternotes.DOC_ID"

        /** With [ACTION_OPEN]: the page of the notebook to turn to. */
        const val EXTRA_PAGE_ID = "de.finnbusse.betternotes.PAGE_ID"

        /** Launcher shortcut actions (`res/xml/shortcuts.xml`). */
        const val ACTION_NEW_NOTEBOOK = "de.finnbusse.betternotes.action.NEW_NOTEBOOK"
        const val ACTION_NEW_WHITEBOARD = "de.finnbusse.betternotes.action.NEW_WHITEBOARD"

        /** Widgets: open the notebook [EXTRA_DOC_ID] where it was left, or at a fresh page at its end. */
        const val ACTION_OPEN = "de.finnbusse.betternotes.action.OPEN"
        const val ACTION_NEW_PAGE = "de.finnbusse.betternotes.action.NEW_PAGE"

        /** Widgets and launcher shortcuts: the library (at [EXTRA_FOLDER_ID]), its file picker, its search. */
        const val ACTION_NOTES = "de.finnbusse.betternotes.action.NOTES"
        const val ACTION_IMPORT = "de.finnbusse.betternotes.action.IMPORT"
        const val ACTION_SEARCH = "de.finnbusse.betternotes.action.SEARCH"
        const val EXTRA_FOLDER_ID = "de.finnbusse.betternotes.FOLDER_ID"

        /** Opens [docId], at [pageId] or where it was left. An app that is already open is told instead of started a second time. */
        fun open(context: Context, docId: String, pageId: String?): Intent = Intent(context, MainActivity::class.java)
            .setAction(ACTION_OPEN)
            .putExtra(EXTRA_DOC_ID, docId)
            .putExtra(EXTRA_PAGE_ID, pageId)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)

        /** What [intent] asks of the library, or null. */
        fun libraryRequest(intent: Intent): LibraryRequest? = when (intent.action) {
            ACTION_NOTES -> LibraryRequest.Notes(intent.getStringExtra(EXTRA_FOLDER_ID))
            ACTION_IMPORT -> LibraryRequest.Import
            ACTION_SEARCH -> LibraryRequest.Search
            else -> null
        }

        /** The document type a launcher shortcut [action] creates, or null. */
        fun shortcutType(action: String?): DocumentType? = when (action) {
            ACTION_NEW_NOTEBOOK -> DocumentType.NOTEBOOK
            ACTION_NEW_WHITEBOARD -> DocumentType.WHITEBOARD
            else -> null
        }
    }
}
