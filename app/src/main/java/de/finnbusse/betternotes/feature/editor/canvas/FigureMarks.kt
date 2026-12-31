package de.finnbusse.betternotes.feature.editor.canvas

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import de.finnbusse.betternotes.core.model.TextFont
import de.finnbusse.betternotes.feature.editor.chrome.PILL_FROM_HANDLE_DP
import de.finnbusse.betternotes.feature.editor.chrome.measureNumber
import de.finnbusse.betternotes.feature.editor.render.TextFonts
import java.text.DecimalFormatSymbols
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * What a figure says about itself while it is in the hand: its measures, written on the paper as into a drawing in a maths
 * book, and in the accent colour what it has caught. A line and a single arc have one measure each; that is said by the pill beside
 * the hand. When the hand lets go all of it can be read for a moment more, then it is gone. It is never ink.
 *
 * There is one per canvas. Whoever has a figure in the hand calls [show] whenever that changes, and [letGo] at the end; the
 * marks are drawn with what follows the pen ([CanvasInput.drawInk]). What has been caught anew is felt as well. While nothing is held there is nothing to draw and nothing to
 * compute, and while something is, no frame makes anything new. Main thread.
 */
internal class FigureMarks(private val c: CanvasEditorController) {
    private val dp = c.density
    private val measures = FigureMeasures()
    private val layout = MeasureLayout(dp)

    /** What is shown now; read into it by [show]. */
    private val figure = FigureRead()
    private var slot: PageSlot? = null
    private var held = NOTHING

    /** The measures stand on the figure. */
    private var measured = false

    /** The one measure of a line stands in the pill, here. */
    private val place = PlaceOutside(PILL_FROM_HANDLE_DP * c.density)
    private var alone = false
    private var said = 0
    private var degrees = 0

    /** Where the hand is, px; NaN once it is gone. */
    private var handX = Float.NaN
    private var handY = Float.NaN
    private var isPen = false
    private var leans = 0

    /** The view of the page the numbers have been laid out for. */
    private var scale = 0f
    private var originX = 0f
    private var originY = 0f
    private var isLaidOut = false

    private enum class Phase { AWAY, HELD, STAYS, GOES }

    private var phase = Phase.AWAY

    /** Since when it is in this [phase], uptime ms, and how long it stays when the hand has let go. */
    private var since = 0L
    private var stays = STAYS_MS
    private var now = 0L
    private var moves = true

    /** When it was last felt that something has been caught, uptime ms. */
    private var ticked = 0L

    // ---- what a number says, and how it comes and moves
    private val texts = CharArray(LONGEST * 2 * FigureMeasures.MOST_NODES)
    private val lengths = IntArray(2 * FigureMeasures.MOST_NODES)
    private val units = IntArray(2 * FigureMeasures.MOST_NODES)
    private val widths = FloatArray(2 * FigureMeasures.MOST_NODES)

    /** One number on the paper. */
    private class Seen {
        /** How much of it is there, and where that goes. */
        val alpha = CanvasSprings.fastEffects()

        /** The rest of the way from its last place, px. */
        val slide = CanvasSprings.defaultEffects()
        var slideX = 0f
        var slideY = 0f
        var x = 0f
        var y = 0f
        var place = MeasureLayout.NONE

        /** Strong while the hand changes it. */
        val strength = CanvasSprings.fastEffects()
    }

    private val seen = Array(2 * FigureMeasures.MOST_NODES) { Seen() }
    private var separator = ','
    private var dotted = false

    // made for the first figure, when the typefaces are there
    private val type by lazy { Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG or Paint.LINEAR_TEXT_FLAG).apply {
        typeface = TextFonts.typeface(TextFont.SANS)
        fontVariationSettings = "'wght' 500, 'opsz' 14, 'ROND' 100, 'slnt' 0"
        fontFeatureSettings = "tnum"
        textSize = TYPE_DP * dp
    } }
    private val halo by lazy { Paint(type).apply {
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
        strokeWidth = HALO * TYPE_DP * dp
    } }
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val box = RectF()
    private val dots = Path()
    private val area = RectF()

    /** Something is shown. */
    val isSeen: Boolean get() = phase != Phase.AWAY

    /** Its measures can be read: in the hand, or just let go. Snapshot state. */
    val isSaid: Boolean get() = isWritten || c.pill.isSeenAt(place)
    private var isWritten by mutableStateOf(false)

    /** The numbers that stand on the figure now, as they are written there. */
    fun numbers(): List<String> {
        place()
        return if (!measured) emptyList() else (0 until measures.count).filter { layout[it].isShown }.map { String(texts, it * LONGEST, lengths[it]) }
    }

    /**
     * The figure in the hand is [state] now, on [ps]. [handle] is what of it the hand has: a handle, [ALL] when it changes
     * all of it, or [BODY] when it only moves it: then nothing is measured. The hand is at ([sx], [sy]) (px), and the pen
     * in it [leans] to the right (1) or to the left (-1); 0 when nobody knows.
     */
    fun show(ps: PageSlot, state: FigureRead, handle: Int, sx: Float, sy: Float, pen: Boolean, leans: Int = 0) {
        val isNew = phase != Phase.HELD || slot !== ps || held != handle
        if (!isNew && state.caught != figure.caught && state.caught > 0) tick()
        slot = ps
        held = handle
        handX = sx
        handY = sy
        isPen = pen
        this.leans = leans
        figure.set(state)
        if (isNew) begin()
        if (handle != BODY) measures.read(figure, handle)
        val single = handle != BODY && measures.isSingle
        measured = handle != BODY && !single
        if (measured) write()
        if (single) say(ps, isNew || !alone) else if (alone) c.pill.hide()
        alone = single
        isWritten = measured
        isLaidOut = false
        changed()
    }

    /** Something has been caught. */
    private fun tick() {
        val time = SystemClock.uptimeMillis()
        if (time - ticked < TICKS_APART_MS) return
        ticked = time
        c.feel(Tick.SOFT)
    }

    private fun begin() {
        val symbols = DecimalFormatSymbols.getInstance(Locale.getDefault())
        separator = symbols.decimalSeparator
        dotted = Locale.getDefault().language in DOTTED
        moves = c.motionAllowed()
        measures.begin()
        layout.forget()
        for (s in seen) {
            s.alpha.snapTo(0f)
            s.slide.snapTo(0f)
            s.strength.snapTo(0f)
            s.place = MeasureLayout.NONE
        }
        phase = Phase.HELD
        since = SystemClock.uptimeMillis()
        now = since
    }

    /** The hand has let go. What is said can be read for a moment, also what had no room beside the hand; what was caught fades. */
    fun letGo() {
        if (phase != Phase.HELD) return
        phase = Phase.STAYS
        since = SystemClock.uptimeMillis()
        now = since
        handX = Float.NaN
        handY = Float.NaN
        layout.loosen()
        isLaidOut = false
        place()
        stays = STAYS_MS
        if (measured) for (i in 0 until measures.count) if (layout[i].isShown) stays += READ_MS
        if (alone) c.pill.letGo()
        alone = false
        changed()
    }

    /** The hand does something else: whoever has let go of a figure has read enough of it. */
    fun leave() {
        if (phase != Phase.STAYS) return
        stays = 0L
        isWritten = false
        turnComes()
    }

    /** Nothing is shown any more. */
    fun hide() {
        if (phase == Phase.AWAY) return
        if (alone) c.pill.hide()
        alone = false
        measured = false
        isWritten = false
        phase = Phase.AWAY
        slot = null
        c.host?.ink?.onInkChanged()
        turnComes()
    }

    /** What is selected has its turning handle from now on; without a selection the layer it lies in stays as it is. */
    private fun turnComes() {
        if (c.selectionState.slot != null) c.host?.invalidateOverlay()
    }

    /** The pill says the length of a line and how steep it is, or the radius of an arc and how far it is open. */
    private fun say(ps: PageSlot, begins: Boolean) {
        val f = figure
        val m = measures[0]
        val i = if (held in 0 until f.count) held else f.count - 1
        val other = if (i == 0) 1 else i - 1
        place.x = c.toScreenX(ps, f.x[i])
        place.y = c.toScreenY(ps, f.y[i])
        place.turnTo(atan2(f.x[i] - f.x[other], f.y[other] - f.y[i]), begins)
        val isArc = m.kind == MeasureKind.RADIUS
        val angle = if (isArc) Arc.opening(f.x[m.a], f.y[m.a], f.x[m.at], f.y[m.at], f.x[m.b], f.y[m.b])
        else atan2(abs(f.y[1] - f.y[0]), abs(f.x[1] - f.x[0])) * DEGREES
        val rounded = angle.roundToInt()
        if (!begins && m.value == said && rounded == degrees && c.pill.isShown) return
        said = m.value
        degrees = rounded
        val number = "${measureNumber(m.value / 100.0, decimals = 2, always = 1)} cm"
        if (isArc) c.pill.show("r $number · $rounded°", place, widest = WIDEST_ARC) else c.pill.show("$number · $rounded°", place, widest = WIDEST_LINE)
    }

    private fun changed() {
        c.host?.ink?.onInkChanged()
        if (isRunning) c.requestFrame()
    }

    // ------------------------------------------------------------------ time

    private var springs = false

    /** Something of it changes with time. */
    val isRunning: Boolean get() = phase == Phase.STAYS || phase == Phase.GOES || phase == Phase.HELD && springs

    /** The next frame shows it as it is at [time] (uptime ms). */
    fun animate(time: Long) {
        if (phase == Phase.AWAY) return
        val dt = ((time - now) / 1000f).coerceIn(0f, 0.05f)
        now = max(now, time)
        springs = step(dt)
        when (phase) {
            Phase.STAYS -> if (now - since >= stays) {
                if (moves) {
                    phase = Phase.GOES
                    since = now
                } else {
                    return hide()
                }
            }
            Phase.GOES -> if (now - since >= GOES_MS) return hide()
            else -> Unit
        }
        c.host?.ink?.onInkChanged()
    }

    private fun step(dt: Float): Boolean {
        var again = false
        if (measured) for (i in 0 until measures.count) {
            val s = seen[i]
            if (s.alpha.step(dt, REST, REST_SPEED)) again = true
            if (s.slide.step(dt, REST, REST_SPEED)) again = true
            if (s.strength.step(dt, REST, REST_SPEED)) again = true
        }
        return again
    }

    private fun fading(): Float = if (phase == Phase.GOES) 1f - ((now - since) / GOES_MS.toFloat()).coerceIn(0f, 1f) else 1f

    /** What has been caught is there with the hand, and leaves with it. */
    private fun hinting(): Float = when (phase) {
        Phase.HELD -> 1f
        Phase.STAYS -> if (moves) 1f - ((now - since) / HINT_GOES_MS.toFloat()).coerceIn(0f, 1f) else 0f
        else -> 0f
    }

    // ------------------------------------------------------------------ words

    private fun write() {
        for (i in 0 until measures.count) {
            val m = measures[i]
            val from = i * LONGEST
            var at = from
            when (m.kind) {
                MeasureKind.RADIUS -> {
                    texts[at++] = 'r'
                    texts[at++] = ' '
                }
                MeasureKind.AXIS_A, MeasureKind.AXIS_B -> {
                    texts[at++] = if (m.kind == MeasureKind.AXIS_A) 'a' else 'b'
                    texts[at++] = ' '
                }
                else -> Unit
            }
            if (m.kind == MeasureKind.ANGLE) {
                at = digits(m.value, at)
                texts[at++] = '°'
                units[i] = at - from
            } else {
                at = digits(m.value / 100, at)
                texts[at++] = separator
                texts[at++] = '0' + m.value / 10 % 10
                if (m.value % 10 != 0) texts[at++] = '0' + m.value % 10
                units[i] = at - from
                texts[at++] = ' '
                texts[at++] = 'c'
                texts[at++] = 'm'
            }
            lengths[i] = at - from
            widths[i] = type.measureText(texts, from, lengths[i])
        }
    }

    private fun digits(value: Int, from: Int): Int {
        var size = 1
        var rest = value / 10
        while (rest > 0) {
            size++
            rest /= 10
        }
        rest = value
        for (k in size - 1 downTo 0) {
            texts[from + k] = '0' + rest % 10
            rest /= 10
        }
        return from + size
    }

    // ------------------------------------------------------------------ places

    /** Brings the numbers to where they stand on the page as it is seen now. */
    private fun place() {
        val ps = slot ?: return
        val s = c.viewport.scale
        val x = c.toScreenX(ps, 0f)
        val y = c.toScreenY(ps, 0f)
        if (isLaidOut && s == scale && x == originX && y == originY) return
        scale = s
        originX = x
        originY = y
        val isFirst = !isLaidOut
        isLaidOut = true
        layout.figure(figure, s, x, y)
        if (!measured) return
        c.clearOfChrome(layout)
        if (!handX.isNaN()) layout.hand(handX, handY, isPen, leans)
        layout.lay(figure, measures, widths, HIGH * type.textSize, if (held in 0 until figure.count) held else -1)
        for (i in 0 until measures.count) settle(seen[i], layout[i], measures[i], isFirst)
        if (moves && springs) c.requestFrame()
    }

    private fun settle(s: Seen, l: MeasureLayout.Label, m: Measure, animated: Boolean) {
        val isThere = l.isShown || m.isRight && l.arc > 0f
        if (l.isShown) {
            if (s.place != l.place && s.place != MeasureLayout.NONE && moves && animated && s.alpha.value > 0f) {
                // from where it is seen now
                s.slideX = s.x + s.slideX * s.slide.value - l.x
                s.slideY = s.y + s.slideY * s.slide.value - l.y
                s.slide.snapTo(1f)
                s.slide.target = 0f
                springs = true
            }
            s.x = l.x
            s.y = l.y
        }
        s.place = l.place
        go(s.alpha, if (isThere) 1f else 0f)
        go(s.strength, if (m.changes) 1f else 0f)
    }

    private fun go(spring: SpringAxis, to: Float) {
        if (spring.target == to && (spring.value == to || moves)) return
        if (moves) {
            spring.target = to
            springs = true
        } else {
            spring.snapTo(to)
        }
    }

    // ------------------------------------------------------------------ painting

    /** Adds to [out] where [draw] paints, px. */
    fun cover(out: RectF) {
        val ps = slot ?: return
        if (phase == Phase.AWAY) return
        place()
        area.setEmpty()
        if (measured) for (i in 0 until measures.count) {
            val l = layout[i]
            val s = seen[i]
            if (s.alpha.value <= 0f && s.alpha.target <= 0f) continue
            // a right angle has a mark and no number, and so no place for one
            if (!measures[i].isRight) {
                val x = s.x + s.slideX * s.slide.value
                val y = s.y + s.slideY * s.slide.value
                unite(x - l.halfWidth, y - l.halfHeight, x + l.halfWidth, y + l.halfHeight)
            }
            if (l.arc > 0f) measures[i].at.let { unite(layout.x[it] - l.arc, layout.y[it] - l.arc, layout.x[it] + l.arc, layout.y[it] + l.arc) }
            if (isSpoke(measures[i])) unite(min(layout.centreX, l.endX), min(layout.centreY, l.endY), max(layout.centreX, l.endX), max(layout.centreY, l.endY))
        }
        if (hinting() > 0f) for (i in 0 until figure.hintCount) {
            val r = (LARGEST_RING_DP + LINE_DP) * dp
            val x0 = c.toScreenX(ps, figure.hints[4 * i])
            val y0 = c.toScreenY(ps, figure.hints[4 * i + 1])
            val x1 = c.toScreenX(ps, figure.hints[4 * i + 2])
            val y1 = c.toScreenY(ps, figure.hints[4 * i + 3])
            // a line that is continued may go far beyond what is seen
            unite(
                min(x0, x1).coerceAtLeast(0f) - r, min(y0, y1).coerceAtLeast(0f) - r,
                max(x0, x1).coerceAtMost(c.viewport.width.toFloat()) + r, max(y0, y1).coerceAtMost(c.viewport.height.toFloat()) + r,
            )
        }
        if (area.isEmpty) return
        area.inset(-dp, -dp)
        out.union(area)
    }

    /** A line that is level or upright has no area of its own, and [RectF] would leave it out. */
    private fun unite(l: Float, t: Float, r: Float, b: Float) {
        if (r >= l && b >= t) area.union(l - dp, t - dp, r + dp, b + dp)
    }

    private fun isSpoke(m: Measure) = figure.isRound && m.kind != MeasureKind.LENGTH && m.kind != MeasureKind.ANGLE

    fun draw(canvas: Canvas) {
        val ps = slot ?: return
        if (phase == Phase.AWAY) return
        place()
        val paper = ps.ground.overall
        drawHints(canvas, ps, c.colors.inkOn(paper))
        if (!measured) return
        val alpha = fading()
        val ink = PageGuide.color(paper)
        for (i in 0 until measures.count) drawHelp(canvas, i, ink, paper, alpha)
        for (i in 0 until measures.count) drawNumber(canvas, i, ink, paper, alpha)
    }

    /** The arc in a corner, the mark of a right angle, or the line a radius is measured on. */
    private fun drawHelp(canvas: Canvas, i: Int, ink: Int, paper: Int, alpha: Float) {
        val m = measures[i]
        val l = layout[i]
        val s = seen[i]
        val a = alpha * s.alpha.value.coerceIn(0f, 1f) * strength(s, HELP_QUIET, HELP_STRONG)
        if (a <= 0f) return
        line.strokeWidth = LINE_DP * dp
        line.color = PageGuide.faded(ink, a)
        if (isSpoke(m) && l.isShown) {
            // where the number glides to another one, that comes with it
            line.color = PageGuide.faded(ink, a * (1f - s.slide.value.coerceIn(0f, 1f)))
            canvas.drawLine(layout.centreX, layout.centreY, l.endX, l.endY, line)
            fill.color = PageGuide.faded(ink, min(1f, a * 1.5f))
            canvas.drawCircle(layout.centreX, layout.centreY, CENTRE_DP * dp, fill)
        }
        if (m.kind != MeasureKind.ANGLE || l.arc <= 0f) return
        val x = layout.x[m.at]
        val y = layout.y[m.at]
        val from = atan2(layout.y[m.a] - y, layout.x[m.a] - x)
        val to = atan2(layout.y[m.b] - y, layout.x[m.b] - x)
        // the way around that is as long as the angle says
        val turn = 2 * PI.toFloat()
        val ahead = (to - from).mod(turn)
        val sweep = if (abs(ahead - m.exact * PI.toFloat() / 180f) <= abs(turn - ahead - m.exact * PI.toFloat() / 180f)) ahead else ahead - turn
        if (m.isRight && !dotted) {
            val r = l.arc * SQUARE
            val ax = x + r * cos(from)
            val ay = y + r * sin(from)
            val bx = x + r * cos(to)
            val by = y + r * sin(to)
            canvas.drawLine(ax, ay, ax + bx - x, ay + by - y, line)
            canvas.drawLine(bx, by, ax + bx - x, ay + by - y, line)
            return
        }
        box.set(x - l.arc, y - l.arc, x + l.arc, y + l.arc)
        canvas.drawArc(box, from * DEGREES, sweep * DEGREES, false, line)
        if (m.isRight) {
            val middle = from + sweep / 2
            fill.color = line.color
            canvas.drawCircle(x + DOT_AT * l.arc * cos(middle), y + DOT_AT * l.arc * sin(middle), DOT_DP * dp, fill)
        }
    }

    private fun drawNumber(canvas: Canvas, i: Int, ink: Int, paper: Int, alpha: Float) {
        val s = seen[i]
        // the mark of a right angle says it all
        if (measures[i].isRight || s.place == MeasureLayout.NONE && s.alpha.value <= 0f) return
        val there = alpha * s.alpha.value.coerceIn(0f, 1f)
        if (there <= 0f) return
        val from = i * LONGEST
        val x = s.x + s.slideX * s.slide.value - widths[i] / 2
        val y = s.y + s.slideY * s.slide.value + BASELINE * type.textSize
        halo.color = PageGuide.faded(paper or OPAQUE, there * HALO_ALPHA)
        canvas.drawText(texts, from, lengths[i], x, y, halo)
        val tone = there * strength(s, NUMBER_QUIET, NUMBER_STRONG)
        type.color = PageGuide.faded(ink, tone)
        canvas.drawText(texts, from, units[i], x, y, type)
        if (units[i] == lengths[i]) return
        val number = type.measureText(texts, from, units[i])
        type.color = PageGuide.faded(ink, tone * UNIT)
        canvas.drawText(texts, from + units[i], lengths[i] - units[i], x + number, y, type)
    }

    private fun strength(s: Seen, quiet: Float, strong: Float) = quiet + (strong - quiet) * s.strength.value.coerceIn(0f, 1f)

    private fun drawHints(canvas: Canvas, ps: PageSlot, accent: Int) {
        val a = hinting()
        if (a <= 0f) return
        canvas.save()
        leaveOutDots(canvas)
        for (i in 0 until figure.hintCount) {
            val x0 = c.toScreenX(ps, figure.hints[4 * i])
            val y0 = c.toScreenY(ps, figure.hints[4 * i + 1])
            val x1 = c.toScreenX(ps, figure.hints[4 * i + 2])
            val y1 = c.toScreenY(ps, figure.hints[4 * i + 3])
            if (figure.hints[4 * i] == figure.hints[4 * i + 2] && figure.hints[4 * i + 1] == figure.hints[4 * i + 3]) {
                line.strokeWidth = LINE_DP * dp
                line.color = PageGuide.faded(accent, a)
                canvas.drawCircle(x0, y0, ring(x0, y0), line)
            } else {
                line.strokeWidth = LINE_DP * dp
                line.color = PageGuide.faded(accent, a * HAIR_ALPHA)
                canvas.drawLine(x0, y0, x1, y1, line)
            }
        }
        canvas.restore()
    }

    /** What is caught lies below the dots of the handles, whoever paints them. */
    private fun leaveOutDots(canvas: Canvas) {
        val corners = c.selectionState.corners
        if (!corners.isOn || corners.count != figure.count) return
        dots.rewind()
        for (i in 0 until min(figure.count, FigureMeasures.MOST_NODES)) {
            dots.addCircle(layout.x[i], layout.y[i], (PageHandle.radius(PageHandle.REST_DP, corners.held(i)) + PageHandle.RING_DP / 2) * dp, Path.Direction.CW)
        }
        canvas.clipOutPath(dots)
    }

    /** How large the ring at the point ([x], [y]) (px) is: around the dot of a handle that lies there. */
    private fun ring(x: Float, y: Float): Float {
        if (c.selectionState.corners.isOn) for (i in 0 until min(figure.count, FigureMeasures.MOST_NODES)) {
            if (abs(layout.x[i] - x) < dp && abs(layout.y[i] - y) < dp) return LARGEST_RING_DP * dp
        }
        return RING_DP * dp
    }

    companion object {
        /** The hand changes the whole figure. */
        const val ALL = -1

        /** The hand moves it as it is. */
        const val BODY = -2
        private const val NOTHING = -3

        /** So long it can be read when the hand has let go, as what the pill says, and so much longer for every number on the paper. */
        const val STAYS_MS = 900L
        private const val READ_MS = 200L
        private const val GOES_MS = 180L
        private const val TICKS_APART_MS = 80L
        private const val HINT_GOES_MS = 140L

        /** The longest number: "r 1234,55 cm". */
        private const val LONGEST = 16

        private const val TYPE_DP = 13f

        /** Height of the box of a number, and its baseline below the middle of that, in sizes of the type. */
        private const val HIGH = 1.1f
        private const val BASELINE = 0.355f
        private const val HALO = 0.32f
        private const val HALO_ALPHA = 0.88f

        // how strong things are that the hand does not change, and those that it does
        private const val NUMBER_QUIET = 0.62f
        private const val NUMBER_STRONG = 1f
        private const val HELP_QUIET = 0.32f
        private const val HELP_STRONG = 0.55f
        private const val UNIT = 0.62f

        /** Every line that is no ink: arcs, the line a radius is measured on, rings and hairlines. */
        private const val LINE_DP = 1f
        private const val CENTRE_DP = 2f
        private const val DOT_DP = 1.6f
        private const val DOT_AT = 0.6f
        private const val SQUARE = 0.72f

        private const val RING_DP = 5f

        /** The ring around the dot of a handle, also when that is in the hand. */
        private val LARGEST_RING_DP = PageHandle.radius(PageHandle.REST_DP, 1f) + 3.5f
        private const val HAIR_ALPHA = 0.75f

        private const val REST = 0.004f
        private const val REST_SPEED = 0.05f
        private const val DEGREES = 180f / PI.toFloat()
        private const val OPAQUE = 0xFF000000.toInt()

        /** The pill has room for these from the beginning, so that a number that grows does not move the others. */
        private const val WIDEST_LINE = "00,0 cm · 00°"
        private const val WIDEST_ARC = "r 00,0 cm · 000°"

        /** Where a right angle is marked by an arc with a dot in it; elsewhere it is a small square. */
        private val DOTTED = setOf("de")
    }
}
