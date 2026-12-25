package de.finnbusse.betternotes.app

import android.net.Uri
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigation.NavBackStackEntry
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
 * Opens what a widget, a shortcut or another window asked for. A notebook that is on screen
 * already stays as it is; one that is gone leads to the library. Of two side by side in [split]
 * the one that was asked for becomes the active one; a third takes the place of both.
 */
suspend fun NavHostController.openFromOutside(app: AppContainer, route: EditorRoute, split: SplitViewState) {
    val document = app.library.getDocument(route.docId)
    if (document == null || document.trashedAt != null) {
        popBackStack<LibraryRoute>(inclusive = false)
        return
    }
    app.library.openTab(route.docId)
    val entry = currentBackStackEntry?.takeIf { it.destination.hasRoute<EditorRoute>() }
    val open = entry?.toRoute<EditorRoute>()?.docId
    if (open != null && split.isOpen) {
        if (route.docId == open || route.docId == split.secondDocId) {
            split.wanted = SplitViewState.Wanted(route.docId, route.pageId)
            return
        }
        split.close()
    }
    if (open == route.docId) {
        // Its editor stays, with everything that can be undone there, and only turns to the page.
        if (route.pageId != null) split.wanted = SplitViewState.Wanted(route.docId, route.pageId)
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
    onOpenInNewWindow: (docId: String) -> Unit,
    modifier: Modifier = Modifier,
    // The editor's split view outlives switching tabs (each tab is its own destination) and is
    // saved with the instance state; it ends when the library is shown again.
    split: SplitViewState = rememberSaveable(saver = SplitViewState.Saver) { SplitViewState() },
    request: LibraryRequest? = null,
    onRequestHandled: () -> Unit = {},
) {
    val app = LocalAppContainer.current
    val scope = rememberCoroutineScope()
    val flights = remember { PageFlights() }
    // How the editor is set up outlives switching tabs, too: the page panel and a folded toolbar.
    val layout = rememberSaveable(saver = EditorLayoutState.Saver) { EditorLayoutState() }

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
        layout.reset()
    }

    fun NavBackStackEntry.isEditor() = destination.hasRoute<EditorRoute>()
    fun AnimatedContentTransitionScope<NavBackStackEntry>.begin(pulled: Boolean = false) =
        flights.begin(overEditor = initialState.isEditor() && targetState.isEditor(), pulled = pulled)

    NavHost(
        navController = navController,
        startDestination = LibraryRoute,
        modifier = modifier,
        // the screens themselves move ([Flying])
        enterTransition = { begin(); EnterTransition.None },
        exitTransition = { begin(); ExitTransition.None },
        popEnterTransition = { begin(); EnterTransition.None },
        popExitTransition = { begin(); ExitTransition.None },
        predictivePopEnterTransition = { begin(pulled = true); EnterTransition.None },
        predictivePopExitTransition = { begin(pulled = true); ExitTransition.None },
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
            val current by navController.currentBackStackEntryAsState()
            Flying(flights, route.docId, isGone = current != null && current?.id != entry.id) {
                EditorScreen(
                    docId = route.docId,
                    initialPageId = route.pageId,
                    markedWords = route.query,
                    onBack = { if (!navController.popBackStack()) navController.navigate(LibraryRoute) },
                    onSwitchDocument = { openEditor(it, null) },
                    onOpenInNewWindow = onOpenInNewWindow,
                    split = split,
                    layout = layout,
                )
            }
        }
    }
}
