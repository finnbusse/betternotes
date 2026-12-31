package de.finnbusse.betternotes.feature.welcome

import android.util.Log
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.lifecycle.Lifecycle
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavHostController
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner
import androidx.navigationevent.compose.rememberNavigationEventDispatcherOwner
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.app.EditorRoute
import de.finnbusse.betternotes.app.LibraryRoute
import de.finnbusse.betternotes.app.LoadingPane
import de.finnbusse.betternotes.app.LocalAppContainer
import de.finnbusse.betternotes.app.openFromOutside
import de.finnbusse.betternotes.core.data.SettingsRepository
import de.finnbusse.betternotes.core.data.newId
import de.finnbusse.betternotes.core.model.AppSettings
import de.finnbusse.betternotes.core.model.ToolState
import de.finnbusse.betternotes.feature.editor.SplitViewState
import de.finnbusse.betternotes.feature.library.LibraryRequest
import de.finnbusse.betternotes.feature.library.SettingsPage
import de.finnbusse.betternotes.feature.settings.backup.BackupManager
import de.finnbusse.betternotes.feature.welcome.ink.moves
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** The welcome once more, for somebody who has the app already. It stays open when the window is made anew. */
@Stable
class WelcomeDoor {
    /** The welcome is over the app. */
    var isAgain by mutableStateOf(false)
        private set

    /**
     * Shows the welcome over whatever is open, all of it, as somebody new sees it. What one answers holds until its end and is
     * stored nowhere, no notebook is made but the one of the tour, and wherever it lets one out the app is as it was.
     */
    fun again() {
        isAgain = true
    }

    internal fun close() {
        isAgain = false
    }

    /** The first notebook has its name before it is there: made twice, or in two windows, it is still one. */
    internal val firstId = newId()
}

/** What was gone through once more is over, wherever one was in it: the app is as it was before. */
internal fun AppContainer.closeWelcome() {
    if (welcome.isAgain) scope.launch { settings.endRehearsal() }
    welcome.close()
}

/**
 * The way into the [app]: at once, and for somebody who is new through the welcome. As long as that is not over the app is not there
 * at all, or lies under the ink where nothing reaches it.
 *
 * @param isAsked something was opened from outside and is not shown yet. That comes first: the welcome steps aside.
 * @param onRequest asks the library for something, as a widget does
 * @param onKnown it is known who comes in, and that is what is seen from now on
 */
@Composable
internal fun Entrance(nav: NavHostController, split: SplitViewState, isAsked: Boolean, onRequest: (LibraryRequest) -> Unit, onKnown: () -> Unit, app: @Composable () -> Unit) {
    val container = LocalAppContainer.current
    val door = container.welcome
    // Decided once: behind a file picker or after the end of the process it would look different. Whoever has been through is through.
    val isDone = remember { container.settings.settings.value.onboardingDone }
    var meetsNew by rememberSaveable { mutableStateOf<Boolean?>(null) }
    val isNew = if (isDone) false else meetsNew
    LaunchedEffect(Unit) {
        // Whoever comes back into the middle of the welcome ends it there.
        if (isNew == true) return@LaunchedEffect
        val comesBack = meetsNew != null
        if (isDone) meetsNew = false
        container.scope.async {
            val finish = WelcomeFinish(container)
            finish.goOn()
            // Whoever comes back into a tour goes on with it.
            if (!comesBack) finish.tidy()
        }.await()
        if (meetsNew == null) meetsNew = !isAsked && container.meetsSomebodyNew()
    }
    if (isNew == null) {
        LoadingPane()
        return
    }
    SideEffect { onKnown() }

    val isOver = isNew || door.isAgain
    var isAppThere by remember { mutableStateOf(!isNew) }
    fun open() {
        isAppThere = true
        meetsNew = false
        container.closeWelcome()
    }
    Box(Modifier.fillMaxSize()) {
        if (isAppThere) Under(isOver, app)
        if (isOver) {
            // Between the app and the welcome: what that lets through ends here.
            Box(Modifier.fillMaxSize().pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent().changes.forEach { it.consume() } } })
            Over(nav, split, isAgain = !isNew, isAsked, onRequest, onApp = { isAppThere = true }, onGone = ::open)
        }
    }
}

/** The app. While it is [covered], neither a finger nor a key, the back gesture or TalkBack gets to it. */
@Composable
private fun Under(covered: Boolean, app: @Composable () -> Unit) {
    // Only as long as it is covered: a sheet has a window of its own and must find the way back that belongs to that.
    val deaf = rememberNavigationEventDispatcherOwner(enabled = false)
    val back = if (covered) arrayOf(LocalNavigationEventDispatcherOwner provides deaf) else emptyArray()
    val shut = if (!covered) Modifier else Modifier.focusProperties { onEnter = { cancelFocusChange() } }.focusGroup().clearAndSetSemantics { }
    Box(Modifier.fillMaxSize().then(shut)) {
        CompositionLocalProvider(*back, content = app)
    }
}

/** The welcome, and what it leaves behind. */
@Composable
private fun Over(
    nav: NavHostController,
    split: SplitViewState,
    isAgain: Boolean,
    isAsked: Boolean,
    onRequest: (LibraryRequest) -> Unit,
    onApp: () -> Unit,
    onGone: () -> Unit,
) {
    val app = LocalAppContainer.current
    val state = rememberSaveable(saver = WelcomeState.Saver) { WelcomeState(name = if (isAgain) "" else app.settings.settings.value.displayName) }
    val firstId = rememberSaveable { app.welcome.firstId }
    val finish = remember { WelcomeFinish(app) }
    val focus = LocalFocusManager.current
    var tour by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) {
        if (isAgain) {
            focus.clearFocus(force = true)
        } else {
            finish.begin()
            // Noted before the first notebook is there: to somebody new nothing is new.
            app.news.due(isUsed = false)
        }
    }
    // Something was opened from outside meanwhile: that comes first. Who has chosen nothing yet is asked the next time.
    LaunchedEffect(isAsked) {
        if (!isAsked) return@LaunchedEffect
        val answers = WelcomeAnswers(firstId, state)
        if (!isAgain && answers.hasMore) app.scope.launch { finish.write(answers) }
        onGone()
    }

    // In the scope of the app: what was begun is written to the end, whatever becomes of this window.
    suspend fun <T> toTheEnd(block: suspend () -> T): T = app.scope.async { block() }.await()

    /** Writes down what was chosen and puts the app under the ink where [end] says. */
    suspend fun lead(end: WelcomeEnd) {
        var id = firstId
        if (!isAgain) {
            val answers = WelcomeAnswers(firstId, state)
            toTheEnd { if (end == WelcomeEnd.BRING_BACK) finish.leave(answers) else finish.write(answers) }
            if (app.library.getDocument(firstId) != null) app.showsFirstPages()
        } else {
            app.settings.endRehearsal()
            if (end == WelcomeEnd.TOUR) id = toTheEnd { finish.trialNotebook() }
        }
        onApp()
        if (end == WelcomeEnd.BRING_BACK && !isAgain) onRequest(LibraryRequest.Settings(SettingsPage.DATA))
        // The host of the screens knows them only once it is there itself.
        nav.currentBackStackEntryFlow.first()
        if (end == WelcomeEnd.TOUR && app.library.getDocument(id) != null) {
            nav.openFromOutside(app, EditorRoute(id), split)
            nav.awaitScreen { it.destination.hasRoute<EditorRoute>() }
            app.awaitPage(id)
            tour = id
        } else if (!isAgain) {
            nav.awaitScreen { it.destination.hasRoute<LibraryRoute>() }
        }
        if (moves()) delay(SETTLES_MS)
    }

    Welcome(
        state, isAgain,
        onEnd = { end ->
            try {
                lead(end)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Whatever is missing now: the way into the app is open.
                Log.w("BnWelcome", "not led to $end: ${e.javaClass.simpleName}")
                onApp()
            }
        },
        onGone = {
            tour?.let { app.tour.begin(it, isAgain) }
            onGone()
        },
        onCovered = { app.settings.rehearseAsNew() },
    )
}

/** From now on until the end of the rehearsal the app knows nothing of what the welcome asks for. */
private suspend fun SettingsRepository.rehearseAsNew() {
    rehearse()
    val new = AppSettings()
    update {
        it.withPaper(new.paper).copy(
            displayName = new.displayName, themeMode = new.themeMode, dynamicColor = new.dynamicColor, accent = new.accent,
            stylusSeen = new.stylusSeen, fingerDrawing = new.fingerDrawing, fingerChosen = new.fingerChosen,
        )
    }
    updateToolState { ToolState() }
}

/**
 * Whether somebody opens the app who has never used it: nothing is in the library or in its trash, nothing was ever set outside of the
 * welcome, and it was opened for its own sake. Who has used it is noted, so that an empty library never brings the welcome later.
 */
internal suspend fun AppContainer.meetsSomebodyNew(): Boolean = try {
    val stored = settings.loaded()
    when {
        stored.onboardingDone -> false
        // The next start asks again.
        news.isOpenedForSomething || withContext(Dispatchers.IO) { BackupManager.restorePending(context.filesDir) } -> false
        db.safetyDao().getDocumentIds().isEmpty() && db.folderDao().getAll().isEmpty() && (stored == AppSettings() || WelcomeFinish(this).hasBegun()) -> true
        else -> {
            settings.update { it.copy(onboardingDone = true) }
            false
        }
    }
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    Log.w("BnWelcome", "not known whether somebody is new: ${e.javaClass.simpleName}")
    false
}

/** Until the screen that [wanted] describes is on top and has come to rest. */
private suspend fun NavHostController.awaitScreen(wanted: (NavBackStackEntry) -> Boolean) {
    val entry = currentBackStackEntryFlow.first { wanted(it) }
    entry.lifecycle.currentStateFlow.first { it == Lifecycle.State.RESUMED }
}

/** Until the first page of [docId] is open in the editor. Goes on without it when that takes too long: the page comes later, then. */
private suspend fun AppContainer.awaitPage(docId: String) = withContext(Dispatchers.Default) {
    withTimeoutOrNull(WAITS_MS) {
        val page = pages.getFirstPage(docId) ?: return@withTimeoutOrNull
        while (!pageStore.isOpen(page.id)) delay(20)
    }
}

/** Draws the small pictures of the new notebooks: the library has them from its first frame on. */
private suspend fun AppContainer.showsFirstPages() = withContext(Dispatchers.Default) {
    withTimeoutOrNull(WAITS_MS) {
        val pages = firstPages.first { it.isNotEmpty() }.values
        coroutineScope { pages.forEach { page -> launch { thumbnails.load(page, CARD_WIDTH_PX) } } }
    }
}

/** So long the app has under the ink to come to rest: the longest movement of the library. */
private const val SETTLES_MS = 350L

/** So long the ink waits for something that is only nice to have. */
private const val WAITS_MS = 1_500L

/** As wide as the cards of the library ask for them. */
private const val CARD_WIDTH_PX = 480
