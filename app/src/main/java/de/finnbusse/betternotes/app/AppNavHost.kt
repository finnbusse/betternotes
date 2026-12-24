package de.finnbusse.betternotes.app

import android.net.Uri
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.toRoute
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
    if (route.pageId == null && open == route.docId) return
    navigate(route) {
        popUpTo<EditorRoute> { inclusive = true }
        launchSingleTop = true
    }
}

/** Top-level navigation: library shell and editor. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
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
    val spatial: FiniteAnimationSpec<Float> = MaterialTheme.motionScheme.defaultSpatialSpec()
    val effects: FiniteAnimationSpec<Float> = MaterialTheme.motionScheme.defaultEffectsSpec()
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

    NavHost(
        navController = navController,
        startDestination = LibraryRoute,
        modifier = modifier,
        enterTransition = { fadeIn(effects) + scaleIn(spatial, initialScale = 0.96f) },
        exitTransition = { fadeOut(effects) },
        popEnterTransition = { fadeIn(effects) },
        popExitTransition = { fadeOut(effects) + scaleOut(spatial, targetScale = 0.96f) },
    ) {
        composable<LibraryRoute> {
            LaunchedEffect(Unit) {
                split.close()
                layout.reset()
            }
            LibraryShell(
                onOpenDocument = { docId, pageId -> openEditor(docId, pageId) },
                onOpenHit = ::openEditor,
                importPdfUri = importPdfUri,
                onImportHandled = onImportHandled,
                request = request,
                onRequestHandled = onRequestHandled,
            )
        }
        composable<EditorRoute> { entry ->
            val route = entry.toRoute<EditorRoute>()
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
