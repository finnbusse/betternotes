package de.finnbusse.betternotes.app

import android.net.Uri
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.toRoute
import de.finnbusse.betternotes.core.ui.Flying
import de.finnbusse.betternotes.core.ui.PageFlights
import de.finnbusse.betternotes.core.ui.UnderFlights
import de.finnbusse.betternotes.feature.editor.EditorScreen
import de.finnbusse.betternotes.feature.editor.SplitViewState
import de.finnbusse.betternotes.feature.editor.chrome.EditorLayoutState
import de.finnbusse.betternotes.feature.editor.graph.WatchSystemKeyboard
import de.finnbusse.betternotes.feature.library.LibraryRequest
import de.finnbusse.betternotes.feature.library.LibraryShell
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable

@Serializable
data object LibraryRoute

@Serializable
data class EditorRoute(
    val docId: String,
    val pageId: String? = null,
    /** What was searched for: these words are marked on the page once it is shown. */
    val query: String? = null,
)

/**
 * Opens what a widget, a shortcut or another window asked for; a notebook that is gone leads to the
 * library. An editor that is open brings it to the front itself ([SplitViewState.wanted]): what is
 * on screen already stays as it is, of two notebooks the one that was asked for becomes the active
 * one, and a third takes the place of both.
 */
suspend fun NavHostController.openFromOutside(app: AppContainer, route: EditorRoute, split: SplitViewState) {
    val document = app.library.getDocument(route.docId)
    if (document == null || document.trashedAt != null) {
        popBackStack<LibraryRoute>(inclusive = false)
        return
    }
    app.library.openTab(route.docId)
    if (currentBackStackEntry?.destination?.hasRoute<EditorRoute>() == true) {
        split.wanted = SplitViewState.Wanted(route.docId, route.pageId)
        return
    }
    navigate(route) {
        popUpTo<EditorRoute> { inclusive = true }
        launchSingleTop = true
    }
}

/** Top-level navigation: library shell and editor. A notebook opens out of its card and goes back into it ([Flying]). */
@Composable
fun AppNavHost(
    navController: NavHostController,
    importPdfUri: Uri?,
    onImportHandled: () -> Unit,
    modifier: Modifier = Modifier,
    // Whoever opens a notebook from outside has to know which two are on screen. Saved with the
    // instance state; it ends when the library is shown again.
    split: SplitViewState = rememberSaveable(saver = SplitViewState.Saver) { SplitViewState() },
    request: LibraryRequest? = null,
    onRequestHandled: () -> Unit = {},
) {
    val app = LocalAppContainer.current
    val scope = rememberCoroutineScope()
    val flights = remember { PageFlights() }
    // How the editor is set up: the page panel and a folded toolbar.
    val layout = rememberSaveable(saver = EditorLayoutState.Saver) { EditorLayoutState(app.settings.settings.value.pagePanelOpen) }

    // in every field of the app the keyboard of the system shows how it moves here
    WatchSystemKeyboard()

    fun openEditor(docId: String, pageId: String?, query: String? = null) {
        scope.launch { app.library.openTab(docId) }
        navController.navigate(EditorRoute(docId, pageId, query)) {
            popUpTo<EditorRoute> { inclusive = true }
            launchSingleTop = true
        }
    }

    // The library answers it: a notebook that is open is closed first, and saved with that.
    LaunchedEffect(request) { if (request != null) navController.popBackStack<LibraryRoute>(inclusive = false) }

    fun forgetEditor() {
        split.close()
        layout.reset(app.settings.settings.value.pagePanelOpen)
    }

    NavHost(
        navController = navController,
        startDestination = LibraryRoute,
        modifier = modifier,
        // the screens themselves move ([Flying])
        enterTransition = { flights.begin(); EnterTransition.None },
        exitTransition = { flights.begin(); ExitTransition.None },
        popEnterTransition = { flights.begin(); EnterTransition.None },
        popExitTransition = { flights.begin(); ExitTransition.None },
        predictivePopEnterTransition = { flights.begin(pulled = true); EnterTransition.None },
        predictivePopExitTransition = { flights.begin(pulled = true); ExitTransition.None },
    ) {
        composable<LibraryRoute> {
            // A back gesture shows the library before it is decided whether one goes there.
            val lifecycle = LocalLifecycleOwner.current.lifecycle
            LaunchedEffect(lifecycle) { lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) { forgetEditor() } }
            UnderFlights(flights) {
                LibraryShell(
                    onOpenDocument = { docId, pageId ->
                        forgetEditor()
                        flights.openFromCard(docId)
                        openEditor(docId, pageId)
                    },
                    onOpenHit = { docId, pageId, query ->
                        forgetEditor()
                        openEditor(docId, pageId, query)
                    },
                    importPdfUri = importPdfUri,
                    onImportHandled = onImportHandled,
                    request = request,
                    onRequestHandled = onRequestHandled,
                )
            }
        }
        composable<EditorRoute> { entry ->
            val route = entry.toRoute<EditorRoute>()
            // Another tab is another notebook on the same screen: nothing but the paper changes, what
            // the other half shows stays, and one step back leads to the library.
            var docId by rememberSaveable { mutableStateOf(route.docId) }
            val current by navController.currentBackStackEntryAsState()
            val onTop = split.secondDocId.takeIf { split.secondActive } ?: docId
            Flying(flights, onTop, isGone = current != null && current?.id != entry.id) {
                EditorScreen(
                    docId = docId,
                    initialPageId = route.pageId,
                    markedWords = route.query,
                    onBack = { if (!navController.popBackStack()) navController.navigate(LibraryRoute) },
                    onSwitchDocument = { docId = it },
                    split = split,
                    layout = layout,
                )
            }
        }
    }
}
