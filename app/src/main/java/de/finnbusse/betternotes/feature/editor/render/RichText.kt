package de.finnbusse.betternotes.feature.editor.render

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.text.Layout
import android.text.SpanWatcher
import android.text.Spannable
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.StaticLayout
import android.text.TextPaint
import android.text.style.AlignmentSpan
import android.text.style.BackgroundColorSpan
import android.text.style.CharacterStyle
import android.text.style.ForegroundColorSpan
import android.text.style.LeadingMarginSpan
import android.text.style.LineHeightSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StrikethroughSpan
import android.text.style.StyleSpan
import android.text.style.UnderlineSpan
import android.text.style.UpdateAppearance
import de.finnbusse.betternotes.core.model.ParagraphFormat
import de.finnbusse.betternotes.core.model.TextFont
import de.finnbusse.betternotes.core.model.TextPayload
import de.finnbusse.betternotes.core.model.TextSpan
import kotlin.math.max

/**
 * Shows a text readable on its [paper] without changing what is stored: every run is drawn in
 * `InkContrast.shown(its colour, paper)`, where the colour is the text colour of the box or that
 * of a colour span, and a text marker under the run counts as its paper. The colour spans keep
 * the stored colours, so converting the text back to a payload yields the stored payload, and
 * another paper shows the text as it was. [paper] may change at any time (the next draw uses
 * it); [InkContrast.AS_STORED] switches it off.
 *
 * There are two ways to put it on a text:
 * - [attachRuns] for a text that is laid out once and drawn in every frame (`BoxPainter`). Plain
 *   runs get no span at all: they are drawn with the paint of the layout, which the painter sets
 *   to the shown text colour. Only runs with a colour of their own or a marker get a small span,
 *   so a frame does exactly the work it did without this class.
 * - [attach] for a text that is being edited (`TextEditor`): the span itself covers the whole
 *   text as its last character style, re-attaches itself whenever a colour or marker span is
 *   added (formatting while editing) and hands itself to the list markers, which are drawn with
 *   the paint of the layout.
 */
class InkContrastSpan(@JvmField var paper: Int = InkContrast.AS_STORED) : CharacterStyle(), UpdateAppearance, SpanWatcher {
    private var attaching = false

    /** The stored text colour of the box whose runs [attachRuns] covered. */
    private var base = 0

    /** The colour text of the stored colour [argb] is drawn with (no marker under it). */
    fun shown(argb: Int): Int = InkContrast.shown(argb, paper)

    override fun updateDrawState(tp: TextPaint) {
        val paper = paper
        if (paper == InkContrast.AS_STORED) return
        val shown = InkContrast.forPaper(tp.color, InkContrast.under(tp.bgColor, paper))
        if (shown != tp.color) tp.color = shown
    }

    /** Covers all of [text] as its last character style and takes care of its list markers. */
    fun attach(text: Spannable) {
        attaching = true
        text.removeSpan(this)
        text.setSpan(this, 0, text.length, Spanned.SPAN_INCLUSIVE_INCLUSIVE)
        attaching = false
        for (marker in text.getSpans(0, text.length, ListMarkerSpan::class.java)) marker.contrast = this
    }

    /**
     * Covers the runs of the finished [text] that have a colour span or a marker, each with a
     * span of its own placed after those. [base] is the stored text colour of the box; whoever
     * draws the text sets the paint of its layout to [shown] of it before every draw.
     */
    fun attachRuns(text: Spannable, base: Int) {
        this.base = base
        val n = text.length
        var i = 0
        while (i < n) {
            val end = minOf(text.nextSpanTransition(i, n, ForegroundColorSpan::class.java), text.nextSpanTransition(i, n, BackgroundColorSpan::class.java))
            val coloured = text.getSpans(i, end, ForegroundColorSpan::class.java).isNotEmpty()
            if (coloured || text.getSpans(i, end, BackgroundColorSpan::class.java).isNotEmpty()) {
                text.setSpan(Run(coloured), i, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            i = end
        }
    }

    /** One run of [attachRuns]: text with a colour of its own ([coloured]) and/or on a marker. */
    private inner class Run(private val coloured: Boolean) : CharacterStyle(), UpdateAppearance {
        override fun updateDrawState(tp: TextPaint) {
            val paper = paper
            if (paper == InkContrast.AS_STORED) return
            // tp.color is the stored colour of the colour span, or what the layout paint draws
            // plain text with: the text colour already shown for the paper, not for the marker.
            val stored = if (coloured) tp.color else (base and 0x00FFFFFF) or (tp.color and 0xFF000000.toInt())
            val shown = InkContrast.forPaper(stored, InkContrast.under(tp.bgColor, paper))
            if (shown != tp.color) tp.color = shown
        }
    }

    override fun onSpanAdded(text: Spannable, what: Any, start: Int, end: Int) {
        if (attaching || what === this) return
        if (what is ListMarkerSpan) what.contrast = this
        // only these change what this span reads (colour and marker); composing text does not
        if (what is ForegroundColorSpan || what is BackgroundColorSpan) attach(text)
    }

    override fun onSpanRemoved(text: Spannable, what: Any, start: Int, end: Int) = Unit

    override fun onSpanChanged(text: Spannable, what: Any, ostart: Int, oend: Int, nstart: Int, nend: Int) = Unit
}

/** Leading marker of a list paragraph: bullet, number or check box (drawn, not part of the text). */
class ListMarkerSpan(val kind: Int, var number: Int, val sizePt: Float) : LeadingMarginSpan {
    /** Set by the [InkContrastSpan] of a text being edited: the marker is drawn as readable as the text. */
    internal var contrast: InkContrastSpan? = null

    override fun getLeadingMargin(first: Boolean): Int = (sizePt * 1.7f).toInt().coerceAtLeast(1)

    override fun drawLeadingMargin(
        c: Canvas, p: Paint, x: Int, dir: Int, top: Int, baseline: Int, bottom: Int,
        text: CharSequence, start: Int, end: Int, first: Boolean, layout: Layout?,
    ) {
        val spanned = text as? Spanned ?: return
        if (spanned.getSpanStart(this) > start) return
        // only on the first line of the paragraph
        if (start > 0 && text[start - 1] != '\n') return
        // page text: a paragraph continued from the previous page has its marker there
        if (start == 0 && RichText.flowSpan(spanned)?.joined == true) return
        val oldStyle = p.style
        val oldWidth = p.strokeWidth
        val oldColor = p.color
        contrast?.let { p.color = it.shown(oldColor) }
        val margin = getLeadingMargin(true)
        val cx = x + dir * margin * 0.42f
        val fm = p.fontMetrics
        val mid = baseline + (fm.ascent + fm.descent) / 2f
        when (kind) {
            1 -> {
                p.style = Paint.Style.FILL
                c.drawCircle(cx, mid, sizePt * 0.16f, p)
            }
            2 -> {
                p.style = Paint.Style.FILL
                val label = "$number."
                val w = p.measureText(label)
                c.drawText(label, cx - w / 2f, baseline.toFloat(), p)
            }
            3, 4 -> {
                val half = sizePt * 0.34f
                p.style = Paint.Style.STROKE
                p.strokeWidth = sizePt * 0.08f
                val rect = RectF(cx - half, mid - half, cx + half, mid + half)
                c.drawRoundRect(rect, half * 0.35f, half * 0.35f, p)
                if (kind == 4) {
                    p.strokeWidth = sizePt * 0.1f
                    p.strokeCap = Paint.Cap.ROUND
                    c.drawLine(cx - half * 0.55f, mid, cx - half * 0.1f, mid + half * 0.45f, p)
                    c.drawLine(cx - half * 0.1f, mid + half * 0.45f, cx + half * 0.6f, mid - half * 0.5f, p)
                }
            }
        }
        p.style = oldStyle
        p.strokeWidth = oldWidth
        if (p.color != oldColor) p.color = oldColor
    }
}

/**
 * Fixed line pitch of page text (flow frames): every line is a whole multiple of [pitch] tall
 * with its baseline [descent] above the line's bottom, so text sits on the ruling of the paper.
 * Line positions are rounded from the pitch (layouts work in whole pt), never accumulated, so
 * line `k` always ends at `round(k * pitch)`. Also carries the list state continued from the
 * previous page ([carry], [joined]). Covers the whole text.
 */
class FlowLineSpan(val pitch: Float, val descent: Float, val carry: Int, val joined: Boolean) : LineHeightSpan.WithDensity {
    override fun chooseHeight(text: CharSequence, start: Int, end: Int, spanstartv: Int, lineHeight: Int, fm: Paint.FontMetricsInt) =
        chooseHeight(text, start, end, spanstartv, lineHeight, fm, null)

    /**
     * The incoming [fm] is not reliable across layouts (dynamic layouts pass metrics already
     * changed for earlier lines), so the natural height comes from the base [paint] and the
     * largest relative size on the line: the canvas and the editing overlay agree line by line.
     */
    override fun chooseHeight(text: CharSequence, start: Int, end: Int, spanstartv: Int, lineHeight: Int, fm: Paint.FontMetricsInt, paint: TextPaint?) {
        if (pitch <= 0f) return
        val top = lineHeight - spanstartv
        var factor = 1f
        if (text is Spanned) {
            for (span in text.getSpans(start, maxOf(start + 1, end), RelativeSizeSpan::class.java)) {
                if (text.getSpanEnd(span) > start && text.getSpanStart(span) < end) factor = max(factor, span.sizeChange)
            }
        }
        val baseHeight = paint?.let { -it.ascent() + it.descent() } ?: pitch * 0.75f
        val natural = baseHeight * factor
        val k = Math.round(top / pitch)
        val n = max(1, kotlin.math.ceil((natural - 1f) / pitch.toDouble()).toInt())
        val bottom = Math.round((k + n) * pitch)
        val h = max(1, bottom - top)
        val d = Math.round(descent).coerceIn(0, h)
        fm.descent = d
        fm.bottom = d
        fm.ascent = d - h
        fm.top = d - h
    }
}

/**
 * Conversion between [TextPayload] and Android spans, and text layout. Sizes are in pt: text is
 * laid out in page units and scaled by the canvas, with linear/sub-pixel text so the layout is
 * independent of zoom.
 */
object RichText {
    private const val CHAR_FLAGS = Spanned.SPAN_EXCLUSIVE_INCLUSIVE
    private const val PARA_FLAGS = Spanned.SPAN_INCLUSIVE_INCLUSIVE

    /** Line spacing multiplier of text boxes (page text uses [FlowLineSpan] instead). */
    const val LINE_SPACING = 1.22f

    /** Line spacing multiplier for [payload]. */
    fun lineSpacing(payload: TextPayload): Float = if (payload.flow != null) 1f else LINE_SPACING

    fun typeface(font: TextFont): Typeface = TextFonts.typeface(font)

    /** The flow span of page text, or null. */
    fun flowSpan(sp: Spanned): FlowLineSpan? = sp.getSpans(0, sp.length, FlowLineSpan::class.java).firstOrNull()

    fun paint(payload: TextPayload, target: TextPaint = TextPaint()): TextPaint = target.apply {
        flags = Paint.ANTI_ALIAS_FLAG or Paint.LINEAR_TEXT_FLAG or Paint.SUBPIXEL_TEXT_FLAG
        textSize = payload.fontSize
        color = payload.color
        typeface = typeface(payload.font)
    }

    /**
     * Builds a spannable for display and editing. Colours are the stored ones; with [contrast]
     * (for a text that is laid out and drawn, see [InkContrastSpan.attachRuns]) its coloured and
     * marked runs are *drawn* readable on the paper of that span.
     */
    fun toSpannable(payload: TextPayload, contrast: InkContrastSpan? = null): SpannableStringBuilder {
        val text = payload.text
        val sb = SpannableStringBuilder(text)
        val len = text.length
        for (s in payload.spans) {
            val start = s.start.coerceIn(0, len)
            val end = s.end.coerceIn(start, len)
            if (end <= start) continue
            applyChar(sb, s, start, end, payload.fontSize)
        }
        for (p in payload.paragraphs) {
            val start = p.start.coerceIn(0, len)
            val end = p.end.coerceIn(start, len)
            applyParagraph(sb, start, end, p.align, p.list, payload.fontSize)
        }
        payload.flow?.let { f ->
            sb.setSpan(FlowLineSpan(f.pitch, f.descent, f.listCarry, f.joined), 0, len, PARA_FLAGS)
        }
        renumber(sb)
        contrast?.attachRuns(sb, payload.color)
        return sb
    }

    private fun applyChar(sb: Spannable, s: TextSpan, start: Int, end: Int, base: Float) {
        if (s.bold) sb.setSpan(FontStyleSpan(Typeface.BOLD), start, end, CHAR_FLAGS)
        if (s.italic) sb.setSpan(FontStyleSpan(Typeface.ITALIC), start, end, CHAR_FLAGS)
        if (s.underline) sb.setSpan(UnderlineSpan(), start, end, CHAR_FLAGS)
        if (s.strike) sb.setSpan(StrikethroughSpan(), start, end, CHAR_FLAGS)
        s.color?.let { sb.setSpan(ForegroundColorSpan(it), start, end, CHAR_FLAGS) }
        s.size?.let { if (base > 0f) sb.setSpan(RelativeSizeSpan(it / base), start, end, CHAR_FLAGS) }
        s.highlight?.let { sb.setSpan(BackgroundColorSpan(it), start, end, CHAR_FLAGS) }
    }

    /** Sets alignment/list of all paragraphs intersecting `[start, end]` (replacing previous paragraph spans there). */
    fun applyParagraph(sb: Spannable, start: Int, end: Int, align: Int?, list: Int?, base: Float) {
        val text = sb.toString()
        var ps = paragraphStart(text, start)
        while (true) {
            val pe = paragraphEnd(text, ps)
            if (align != null) {
                sb.getSpans(ps, pe, AlignmentSpan::class.java).forEach {
                    if (covers(sb, it, ps, pe)) removeFromParagraph(sb, it, ps, pe) { AlignmentSpan.Standard(it.alignment) }
                }
                if (align != 0) sb.setSpan(AlignmentSpan.Standard(alignment(align)), ps, pe, PARA_FLAGS)
            }
            if (list != null) {
                sb.getSpans(ps, pe, ListMarkerSpan::class.java).forEach {
                    if (covers(sb, it, ps, pe)) removeFromParagraph(sb, it, ps, pe) { ListMarkerSpan(it.kind, it.number, it.sizePt) }
                }
                if (list != 0) sb.setSpan(ListMarkerSpan(list, 1, base), ps, pe, PARA_FLAGS)
            }
            if (pe >= end || pe >= text.length) break
            ps = pe + 1
        }
    }

    /**
     * Removes the paragraph span [span] from the paragraph [ps]..[pe] only: a span that also
     * covers neighbouring paragraphs (typing Enter extends it) keeps them, as [copy]s.
     */
    private fun <T : Any> removeFromParagraph(sb: Spannable, span: T, ps: Int, pe: Int, copy: () -> T) {
        val ss = sb.getSpanStart(span)
        val se = sb.getSpanEnd(span)
        sb.removeSpan(span)
        if (ss < ps - 1) sb.setSpan(copy(), ss, ps - 1, PARA_FLAGS)
        if (se > pe + 1) sb.setSpan(copy(), pe + 1, se, PARA_FLAGS)
    }

    private fun covers(sb: Spanned, span: Any, ps: Int, pe: Int): Boolean =
        sb.getSpanStart(span) <= pe && sb.getSpanEnd(span) >= ps

    fun paragraphStart(text: CharSequence, pos: Int): Int {
        var i = pos.coerceIn(0, text.length)
        while (i > 0 && text[i - 1] != '\n') i--
        return i
    }

    fun paragraphEnd(text: CharSequence, pos: Int): Int {
        var i = pos.coerceIn(0, text.length)
        while (i < text.length && text[i] != '\n') i++
        return i
    }

    /**
     * Recomputes the numbers of consecutive numbered paragraphs. Page text continues the count
     * of the previous page ([FlowLineSpan.carry]); a continued first paragraph keeps its number.
     */
    fun renumber(sb: Spanned) {
        val text = sb.toString()
        var ps = 0
        val flow = flowSpan(sb)
        var counter = flow?.carry ?: 0
        while (ps <= text.length) {
            val pe = paragraphEnd(text, ps)
            val marker = sb.getSpans(ps, pe, ListMarkerSpan::class.java).firstOrNull { sb.getSpanStart(it) <= ps }
            if (marker != null && marker.kind == 2) {
                if (!(ps == 0 && flow?.joined == true && counter > 0)) counter++
                marker.number = counter
            } else {
                counter = 0
            }
            if (pe >= text.length) break
            ps = pe + 1
        }
    }

    private fun alignment(a: Int): Layout.Alignment = when (a) {
        1 -> Layout.Alignment.ALIGN_CENTER
        2 -> Layout.Alignment.ALIGN_OPPOSITE
        else -> Layout.Alignment.ALIGN_NORMAL
    }

    private fun alignIndex(a: Layout.Alignment): Int = when (a) {
        Layout.Alignment.ALIGN_CENTER -> 1
        Layout.Alignment.ALIGN_OPPOSITE -> 2
        else -> 0
    }

    /** Character style at one position (used by conversion and by the editor's format state). */
    data class CharStyle(
        val bold: Boolean = false,
        val italic: Boolean = false,
        val underline: Boolean = false,
        val strike: Boolean = false,
        val color: Int? = null,
        val size: Float? = null,
        val highlight: Int? = null,
    ) {
        val isDefault: Boolean get() = this == DEFAULT

        companion object {
            val DEFAULT = CharStyle()
        }
    }

    /** Style of the characters in `[start, end)` (end > start); spans must cover the whole range. */
    fun styleAt(sp: Spanned, start: Int, end: Int, base: Float): CharStyle {
        var bold = false
        var italic = false
        var underline = false
        var strike = false
        var color: Int? = null
        var size: Float? = null
        var highlight: Int? = null
        for (span in sp.getSpans(start, end, Any::class.java)) {
            val s = sp.getSpanStart(span)
            val e = sp.getSpanEnd(span)
            if (s > start || e < end) continue
            when (span) {
                is StyleSpan -> {
                    if (span.style and Typeface.BOLD != 0) bold = true
                    if (span.style and Typeface.ITALIC != 0) italic = true
                }
                is UnderlineSpan -> underline = true
                is StrikethroughSpan -> strike = true
                is ForegroundColorSpan -> color = span.foregroundColor
                is RelativeSizeSpan -> size = (size ?: base) * span.sizeChange
                is BackgroundColorSpan -> highlight = span.backgroundColor
            }
        }
        return CharStyle(bold, italic, underline, strike, color, size, highlight)
    }

    /** Converts spans back to a payload, keeping the box-level properties of [base]. */
    fun toPayload(sp: Spanned, base: TextPayload): TextPayload {
        val text = sp.toString()
        val len = text.length
        // transition points of character spans
        val points = sortedSetOf(0, len)
        for (span in sp.getSpans(0, len, Any::class.java)) {
            if (span is AlignmentSpan || span is ListMarkerSpan) continue
            if (span !is StyleSpan && span !is UnderlineSpan && span !is StrikethroughSpan &&
                span !is ForegroundColorSpan && span !is RelativeSizeSpan && span !is BackgroundColorSpan
            ) continue
            points += sp.getSpanStart(span).coerceIn(0, len)
            points += sp.getSpanEnd(span).coerceIn(0, len)
        }
        val spans = ArrayList<TextSpan>()
        var prev = -1
        for (p in points) {
            if (prev >= 0 && p > prev) {
                val st = styleAt(sp, prev, p, base.fontSize)
                if (!st.isDefault) {
                    val last = spans.lastOrNull()
                    val candidate = TextSpan(prev, p, st.bold, st.italic, st.underline, st.strike, st.color, st.size?.let { round2(it) }, st.highlight)
                    if (last != null && last.end == prev && last.copy(start = 0, end = 0) == candidate.copy(start = 0, end = 0)) {
                        spans[spans.size - 1] = last.copy(end = p)
                    } else {
                        spans += candidate
                    }
                }
            }
            prev = p
        }
        val paragraphs = ArrayList<ParagraphFormat>()
        var ps = 0
        while (ps <= len) {
            val pe = paragraphEnd(text, ps)
            val align = sp.getSpans(ps, pe, AlignmentSpan::class.java).firstOrNull { covers(sp, it, ps, pe) }?.let { alignIndex(it.alignment) } ?: 0
            val list = sp.getSpans(ps, pe, ListMarkerSpan::class.java).firstOrNull { covers(sp, it, ps, pe) }?.kind ?: 0
            if (align != 0 || list != 0) paragraphs += ParagraphFormat(ps, pe, align, list)
            if (pe >= len) break
            ps = pe + 1
        }
        return base.copy(text = text, spans = spans, paragraphs = paragraphs)
    }

    private fun round2(v: Float): Float = Math.round(v * 100f) / 100f

    /** Wrap width of a box of [boxWidth] pt. */
    fun wrapWidth(payload: TextPayload, boxWidth: Float): Int = max(1f, boxWidth - 2 * payload.padding).toInt()

    /** Lays out [text] (spans included) for a box of [boxWidth] pt. */
    fun layout(text: CharSequence, payload: TextPayload, boxWidth: Float, paint: TextPaint = paint(payload)): StaticLayout =
        StaticLayout.Builder.obtain(text, 0, text.length, paint, wrapWidth(payload, boxWidth))
            .setIncludePad(false)
            .setLineSpacing(0f, lineSpacing(payload))
            .build()

    /** Height (pt) the box needs for its text. */
    fun measuredHeight(layout: Layout, payload: TextPayload): Float = layout.height + 2 * payload.padding
}
