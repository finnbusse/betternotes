package de.finnbusse.betternotes.feature.editor.graph

import android.graphics.RectF
import kotlin.math.abs

// A graph while one of its sliders is pulled, in pieces that change at different times: axes and
// writing when the finger rests, the sliders when a line grows, the curves and the value all the time.
// The engine draws them on a background thread; nothing here changes once it is made.

/** Name and value above a slider: [left] and [baseline] are where they begin on the page, in pt. [knob] is the ink below them that goes along. */
internal class NamePicture(val ink: InkPicture, val left: Float, val baseline: Float, val knob: InkPicture)

/** A number below a slider, and where it stands (pt). [place] tells it from the others of the graph, whatever it says. */
internal class NumberPicture(val place: Int, val ink: InkPicture, val area: RectF = ink.bounds)

/** The sliders of a graph: what never fades, and their numbers. */
internal class SliderPicture(val fixed: InkPicture, val numbers: List<NumberPicture>)

/**
 * What is seen of a graph with the slider that is pulled at [rest].
 *
 * @property curves what the letter moves; empty when nothing has a value there
 * @property sliders null when they look as in the picture before, and
 * @property still axes, writing and all other curves, null when they stay as they are
 */
internal class PullPicture(val rest: KnobRest, val curves: InkPicture, val name: NamePicture, val sliders: SliderPicture?, val still: AxesPicture?)

/** Draws [PullPicture]s of one graph. Everything on the one background thread. */
internal class PullDrawer(private val text: PlotText, private val engine: PlotOutlines = PlotOutlines.Native) {
    /** The line in the last picture of the sliders. */
    private var line: SliderLine? = null
    private var zero = 0

    /** [withStill]: axes and writing are drawn as well, with their places for these curves. */
    fun draw(rest: KnobRest, withStill: Boolean): PullPicture {
        val hasMoved = rest.line != line || rest.zero != zero
        line = rest.line
        zero = rest.zero
        return PullPicture(
            rest,
            curves = text.moving(rest)?.let { InkPicture.of(strokes(engine.preview(it))) } ?: NOTHING,
            name = name(rest),
            sliders = if (hasMoved) sliders(rest) else null,
            still = if (withStill) still(rest) else null,
        )
    }

    private fun still(rest: KnobRest): AxesPicture =
        AxesPicture(strokes(engine.preview(text.still(rest))), text.area.left, text.area.top, text.area, 0f, 0f)

    fun name(rest: KnobRest): NamePicture = SliderStrokes.name(strokes(engine.preview(text.named(rest))), text.slider.at(rest))

    fun sliders(rest: KnobRest): SliderPicture = SliderStrokes.sliders(strokes(engine.preview(text.sliders(rest))), listOf(text.slider.at(rest)) + text.others)

    private companion object {
        val NOTHING = InkPicture(emptyList())
    }
}

/** Tells the strokes of sliders from each other by where they lie: line, ticks, numbers, knob and name. */
internal object SliderStrokes {
    /** Name and knob in [ink], which is [slider] alone. */
    fun name(ink: List<AxisStroke>, slider: SliderInk): NamePicture {
        val y = slider.y.toFloat()
        val high = slider.stretchY.toFloat()
        val name = ink.filter { it.area.centerY() < y - WRITING_PT * high }
        // the only thing on the line that is higher than a tick
        val knob = ink.filter { abs(it.area.centerY() - y) < high && it.area.height() > KNOB_PT * high }
        return NamePicture(InkPicture.of(name), slider.tickX(slider.line.from.toFloat()), y - NAME_PT * high, InkPicture.of(knob))
    }

    /** Lines and numbers in [ink], which is all of [all] without knob and name of the first. */
    fun sliders(ink: List<AxisStroke>, all: List<SliderInk>): SliderPicture {
        val fixed = ArrayList<AxisStroke>()
        val numbers = HashMap<Int, ArrayList<AxisStroke>>()
        for (stroke in ink) {
            val place = placeOf(stroke.area, all)
            if (place < 0) fixed += stroke else numbers.getOrPut(place) { ArrayList() } += stroke
        }
        return SliderPicture(InkPicture.of(fixed), numbers.map { (place, ink) -> NumberPicture(place, InkPicture.of(ink)) })
    }

    /** The number a stroke in [area] belongs to: three for each slider, at its first tick, its 0 and its last; -1 for everything else. */
    private fun placeOf(area: RectF, sliders: List<SliderInk>): Int {
        for ((i, s) in sliders.withIndex()) {
            val below = (area.centerY() - s.y.toFloat()) / s.stretchY.toFloat()
            if (below < WRITING_PT || below > NUMBERS_PT) continue
            val ticks = intArrayOf(s.line.from, 0, s.line.to)
            val nearest = ticks.indices.minBy { abs(s.tickX(ticks[it].toFloat()) - area.centerX()) }
            if (abs(s.tickX(ticks[nearest].toFloat()) - area.centerX()) < s.tickPt) return i * ticks.size + nearest
        }
        return -1
    }

    /** The baseline of name and value lies so far above the line, in pt. */
    const val NAME_PT = 10f

    /** A knob is higher than this, a tick is not. */
    private const val KNOB_PT = 7f

    /** Nothing but writing is so far from the line, … */
    private const val WRITING_PT = 5f

    /** … and all numbers end nearer to it than this. */
    private const val NUMBERS_PT = 18f
}
