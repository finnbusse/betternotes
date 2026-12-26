package de.finnbusse.betternotes.feature.editor.graph

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import de.finnbusse.betternotes.feature.editor.canvas.CanvasSprings
import de.finnbusse.betternotes.feature.editor.canvas.HeldLook
import de.finnbusse.betternotes.feature.editor.canvas.PageGuide
import de.finnbusse.betternotes.feature.editor.render.InkGround
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * How large a knob and its value are while a finger has them. They grow from their ink ([grown] 0) to
 * where they look out from under the fingertip ([grown] 1), whatever the zoom. All in px.
 *
 * @param scale px per pt of the page
 */
internal class KnobSize(private val density: Float) {
    var radius = 0f
        private set

    /** A ring of paper around the knob. */
    var rim = 0f
        private set

    /** The value is drawn so much larger than its ink. */
    var writing = 1f
        private set

    /** Its baseline lies so far above the line. */
    var rise = 0f
        private set

    /** The paper it stands on goes so far beyond it to the sides, and up and down. */
    var padX = 0f
        private set
    var padY = 0f
        private set

    fun set(slider: SliderInk, scale: Float, grown: Float) {
        val inkRadius = KnobSpot.RADIUS * slider.stretchX.toFloat() * scale
        val inkHeight = HEIGHT_PT * slider.stretchY.toFloat() * scale
        val inkRise = SliderStrokes.NAME_PT * slider.stretchY.toFloat() * scale
        radius = max(0f, lerp(inkRadius, max(RADIUS_DP * density, inkRadius * LARGER), grown))
        rim = max(0f, RIM_DP * density * grown)
        writing = lerp(1f, max(HEIGHT_DP * density, inkHeight * LARGER) / inkHeight, grown)
        rise = lerp(inkRise, max(inkRise, RISE_DP * density), grown)
        padX = max(0f, PAD_X_DP * density * grown)
        padY = max(0f, PAD_Y_DP * density * grown)
    }

    private fun lerp(a: Float, b: Float, t: Float) = a + (b - a) * t

    companion object {
        const val RADIUS_DP = 14f
        const val RIM_DP = 2f

        /** The digits of the value, and how high they are in ink. */
        const val HEIGHT_DP = 14f
        const val HEIGHT_PT = 8.15f
        const val RISE_DP = 18f
        const val PAD_X_DP = 5f
        const val PAD_Y_DP = 3f

        /** Where the ink is larger than that already it still grows by this. */
        const val LARGER = 1.1f
    }
}

/**
 * The knob of one slider and its value while a finger has them, and for a moment afterwards: large,
 * above the ink, with the numbers they would touch gone. Belongs to the overlay; main thread.
 *
 * @param slider where it lies before anything is pulled
 * @param inkName see [KnobLook.inkName]
 * @param hasKnob false when the knob is rubbed out: only the value grows
 * @param before the same knob as it was held a moment ago: it goes on from there
 * @param glides false where animations are switched off
 */
internal class KnobLook(
    val slider: SliderInk,
    inkName: RectF?,
    private val hasKnob: Boolean,
    private val isExact: Boolean,
    private val density: Float,
    before: KnobLook? = null,
    private val glides: () -> Boolean,
) {
    /** Where name and value are ink, on the page (pt); null when they are rubbed out. */
    var inkName: RectF? = inkName
        private set

    private val size = KnobSize(density)
    private val grown: HeldLook = before?.grown ?: HeldLook()
    private val presence: Fade = before?.presence ?: Fade(1f)

    /** The knob is drawn so many ticks beside its place, and runs there. */
    private val beside = CanvasSprings.fastSpatial()

    /** Where it stands, in ticks from the place its 0 mark had before the pull. */
    private var tick = 0f

    /** Where it is ink as long as the pages show that; NaN when it is not, or not any more. */
    private var inkTick = Float.NaN

    /** Where it is going to stand, on the page (pt). */
    val knobPt: Float get() = slider.tickX(tick)

    private var name: NamePicture? = null
    private var sliders: SliderPicture? = null
    private val numbers = ArrayList<Number>()

    /** Around the largest value there was, from the left end of its baseline (pt). */
    private val widest = RectF()

    private class Number(var picture: NumberPicture) {
        val fade = Fade(1f)
    }

    private val inkPainter = InkPainter()
    private val linePainter = InkPainter()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val round = Path()
    private val paper = RectF()
    private val rect = RectF()
    private var knobX = 0f
    private var knobY = 0f

    /** A finger has it, or has let go a moment ago. */
    var isLarge: Boolean
        get() = grown.held
        set(value) {
            grown.held = value
            if (value) presence.to(1f, glides())
        }

    /** It becomes ink again, or has: the ink of its knob and value shows through. */
    val isFading: Boolean get() = presence.target == 0f

    /** Nothing of it is seen any more. */
    val isGone: Boolean get() = !grown.held && grown.value <= 0f || presence.target == 0f && presence.isUnseen

    /** It becomes ink again where it stands. */
    fun fade() = presence.to(0f, glides(), fast = true)

    /** The value and the numbers are those of [picture] from now on. */
    fun show(name: NamePicture, sliders: SliderPicture?) {
        this.name = name
        rect.set(name.ink.bounds)
        rect.offset(-name.left, -name.baseline)
        widest.union(rect)
        widest.left = min(widest.left, 0f)
        if (sliders != null) {
            this.sliders = sliders
            numbers.removeAll { n -> sliders.numbers.none { it.place == n.picture.place } }
            for (n in sliders.numbers) numbers.firstOrNull { it.picture.place == n.place }?.let { it.picture = n } ?: numbers.add(Number(n))
        }
    }

    /**
     * The knob stands at [tick]. As far as the finger has gone since the last time, [byHand] ticks, it is there
     * at once; where it goes further than that, to a tenth or a whole number, it runs.
     */
    fun moveTo(tick: Float, byHand: Float) {
        val way = tick - this.tick
        this.tick = tick
        if (abs(way) <= abs(byHand) + NO_JUMP) return
        val jump = if (way * byHand > 0f) way - byHand else way
        if (glides()) beside.value -= jump else beside.snapTo(0f)
    }

    /** It is ink at [tick], and stands there without a way. */
    fun put(tick: Float) {
        this.tick = tick
        if (hasKnob) inkTick = tick
        beside.snapTo(0f)
    }

    /** The value that is shown becomes ink: it may lie on the page already, or the one from before still. */
    fun becomesInk() {
        val old = inkName ?: return
        inkName = RectF(old).apply { name?.let { union(it.ink.bounds) } }
    }

    /** Goes on by [dt] seconds; true while something of it moves. [scale]: px per pt of the page. */
    fun step(dt: Float, scale: Float): Boolean {
        var moves = grown.step(dt)
        if (presence.step(dt)) moves = true
        if ((beside.value != 0f || beside.velocity != 0f) && beside.step(dt, REST_TICKS, REST_TICKS * 10)) moves = true
        place(scale)
        val gives = grown.held && presence.target > 0f
        for (i in numbers.indices) {
            val n = numbers[i]
            n.fade.to(if (gives && isNear(n.picture.area, scale)) 0f else 1f, glides(), fast = true)
            if (n.fade.step(dt)) moves = true
        }
        return moves
    }

    /** How much of the number at [place] is there ([NumberPicture.place]). */
    fun presenceOf(place: Int): Float {
        for (i in numbers.indices) if (numbers[i].picture.place == place) return lerp(1f, numbers[i].fade.value, presence.value)
        return 1f
    }

    private fun lerp(a: Float, b: Float, t: Float) = a + (b - a) * t

    private fun place(scale: Float) {
        size.set(slider, scale, grown.value)
        knobX = slider.tickX(tick + beside.value) * scale
        knobY = slider.y.toFloat() * scale
        val n = name ?: return paper.setEmpty()
        val k = scale * size.writing
        paper.set(widest.left * k - size.padX, widest.top * k - size.padY, widest.right * k + size.padX, widest.bottom * k + size.padY)
        paper.offset(n.left * scale, knobY - size.rise)
    }

    /** Whether knob or value come nearer to [area] (pt) than one can tell them apart. */
    fun isNear(area: RectF, scale: Float): Boolean {
        val near = NEAR_DP * density
        rect.set(area.left * scale, area.top * scale, area.right * scale, area.bottom * scale)
        if (hasKnob) {
            val dx = max(0f, max(rect.left - knobX, knobX - rect.right))
            val dy = max(0f, max(rect.top - knobY, knobY - rect.bottom))
            if (hypot(dx, dy) < size.radius + near) return true
        }
        rect.inset(-near, -near)
        return RectF.intersects(rect, paper)
    }

    /**
     * Draws on [canvas], in px, with the page at ([left], [top]).
     *
     * @param x and
     * @param y where on the page (pt) its pictures are counted from
     * @param overInk the pages still show the ink of knob, name and numbers below it: paper covers them there
     */
    fun draw(canvas: Canvas, ground: InkGround, scale: Float, left: Float, top: Float, overInk: Boolean, x: Float = 0f, y: Float = 0f) {
        val n = name ?: return
        val there = presence.value
        if (there <= 0f) return
        place(scale)
        canvas.save()
        canvas.translate(left, top)
        if (there < 1f) {
            rect.set(paper)
            rect.union(knobX - size.radius - size.rim, knobY - size.radius - size.rim, knobX + size.radius + size.rim, knobY + size.radius + size.rim)
            if (overInk) {
                inkName?.let { rect.union(it.left * scale, it.top * scale, it.right * scale, it.bottom * scale) }
                for (i in numbers.indices) numbers[i].picture.area.let { rect.union(it.left * scale, it.top * scale, it.right * scale, it.bottom * scale) }
            }
            rect.inset(-density, -density)
            canvas.saveLayerAlpha(rect, (there * 255).roundToInt())
        }
        if (!overInk) inkTick = Float.NaN
        if (overInk) {
            coverKnob(canvas, scale, ground, x, y)
            for (i in numbers.indices) cover(canvas, numbers[i].picture.area, scale, ground, 1f - numbers[i].fade.value)
            inkName?.let { cover(canvas, it, scale, ground, 1f) }
        }
        inkPainter.tone(n.ink, ground, isExact, x, y)
        // where it was rubbed out there is nothing it could grow from
        val written = if (inkName == null) grown.value.coerceIn(0f, 1f) else 1f
        paint.color = PageGuide.faded(ground.paper, written)
        canvas.drawRect(paper, paint)
        // above the paper of the value, which reaches down to it behind a comma
        if (hasKnob) {
            paint.color = ground.paper
            canvas.drawCircle(knobX, knobY, size.radius + size.rim, paint)
            paint.color = inkPainter.argb or OPAQUE
            canvas.drawCircle(knobX, knobY, size.radius, paint)
        }
        val k = scale * size.writing
        canvas.translate(n.left * scale, knobY - size.rise)
        canvas.scale(k, k)
        canvas.translate(-n.left, -n.baseline)
        inkPainter.draw(canvas, n.ink, ground, isExact, written, x, y)
        if (there < 1f) canvas.restore()
        canvas.restore()
    }

    /** Beside the knob that is held its ink is not to be seen: there is only the line. */
    private fun coverKnob(canvas: Canvas, scale: Float, ground: InkGround, x: Float, y: Float) {
        val line = sliders?.fixed ?: return
        if (inkTick.isNaN()) return
        val inkX = slider.tickX(inkTick) * scale
        val wide = KnobSpot.RADIUS * slider.stretchX.toFloat() * scale + density
        val high = KnobSpot.RADIUS * slider.stretchY.toFloat() * scale + density
        if (abs(knobX - inkX) + max(wide, high) <= size.radius + size.rim) return
        round.rewind()
        round.addOval(inkX - wide, knobY - high, inkX + wide, knobY + high, Path.Direction.CW)
        canvas.save()
        canvas.clipPath(round)
        canvas.drawColor(ground.paper)
        canvas.scale(scale, scale)
        linePainter.draw(canvas, line, ground, isExact, 1f, x, y)
        canvas.restore()
    }

    /** Lays paper over [area] (pt). */
    private fun cover(canvas: Canvas, area: RectF, scale: Float, ground: InkGround, alpha: Float) {
        if (alpha <= 0f) return
        paint.color = PageGuide.faded(ground.paper, alpha)
        val edge = density
        canvas.drawRect(area.left * scale - edge, area.top * scale - edge, area.right * scale + edge, area.bottom * scale + edge, paint)
    }

    private companion object {
        const val OPAQUE = 0xFF shl 24

        /** Numbers give way to what comes nearer than this. */
        const val NEAR_DP = 4f

        /** Rounding, and no way to run. */
        const val NO_JUMP = 0.004f
        const val REST_TICKS = 0.002f
    }
}
