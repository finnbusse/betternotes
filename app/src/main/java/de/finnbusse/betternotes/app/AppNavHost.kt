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
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.toRoute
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

/** Top-level navigation: library shell and editor. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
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
    val spatial: FiniteAnimationSpec<Float> = MaterialTheme.motionScheme.defaultSpatialSpec()
    val effects: FiniteAnimationSpec<Float> = MaterialTheme.motionScheme.defaultEffectsSpec()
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
