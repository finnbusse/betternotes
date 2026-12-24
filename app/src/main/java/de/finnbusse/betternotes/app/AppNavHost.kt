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

/** Top-level navigation: library shell and editor. A notebook opens out of its card and goes back into it ([Flying]). */
@Composable
fun AppNavHost(
    navController: NavHostController,
    importPdfUri: Uri?,
    onImportHandled: () -> Unit,
    onOpenInNewWindow: (docId: String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val app = LocalAppContainer.current
    val scope = rememberCoroutineScope()
    val flights = remember { PageFlights() }
    // The editor's split view outlives switching tabs (each tab is its own destination) and is
    // saved with the instance state; it ends when the library is shown again.
    val split = rememberSaveable(saver = SplitViewState.Saver) { SplitViewState() }

    // How the editor is set up outlives switching tabs, too: the page panel and a folded toolbar.
    val layout = rememberSaveable(saver = EditorLayoutState.Saver) { EditorLayoutState() }

    fun openEditor(docId: String, pageId: String?, query: String? = null) {
        scope.launch { app.library.openTab(docId) }
        navController.navigate(EditorRoute(docId, pageId, query)) {
            popUpTo<EditorRoute> { inclusive = true }
            launchSingleTop = true
        }
    }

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
