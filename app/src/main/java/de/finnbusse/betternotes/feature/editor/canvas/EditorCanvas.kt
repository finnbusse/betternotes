package de.finnbusse.betternotes.feature.editor.canvas

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.PointerInputModifierNode
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import de.finnbusse.betternotes.app.LocalAppContainer
import de.finnbusse.betternotes.core.model.PaperColors
import de.finnbusse.betternotes.core.ui.LocalFlightPage
import de.finnbusse.betternotes.core.ui.components.LocalCanvasCovers
import de.finnbusse.betternotes.core.ui.theme.BnTheme
import de.finnbusse.betternotes.feature.editor.EditorController
import de.finnbusse.betternotes.feature.editor.chrome.MakeRoomGrip
import de.finnbusse.betternotes.feature.editor.chrome.MeasurePillHost
import de.finnbusse.betternotes.feature.editor.chrome.SetSquareNode
import de.finnbusse.betternotes.feature.editor.graph.KnobBack
import de.finnbusse.betternotes.feature.editor.graph.KnobHandles
import de.finnbusse.betternotes.feature.editor.graph.PlotHandles
import kotlin.math.max

/**
 * Creates the controller of the document [docId] and keeps it alive across recompositions and
 * configuration changes. [initialPageId] scrolls to that page when the document opens. [stylus]
 * is shared by the canvases of one editor (split view), so a hand resting on one while the pen is
 * at the other is told from a finger. When the document leaves composition, pending changes are
 * saved and its pages are released.
 */
@Composable
fun rememberEditorController(
    docId: String,
    initialPageId: String? = null,
    stylus: StylusPresence = remember { StylusPresence() },
): EditorController {
    val app = LocalAppContainer.current
    val controller = remember(docId) { CanvasEditorController(app, docId, initialPageId, stylus) }
    DisposableEffect(controller) {
        onDispose { controller.dispose() }
    }
    return controller
}

/**
 * The interactive drawing surface. Fills the whole editor; [contentPadding] is the area covered
 * by floating chrome which page content should initially avoid (pages can still scroll under it).
 * It is read during layout only, so a [PaddingValues] backed by animated state (the page panel's
 * room) moves the page each frame without recomposing the canvas. So is [below], how far (px) the
 * canvas ends above the bottom edge of the window: a keyboard covers it only from there on. That is
 * the one of the system or the one for formulas ([keyboard]), whichever covers more.
 */
@Composable
fun EditorCanvas(
    controller: EditorController,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(),
    below: () -> Int = { 0 },
    keyboard: WindowInsets = NoKeyboard,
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
        pageEdge = if (dark) scheme.outlineVariant.toArgb() else 0,
        ink = scheme.primary.toArgb(),
        handleOnDark = (if (dark) scheme.onSurface else scheme.surfaceContainerLowest).toArgb(),
        flash = scheme.tertiary.copy(alpha = 0.32f).toArgb(),
        placeholder = scheme.onSurface.copy(alpha = 0.06f).toArgb(),
        // the pull indicator wears the floating chrome (like the page indicator next to it)
        pullSurface = BnTheme.floating.toArgb(),
        pullOutline = scheme.outlineVariant.copy(alpha = if (dark) 0.7f else 0.55f).toArgb(),
        pullContent = scheme.onSurface.toArgb(),
        pullShadow = Color.Black.copy(alpha = if (dark) 0.5f else 0.22f).toArgb(),
        onInk = scheme.onPrimary.toArgb(),
        inkOnLight = BnTheme.paperInk(PaperColors.WHITE).toArgb(),
        inkOnDark = BnTheme.paperInk(PaperColors.INK).toArgb(),
    )
    val covers = LocalCanvasCovers.current
    val ime = WindowInsets.ime
    val bars = WindowInsets.systemBars.union(WindowInsets.displayCutout)
    // a notebook that opens or closes flies with the page it shows
    val flight = LocalFlightPage.current
    val placed = remember { arrayOfNulls<LayoutCoordinates>(1) }
    DisposableEffect(flight, canvas) {
        if (flight != null) {
            flight.place = canvas::pageInView
            flight.canvas = placed[0]
            canvas.flight = flight
        }
        onDispose { canvas.flight = null }
    }
    key(canvas) {
        Box(modifier) {
            AndroidView(
                factory = { ctx -> CanvasHostView(ctx, canvas) },
                // The padding is read while laying out, not while composing: a padding that changes on
                // every frame (the page panel sliding in) moves the page without recomposing anything.
                modifier = Modifier.fillMaxSize().then(CancelledInputElement(canvas)).onGloballyPositioned {
                    placed[0] = it
                    flight?.canvas = it
                    canvas.host?.ink?.onSurroundingsChanged()
                }.layout { measurable, constraints ->
                    val p = contentPadding
                    val bottom = p.calculateBottomPadding().toPx()
                    // One that belongs to somebody else takes nothing of this room.
                    val keys = max(ime.getBottom(this), keyboard.getBottom(this)) - below()
                    val covered = if (bottom < keys) 0f else (keys - (bars.getBottom(this) - below()).coerceAtLeast(0)).toFloat().coerceIn(0f, bottom)
                    canvas.setContentPadding(
                        p.calculateLeftPadding(layoutDirection).toPx(),
                        p.calculateTopPadding().toPx(),
                        p.calculateRightPadding(layoutDirection).toPx(),
                        bottom,
                        keyboard = covered,
                    )
                    val placeable = measurable.measure(constraints)
                    layout(placeable.width, placeable.height) { placeable.place(0, 0) }
                },
                update = {
                    it.ink.covers = covers
                    if (canvas.colors != colors) {
                        canvas.colors = colors
                        canvas.invalidate()
                    }
                },
            )
            // what lies on the page, for TalkBack and the keyboard, and the pill: whatever they do, the canvas is not drawn for it
            MakeRoomGrip(canvas.makeRoom.grip)
            if (!canvas.readOnly) SetSquareNode(canvas.setSquare)
            canvas.graphs.guest?.let { PlotHandles(it) }
            // while a graph is open the others are ink
            if (!canvas.readOnly && canvas.graphs.session == null) KnobHandles(canvas.knobs.nodes)
            KnobBack(canvas.knobs)
            SelectionWords(canvas.travel)
            MeasurePillHost(canvas.pill, canvas::pillObstacles)
        }
    }
}

/** Says what became of a selection that was let go. There is nothing here to be seen, and it takes no touches. */
@Composable
private fun SelectionWords(travel: SelectionTravel) {
    val said = travel.spoken
    Box(
        Modifier.size(1.dp).semantics {
            liveRegion = LiveRegionMode.Polite
            if (said.isNotEmpty()) contentDescription = said
        },
    )
}

private val NoKeyboard = WindowInsets(0, 0, 0, 0)

/**
 * Tells the canvas of a cancelled gesture. Compose passes a cancel on only to a view that got the
 * first contact of the whole window; a pane whose fingers came second would wait for them forever.
 */
private data class CancelledInputElement(val canvas: CanvasEditorController) : ModifierNodeElement<CancelledInputNode>() {
    override fun create() = CancelledInputNode(canvas)
    override fun update(node: CancelledInputNode) {
        node.canvas = canvas
    }
    override fun InspectorInfo.inspectableProperties() {
        name = "cancelledInput"
    }
}

private class CancelledInputNode(var canvas: CanvasEditorController) : Modifier.Node(), PointerInputModifierNode {
    override fun onPointerEvent(pointerEvent: PointerEvent, pass: PointerEventPass, bounds: IntSize) = Unit
    override fun onCancelPointerInput() {
        canvas.host?.cancelGesture()
    }
}
