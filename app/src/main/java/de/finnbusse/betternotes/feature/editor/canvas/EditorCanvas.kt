package de.finnbusse.betternotes.feature.editor.canvas

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.viewinterop.AndroidView
import de.finnbusse.betternotes.app.LocalAppContainer
import de.finnbusse.betternotes.core.ui.theme.BnTheme
import de.finnbusse.betternotes.feature.editor.EditorController

/**
 * Creates the controller of the document [docId] and keeps it alive across recompositions and
 * configuration changes. [initialPageId] scrolls to that page when the document opens. When the
 * document leaves composition, pending changes are saved and its pages are released.
 */
@Composable
fun rememberEditorController(docId: String, initialPageId: String? = null): EditorController {
    val app = LocalAppContainer.current
    val controller = remember(docId) { CanvasEditorController(app, docId, initialPageId) }
    DisposableEffect(controller) {
        onDispose { controller.dispose() }
    }
    return controller
}

/**
 * The interactive drawing surface. Fills the whole editor; [contentPadding] is the area covered
 * by floating chrome which page content should initially avoid (pages can still scroll under it).
 */
@Composable
fun EditorCanvas(
    controller: EditorController,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(),
) {
    val canvas = controller as? CanvasEditorController
    if (canvas == null) {
        // Preview controllers (chrome screenshots) have no document to draw.
        Box(modifier.background(BnTheme.backdrop))
        return
    }
    val scheme = MaterialTheme.colorScheme
    val dark = BnTheme.isDark
    val colors = CanvasColors(
        backdrop = BnTheme.backdrop.toArgb(),
        pageShadow = scheme.scrim.copy(alpha = if (dark) 0.5f else 0.16f).toArgb(),
        ink = scheme.primary.toArgb(),
        handleFill = (if (dark) scheme.onSurface else scheme.surfaceContainerLowest).toArgb(),
        flash = scheme.tertiary.copy(alpha = 0.32f).toArgb(),
        placeholder = scheme.onSurface.copy(alpha = 0.06f).toArgb(),
        // the pull indicator wears the floating chrome (like the page indicator next to it)
        pullSurface = BnTheme.floating.toArgb(),
        pullOutline = scheme.outlineVariant.copy(alpha = if (dark) 0.7f else 0.55f).toArgb(),
        pullContent = scheme.onSurface.toArgb(),
        pullShadow = Color.Black.copy(alpha = if (dark) 0.5f else 0.22f).toArgb(),
        onInk = scheme.onPrimary.toArgb(),
    )
    val density = LocalDensity.current
    val direction = LocalLayoutDirection.current
    val padL = with(density) { contentPadding.calculateLeftPadding(direction).toPx() }
    val padT = with(density) { contentPadding.calculateTopPadding().toPx() }
    val padR = with(density) { contentPadding.calculateRightPadding(direction).toPx() }
    val padB = with(density) { contentPadding.calculateBottomPadding().toPx() }
    key(canvas) {
        AndroidView(
            factory = { ctx -> CanvasHostView(ctx, canvas) },
            modifier = modifier,
            update = {
                if (canvas.colors != colors) {
                    canvas.colors = colors
                    canvas.invalidate()
                }
                canvas.setContentPadding(padL, padT, padR, padB)
            },
        )
    }
}
