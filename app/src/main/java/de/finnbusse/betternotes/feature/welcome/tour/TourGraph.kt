package de.finnbusse.betternotes.feature.welcome.tour

import android.animation.ValueAnimator
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.feature.editor.canvas.CanvasEditorController
import de.finnbusse.betternotes.feature.editor.canvas.PageSlot
import de.finnbusse.betternotes.feature.editor.canvas.PageView
import de.finnbusse.betternotes.feature.editor.canvas.viewOf
import de.finnbusse.betternotes.feature.editor.graph.ControllerPlotCanvas
import de.finnbusse.betternotes.feature.editor.graph.GraphSession.Companion.CENTIMETRE
import de.finnbusse.betternotes.feature.editor.graph.KnobReach
import de.finnbusse.betternotes.feature.editor.graph.KnobSpot
import de.finnbusse.betternotes.feature.editor.graph.LetterRole
import de.finnbusse.betternotes.feature.editor.graph.PageGlide
import de.finnbusse.betternotes.feature.editor.graph.PlotArea
import de.finnbusse.betternotes.feature.editor.graph.PlotGuest
import de.finnbusse.betternotes.feature.editor.graph.PlotPlace
import de.finnbusse.betternotes.feature.editor.graph.PlotScene
import de.finnbusse.betternotes.feature.editor.graph.PlotSheet
import de.finnbusse.betternotes.feature.editor.graph.PlotStage
import de.finnbusse.betternotes.feature.editor.graph.PlotView
import de.finnbusse.betternotes.feature.editor.graph.SliderSpots
import de.finnbusse.betternotes.feature.editor.graph.inPx
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

// The function of the tour: one that comes with a tap for whoever does not want to type his own, and the way of the page to where a
// graph and its slider are seen beside the card. It is drawn and written as "Koordinatensystem" does it, only without its keyboard.

/**
 * Draws `y = a·x²` with its slider on the page [ps], where nothing is, and makes ink of it in one step of undo. [area] is what is seen
 * of the page between the bars and the card (px of the canvas); [see] gets what has to be seen before it comes. False when the page did
 * not take it. Whoever cancels it finds the page as it was, or the whole graph on it.
 */
internal suspend fun CanvasEditorController.drawExample(ps: PageSlot, area: Rect, see: (PlotScene) -> Unit): Boolean {
    selectionState.clear()
    val page = ControllerPlotCanvas(this, ps.id, viewport.width / density < NARROW_DP)
    // on a phone the slider comes to stand below the graph
    val room = if (page.isNarrow) SLIDER_PT * viewport.scale else 0f
    val spot = PlotPlace.look(this, ps, area.top, (area.bottom - room).coerceAtLeast(area.top + 1f))
    val session = graphDesk.sessionOn(ps, spot)
    val exact = !tools.adaptInk
    val guest = PlotGuest(session, page, pill, exact = exact)
    guest.onGone = { guests.remove(guest) }
    guest.isBlocked = { true }
    var isLost = false
    guest.onPageLost = { isLost = true; guests.remove(guest) }
    val hasCome = CompletableDeferred<Unit>()
    guest.onShown = { hasCome.complete(Unit) }
    var isInk = false
    try {
        val moves = ValueAnimator.areAnimatorsEnabled()
        guests.add(guest)
        guest.sync()
        withTimeoutOrNull(COMES_MS) { hasCome.await() }
        guest.showHandles(false)
        delay(LOOKS_MS)
        val plot = PlotArea.of(session.originX, session.originY, session.tickX, session.tickY, session.range)
        val line = LetterRole.ELSEWHERE.line
        val slider = SliderSpots.find(line, session.originX, session.originY, plot, emptyList(), page.sliderPage, page.isNarrow)
        see(PlotScene(plot, listOf(SliderSpots.box(line, slider.x, slider.y))))
        if (moves) delay(AXES_MS)
        for (char in EXAMPLE) session.type(char)
        guest.sync()
        if (moves) delay(CURVE_MS)
        // a page that is held is not written on
        while (input.needsStillPage) delay(LOOKS_MS)
        val ink = if (isLost) null else PlotSheet.of(session, exact = exact)?.let { page.insert(it.inkText()) }
        isInk = ink != null
        if (ink != null) guest.land(ink)
        return isInk
    } finally {
        if (!isInk) guest.leave()
    }
}

/** A slider on the page [ps] that can be pulled, the last one first. */
internal fun CanvasEditorController.sliderOn(ps: PageSlot): KnobSpot? = knobs.spotsOf(ps).lastOrNull { it.isPullable && it.box != null }

/** The graph of [slider] on the page [ps] and the slider itself, as what is to be seen; null when it has none. */
internal fun CanvasEditorController.sceneOf(ps: PageSlot, slider: KnobSpot): PlotScene? {
    val page = ps.engine ?: return null
    val out = FloatArray(PLOT)
    engineCall { NativeEngine.plotAt(page.handle, slider.askX, slider.askY, 0f, out) } ?: return null
    return PlotScene(PlotArea(out[6], out[7], out[8], out[9]), listOf(slider.whole()))
}

/** What lies at [bounds] (px of the canvas) on the page [ps] as what is to be seen. */
internal fun CanvasEditorController.sceneOf(ps: PageSlot, bounds: Rect): PlotScene =
    PlotScene(PlotArea(toPageX(ps, bounds.left), toPageY(ps, bounds.top), toPageX(ps, bounds.right), toPageY(ps, bounds.bottom)), emptyList())

/** All of the slider in pt, as long as nearly every one is. */
private fun KnobSpot.whole(): Rect {
    val from = box?.left ?: x
    return Rect(from, (box?.top ?: y) - radius, maxOf(from + (TICKS + 1) * CENTIMETRE * stretch, x + radius), y + NUMBERS_PT * stretch)
}

/** Where the knob of [slider] is seen on [ps] (px of the canvas), how long one of its ticks is, and whether it has more room on the right. */
internal fun CanvasEditorController.knobAt(ps: PageSlot, slider: KnobSpot): Triple<Offset, Float, Boolean> {
    val tick = CENTIMETRE * slider.stretch
    return Triple(Offset(toScreenX(ps, slider.x), toScreenY(ps, slider.y)), tick * viewport.scale, slider.x + 1.5f * tick <= (slider.box?.left ?: slider.x) + TICKS * tick)
}

/** The page [ps] goes as little out of its place as it has to for all of [scene] to be seen in [area], with [glide], which also knows the way back. */
internal fun CanvasEditorController.goTo(ps: PageSlot, scene: PlotScene, area: Rect, glide: PageGlide) {
    val d = density
    val stage = PlotStage(area.left / d, area.right / d, 0f, area.top / d, area.bottom / d, isNarrow = area.width / d < NARROW_DP, pageWidth = ps.clipW)
    val view = (glide.view ?: viewOf(ps)).inPx(1f / d)
    val slider = scene.sliders.firstOrNull()
    // in a low window the page would have to become so small for all of it that a finger could not take the slider any more: then the slider is
    // worth more than the end of the axes
    val least = if (slider == null) 0f else maxOf(viewport.minScale / d, KnobReach.LEAST_CM_DP * MORE_THAN_LEAST / CENTIMETRE)
    if (view.scale >= least && PlotView.isSeen(stage, scene, view)) return
    var to = PlotView.makeWay(stage, scene, emptyList(), view, slider, isMoved = false) ?: if (view.scale < least) view else return
    if (slider != null && to.scale < least) {
        to = PageView(least, to.left + slider.center.x * (to.scale - least), (area.bottom / d) - SLIDER_BELOW_DP - slider.bottom * least)
    }
    glide.to(to.inPx(d), animate = ValueAnimator.areAnimatorsEnabled())
}

/** What is typed for whoever does not want to: with a letter, so that there is something to pull. */
private const val EXAMPLE = "ax²"

/** A window that is narrower has no room for a slider beside a graph. */
private const val NARROW_DP = 600f

/** A slider is at least so far above the card. */
private const val SLIDER_BELOW_DP = 8f

/** A slider is seen a little larger than it has to be for a finger to take it. */
private const val MORE_THAN_LEAST = 1.08f

/** A slider below a graph takes so much of the page, its distance from the graph too (pt). */
private const val SLIDER_PT = 84f

/** So many ticks nearly every slider has, and its numbers reach so far below its line (pt). */
private const val TICKS = 6
private const val NUMBERS_PT = 17f

/** So many numbers `plotAt` says about a graph. */
private const val PLOT = 11

/** The axes are waited for no longer than this, … */
private const val COMES_MS = 1_500L

/** … so long somebody looks what else is on the page, … */
private const val LOOKS_MS = 120L

/** … then the axes are seen for a moment before the curve grows on them, … */
private const val AXES_MS = 260L

/** … and that has grown before it becomes ink. */
private const val CURVE_MS = 750L
