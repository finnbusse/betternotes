package de.finnbusse.betternotes.feature.editor.canvas

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Picture
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.InputType
import android.text.Spannable
import android.text.Spanned
import android.text.TextWatcher
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StrikethroughSpan
import android.text.style.StyleSpan
import android.text.style.UnderlineSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputConnectionWrapper
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import androidx.compose.ui.geometry.Rect
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.core.engine.EnginePage
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.ElementJson
import de.finnbusse.betternotes.core.model.PaperColors
import de.finnbusse.betternotes.core.model.TextPayload
import de.finnbusse.betternotes.feature.editor.InkAdaption
import de.finnbusse.betternotes.feature.editor.TextEditInfo
import de.finnbusse.betternotes.feature.editor.TextFormat
import de.finnbusse.betternotes.feature.editor.chrome.ChromeDefaults
import de.finnbusse.betternotes.feature.editor.render.FlowLineSpan
import de.finnbusse.betternotes.feature.editor.render.FontStyleSpan
import de.finnbusse.betternotes.feature.editor.render.GroundPainter
import de.finnbusse.betternotes.feature.editor.render.InkContrast
import de.finnbusse.betternotes.feature.editor.render.InkContrastSpan
import de.finnbusse.betternotes.feature.editor.render.ListMarkerSpan
import de.finnbusse.betternotes.feature.editor.render.Pagination
import de.finnbusse.betternotes.feature.editor.render.RichText
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.roundToInt

/** Character formatting edits on a [Spannable] (pure span logic, shared by the editor and tests). */
internal object SpanEdits {
    enum class Prop { BOLD, ITALIC, UNDERLINE, STRIKE, COLOR, SIZE, HIGHLIGHT }

    private fun matches(span: Any, prop: Prop): Boolean = when (prop) {
        Prop.BOLD -> span is StyleSpan && span.style == Typeface.BOLD
        Prop.ITALIC -> span is StyleSpan && span.style == Typeface.ITALIC
        Prop.UNDERLINE -> span is UnderlineSpan
        Prop.STRIKE -> span is StrikethroughSpan
        Prop.COLOR -> span is ForegroundColorSpan
        Prop.SIZE -> span is RelativeSizeSpan
        Prop.HIGHLIGHT -> span is BackgroundColorSpan
    }

    private fun copyOf(span: Any): Any = when (span) {
        is StyleSpan -> FontStyleSpan(span.style)
        is UnderlineSpan -> UnderlineSpan()
        is StrikethroughSpan -> StrikethroughSpan()
        is ForegroundColorSpan -> ForegroundColorSpan(span.foregroundColor)
        is RelativeSizeSpan -> RelativeSizeSpan(span.sizeChange)
        is BackgroundColorSpan -> BackgroundColorSpan(span.backgroundColor)
        else -> span
    }

    /**
     * Sets [prop] on `[start, end)`: removes existing spans of that property there (keeping the
     * parts outside the range) and adds [value] when non-null. `value` is ignored for the
     * boolean properties (non-null = on).
     */
    fun set(sp: Spannable, start: Int, end: Int, prop: Prop, value: Any?) {
        if (end <= start) return
        for (span in sp.getSpans(start, end, Any::class.java)) {
            if (!matches(span, prop)) continue
            val s = sp.getSpanStart(span)
            val e = sp.getSpanEnd(span)
            if (e <= start || s >= end) continue
            sp.removeSpan(span)
            if (s < start) sp.setSpan(copyOf(span), s, start, Spanned.SPAN_EXCLUSIVE_INCLUSIVE)
            if (e > end) sp.setSpan(copyOf(span), end, e, Spanned.SPAN_EXCLUSIVE_INCLUSIVE)
        }
        if (value == null) return
        val span: Any = when (prop) {
            Prop.BOLD -> FontStyleSpan(Typeface.BOLD)
            Prop.ITALIC -> FontStyleSpan(Typeface.ITALIC)
            Prop.UNDERLINE -> UnderlineSpan()
            Prop.STRIKE -> StrikethroughSpan()
            Prop.COLOR -> ForegroundColorSpan(value as Int)
            Prop.SIZE -> RelativeSizeSpan(value as Float)
            Prop.HIGHLIGHT -> BackgroundColorSpan(value as Int)
        }
        sp.setSpan(span, start, end, Spanned.SPAN_EXCLUSIVE_INCLUSIVE)
    }

    /** True when every character of `[start, end)` has [prop]. */
    fun all(sp: Spanned, start: Int, end: Int, prop: Prop, base: Float): Boolean {
        for (i in start until end) {
            val st = RichText.styleAt(sp, i, i + 1, base)
            val on = when (prop) {
                Prop.BOLD -> st.bold
                Prop.ITALIC -> st.italic
                Prop.UNDERLINE -> st.underline
                Prop.STRIKE -> st.strike
                else -> false
            }
            if (!on) return false
        }
        return end > start
    }
}

/**
 * Edits a text box in place: an [EditText] overlay positioned, scaled and rotated exactly over
 * the box, converting spans ↔ [TextPayload] both ways. One undo step group per edit session;
 * empty boxes are removed when editing finishes.
 */
internal class TextEditor(private val c: CanvasEditorController) {
    var editingSlot: PageSlot? = null
        private set
    var editingId = 0L
        private set
    val isEditing: Boolean get() = editingSlot != null

    private var view: BoxEditText? = null
    private var base = TextPayload()
    private var original = ""
    private var isNew = false
    private var boxW = 0f
    private var boxH = 0f
    private val m = Affine.identity()
    private var pending: RichText.CharStyle? = null
    private var pendingAt = -1

    /** Shows the edited text as the canvas shows text: readable on the paper, colours as stored. */
    private val contrast = InkContrastSpan()
    private val parts = GroundPainter()
    private val area = FloatArray(4)
    private val inverse = FloatArray(6)
    private val m9 = FloatArray(9)
    private val toView = Matrix()
    private var imeBottom = 0
    private val d = FloatArray(4)

    /** What is typed goes into the log of the page while the box is open ([keepDraft]). */
    private val main = Handler(Looper.getMainLooper())
    private var draftDue = false
    private val draftNow = Runnable { keepDraft() }

    /** Adds a new text box at page point ([px], [py]) and starts editing it (see [PageRequests] for a page still loading). */
    fun createAt(ps: PageSlot, ep: EnginePage, px: Float, py: Float, payload: TextPayload, centred: Boolean) {
        finish()
        val maxW = if (ps.infinite) DEFAULT_WIDTH else max(MIN_WIDTH, ps.entity.width - px - 12f)
        val w = if (centred) DEFAULT_WIDTH else minOf(DEFAULT_WIDTH, maxW)
        val layout = RichText.layout(RichText.toSpannable(payload), payload, w)
        val h = max(RichText.measuredHeight(layout, payload), payload.fontSize * 1.4f + 2 * payload.padding)
        val x = if (centred) px - w / 2f else px - payload.padding
        val y = py - h / 2f
        val id = c.engineCall {
            NativeEngine.elementAdd(
                ep.handle, NativeEngine.KIND_TEXT, floatArrayOf(1f, 0f, 0f, 1f, x, y), w, h,
                ElementJson.encodeToString(TextPayload.serializer(), payload), System.currentTimeMillis(),
            )
        } ?: 0L
        if (id == 0L) return
        c.refreshBoxes(ps, force = true)
        begin(ps, id, isNew = true)
    }

    /** Starts editing the existing text box [id], with the caret at [caret] (default: the end). */
    fun edit(ps: PageSlot, id: Long, caret: Int? = null) {
        if (editingId == id && editingSlot === ps) {
            if (caret != null) setCaret(caret)
            return
        }
        finish()
        c.refreshBoxes(ps)
        begin(ps, id, isNew = false, caret = caret)
    }

    /** True while page text (a flow frame) is being edited. */
    val isFlow: Boolean get() = view != null && base.flow != null

    /** The edited text as a payload, or null when not editing. */
    fun currentPayload(): TextPayload? = view?.let { RichText.toPayload(it.text, base) }

    /** Caret position (selection end) in the edited text. */
    fun caret(): Int = view?.selectionEnd?.coerceAtLeast(0) ?: 0

    fun setCaret(offset: Int) {
        val et = view ?: return
        et.setSelection(offset.coerceIn(0, et.text.length))
    }

    /**
     * Replaces the edited text by [payload] (page text reflow), keeping box properties and flow
     * state of [payload]. Cutting text off the end keeps the input method's state; anything else
     * re-sets the text. The caret goes to [caret], else stays where it was.
     */
    fun replaceContent(payload: TextPayload, caret: Int?) {
        val et = view ?: return
        val cur = RichText.toPayload(et.text, base)
        val oldSel = et.selectionEnd
        val sameBox = payload.copy(text = "", spans = emptyList(), paragraphs = emptyList()) == cur.copy(text = "", spans = emptyList(), paragraphs = emptyList())
        if (sameBox && payload.text.length < cur.text.length && cur.text.startsWith(payload.text) &&
            Pagination.slice(cur, 0, payload.text.length) == payload
        ) {
            et.text.delete(payload.text.length, et.text.length)
        } else if (!(sameBox && cur == payload)) {
            base = payload
            applyBoxStyle(et)
            et.setText(RichText.toSpannable(payload))
            contrast.attach(et.text)
            (c.context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).restartInput(et)
        }
        et.setSelection((caret ?: oldSel).coerceIn(0, et.text.length))
        publish()
    }

    /** What the text bar takes above the on-screen keyboard. */
    private val textBarRoom: Float get() = ChromeDefaults.TextBarRoom.value * c.density

    /** Scrolls so the caret line of the edited text is visible (above the keyboard and the text bar). */
    fun revealCaret() {
        val et = view ?: return
        val ps = editingSlot ?: return
        val p = RichText.toPayload(et.text, base)
        val layout = RichText.layout(RichText.toSpannable(p), p, boxW)
        val line = layout.getLineForOffset(caret().coerceIn(0, p.text.length))
        val k = Affine.scaleX(m)
        val top = c.toScreenY(ps, m[5] + (base.padding + layout.getLineTop(line)) * k)
        val bottom = c.toScreenY(ps, m[5] + (base.padding + layout.getLineBottom(line)) * k)
        val vp = c.viewport
        val margin = 48f * c.density
        val minY = vp.padTop + margin
        val maxY = vp.height - imeBottom - if (imeBottom > 0) max(margin, textBarRoom) else margin
        val dy = when {
            bottom > maxY -> bottom - maxY + (maxY - minY) * 0.3f
            top < minY -> top - minY - (maxY - minY) * 0.3f
            else -> 0f
        }
        if (kotlin.math.abs(dy) > 1f) {
            c.glideTo(vp.scale, vp.docX(vp.focusX), vp.docY(vp.focusY) + dy / vp.scale)
        }
    }

    /** Keys at the boundaries of page text move/join across pages. Returns true when consumed. */
    private fun onKey(keyCode: Int): Boolean {
        val et = view ?: return false
        if (base.flow == null) return false
        val s = et.selectionStart
        val e = et.selectionEnd
        if (s != e) return false
        val layout = et.layout
        val handled = when (keyCode) {
            KeyEvent.KEYCODE_DEL -> s == 0
            KeyEvent.KEYCODE_DPAD_LEFT -> s == 0
            KeyEvent.KEYCODE_DPAD_UP -> s == 0 || (layout != null && layout.getLineForOffset(s) == 0)
            KeyEvent.KEYCODE_DPAD_RIGHT -> s == et.text.length
            KeyEvent.KEYCODE_DPAD_DOWN -> s == et.text.length || (layout != null && layout.getLineForOffset(s) == layout.lineCount - 1)
            else -> false
        }
        if (!handled) return false
        val consumed = when (keyCode) {
            KeyEvent.KEYCODE_DEL -> c.pageText.canJoinBackward()
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_UP -> c.pageText.canJoinBackward()
            else -> c.pageText.canMoveForward()
        }
        if (!consumed) return false
        et.post {
            when (keyCode) {
                KeyEvent.KEYCODE_DEL -> c.pageText.backspaceAtStart()
                KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_UP -> c.pageText.moveAcross(forward = false)
                else -> c.pageText.moveAcross(forward = true)
            }
        }
        return true
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun begin(ps: PageSlot, id: Long, isNew: Boolean, caret: Int? = null) {
        val host = c.host ?: return
        val item = ps.boxes.firstOrNull { it.id == id } ?: return
        val payload = item.text ?: return
        editingSlot = ps
        editingId = id
        this.isNew = isNew
        base = payload
        original = item.element.payload
        // An empty new box is no box if the app ends now.
        if (isNew) ps.engine?.let { c.app.pageStore.draft(it, id, "") }
        boxW = item.element.w
        boxH = item.element.h
        item.m.copyInto(m)
        pending = null
        val et = BoxEditText(host.context)
        et.painter = { canvas, draw -> paint(et, canvas, draw) }
        et.background = null
        et.gravity = Gravity.TOP or Gravity.START
        et.includeFontPadding = false
        et.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        et.imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI
        et.paintFlags = et.paintFlags or Paint.LINEAR_TEXT_FLAG or Paint.SUBPIXEL_TEXT_FLAG
        et.hint = c.context.getString(R.string.canvas_text_hint)
        applyBoxStyle(et)
        et.setText(RichText.toSpannable(payload))
        contrast.attach(et.text)
        payload.flow?.let { c.pageText.onBegin(ps, it.story) }
        et.addTextChangedListener(watcher)
        et.listener = { s, e -> onSelectionChanged(s, e) }
        et.keyHandler = { onKey(it) }
        et.pivotX = 0f
        et.pivotY = 0f
        host.addView(et, FrameLayout.LayoutParams(widthPx(), ViewGroup.LayoutParams.WRAP_CONTENT))
        view = et
        reposition()
        et.requestFocus()
        et.setSelection((caret ?: et.text.length).coerceIn(0, et.text.length))
        et.post {
            (c.context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).showSoftInput(et, InputMethodManager.SHOW_IMPLICIT)
        }
        c.invalidate()
        publish()
    }

    /** What the edited text is seen on ([GroundPainter.paperUnder]), as when it is not edited. */
    private fun paperUnderText(et: EditText): Int {
        val ps = editingSlot ?: return InkContrast.AS_STORED
        Affine.mapBounds(m, 0f, 0f, max(boxW, et.width.toFloat()), max(boxH, et.height.toFloat()), area)
        return parts.paperUnder(ps.ground, base, area[0], area[1], area[2], area[3], anyColor = true)
    }

    /**
     * Draws the edited text. Where it lies across a border of what is under it (the edge of an
     * image) every part is drawn for its own ground, like `BoxPainter` does; [draw] draws all of it.
     */
    private fun paint(et: EditText, canvas: Canvas, draw: (Canvas) -> Unit) {
        val ps = editingSlot
        if (ps == null || paperUnderText(et) != GroundPainter.MIXED || !Affine.invert(m, inverse)) {
            draw(canvas)
            return
        }
        Affine.toMatrix(inverse, toView, m9)
        val shown = contrast.paper
        parts.text(canvas, ps.ground, base, area, toView, anyColor = true) { paper ->
            contrast.paper = paper
            // Recorded: straight on the screen the view would reuse the text as drawn for the last part.
            val picture = Picture()
            draw(picture.beginRecording(et.width, et.height))
            picture.endRecording()
            canvas.drawPicture(picture)
        }
        contrast.paper = shown
    }

    /** What lies under the text can be another thing now: the page changed, or the text grew. */
    private fun checkGround(et: BoxEditText) {
        val paper = paperUnderText(et)
        if (paper != GroundPainter.MIXED && paper != contrast.paper) applyBoxStyle(et) else et.invalidate()
    }

    private fun padPx(): Int = base.padding.roundToInt()
    private fun widthPx(): Int = RichText.wrapWidth(base, boxW) + 2 * padPx()

    private fun applyBoxStyle(et: BoxEditText) {
        et.setTextSize(TypedValue.COMPLEX_UNIT_PX, base.fontSize)
        et.setLineSpacing(0f, RichText.lineSpacing(base))
        // The stored colours stay in the text; [contrast] draws them readable on the paper.
        et.setTextColor(base.color)
        val paper = paperUnderText(et)
        if (paper != contrast.paper && paper != GroundPainter.MIXED) {
            contrast.paper = paper
            contrast.attach(et.text) // a span change: the text is drawn again
        }
        et.setHintTextColor((contrast.shown(base.color) and 0x00FFFFFF) or 0x66000000)
        val seenOn = if (contrast.paper == InkContrast.AS_STORED) editingSlot?.ground?.overall ?: PaperColors.WHITE else contrast.paper
        et.mark(c.colors.inkOn(seenOn))
        et.typeface = RichText.typeface(base.font)
        val p = padPx()
        et.setPadding(p, p, p, p)
        et.minHeight = ceil(boxH).toInt()
        et.background = if (base.background != 0) {
            GradientDrawable().apply {
                setColor(base.background)
                cornerRadius = base.cornerRadius
            }
        } else {
            null
        }
    }

    private val watcher = object : TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {
            if (base.flow != null) c.pageText.beforeChange()
        }
        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
            val et = view ?: return
            val style = pending
            if (style != null && count > 0) {
                val text = et.text
                val end = start + count
                SpanEdits.set(text, start, end, SpanEdits.Prop.BOLD, if (style.bold) true else null)
                SpanEdits.set(text, start, end, SpanEdits.Prop.ITALIC, if (style.italic) true else null)
                SpanEdits.set(text, start, end, SpanEdits.Prop.UNDERLINE, if (style.underline) true else null)
                SpanEdits.set(text, start, end, SpanEdits.Prop.STRIKE, if (style.strike) true else null)
                SpanEdits.set(text, start, end, SpanEdits.Prop.COLOR, style.color)
                SpanEdits.set(text, start, end, SpanEdits.Prop.SIZE, style.size?.let { it / base.fontSize })
                SpanEdits.set(text, start, end, SpanEdits.Prop.HIGHLIGHT, style.highlight)
                pendingAt = end
            }
        }

        override fun afterTextChanged(s: Editable?) {
            val flow = base.flow
            if (s != null && flow != null && RichText.flowSpan(s) == null) {
                s.setSpan(FlowLineSpan(flow.pitch, flow.descent, flow.listCarry, flow.joined), 0, s.length, Spanned.SPAN_INCLUSIVE_INCLUSIVE)
            }
            s?.let { RichText.renumber(it) }
            if (flow != null) c.pageText.onTextChanged()
            draftSoon()
            view?.post { ensureVisible(); view?.let { checkGround(it) } }
            publish()
        }
    }

    private fun onSelectionChanged(start: Int, end: Int) {
        if (pending != null && !(start == end && start == pendingAt)) pending = null
        publish()
    }

    /** Positions the overlay over the box (call after pan/zoom). */
    fun reposition() {
        val et = view ?: return
        val ps = editingSlot ?: return
        val s = c.viewport.scale * Affine.scaleX(m)
        et.scaleX = s
        et.scaleY = s
        et.rotation = Math.toDegrees(Affine.rotation(m).toDouble()).toFloat()
        et.cursorWidth((CURSOR_DP * c.density / s).roundToInt())
        et.translationX = c.toScreenX(ps, m[4])
        et.translationY = c.toScreenY(ps, m[5])
        checkGround(et)
        publish()
    }

    /** The keyboard sets out to cover [bottom] px of the window, [due] px of them more than the system bars do. */
    fun onImeInsets(bottom: Int, due: Int) {
        imeBottom = bottom
        c.viewport.keyboardDue = due.toFloat()
        ensureVisible()
    }

    /** Pans so the edited box (at least its caret area) stays above the keyboard. */
    private fun ensureVisible() {
        val et = view ?: return
        val ps = editingSlot ?: return
        if (base.flow != null) {
            if (imeBottom > 0) revealCaret()
            return
        }
        val vp = c.viewport
        val heightPt = max(boxH, et.height.toFloat())
        val bottom = c.toScreenY(ps, m[5] + heightPt * Affine.scaleX(m))
        val limit = vp.height - imeBottom - textBarRoom
        if (imeBottom > 0 && bottom > limit) {
            val dy = bottom - limit
            val top = c.toScreenY(ps, m[5])
            val shift = minOf(dy, max(0f, top - vp.padTop - 16f * c.density))
            if (shift > 1f) {
                c.glideTo(vp.scale, vp.docX(vp.focusX), vp.docY(vp.focusY) + shift / vp.scale)
            }
        }
    }

    private fun publish() {
        val et = view
        val ps = editingSlot
        if (et == null || ps == null) {
            c.publishTextEdit(null)
            return
        }
        val text = et.text
        val s = et.selectionStart.coerceAtLeast(0)
        val e = et.selectionEnd.coerceAtLeast(s)
        val style = pending ?: when {
            e > s -> RichText.styleAt(text, s, e, base.fontSize)
            s > 0 -> RichText.styleAt(text, s - 1, s, base.fontSize)
            else -> RichText.CharStyle.DEFAULT
        }
        val ps0 = RichText.paragraphStart(text, s)
        val pe0 = RichText.paragraphEnd(text, s)
        val align = text.getSpans(ps0, pe0, android.text.style.AlignmentSpan::class.java).firstOrNull()?.alignment?.let {
            when (it) {
                android.text.Layout.Alignment.ALIGN_CENTER -> 1
                android.text.Layout.Alignment.ALIGN_OPPOSITE -> 2
                else -> 0
            }
        } ?: 0
        val list = text.getSpans(ps0, pe0, ListMarkerSpan::class.java).firstOrNull()?.kind ?: 0
        Affine.mapBounds(m, 0f, 0f, boxW, max(boxH, et.height.toFloat()), d)
        c.publishTextEdit(
            TextEditInfo(
                pageId = ps.id,
                elementId = editingId,
                bounds = Rect(c.toScreenX(ps, d[0]), c.toScreenY(ps, d[1]), c.toScreenX(ps, d[2]), c.toScreenY(ps, d[3])),
                bold = style.bold,
                italic = style.italic,
                underline = style.underline,
                strike = style.strike,
                color = style.color ?: base.color,
                fontSize = style.size ?: base.fontSize,
                font = base.font,
                align = align,
                list = list,
                background = base.background,
                highlight = style.highlight,
                pageText = base.flow != null,
                adaption = when {
                    !hasNeutralText(text) -> InkAdaption.NONE
                    base.exactColor -> InkAdaption.EXACT
                    else -> InkAdaption.AUTOMATIC
                },
            ),
        )
    }

    private fun hasNeutralText(text: Spanned): Boolean =
        InkContrast.isNeutral(base.color) || text.getSpans(0, text.length, ForegroundColorSpan::class.java).any { InkContrast.isNeutral(it.foregroundColor) }

    /** Applies a formatting command to the selection, the typing style or the paragraph. */
    fun apply(format: TextFormat) {
        val et = view ?: return
        val text = et.text
        val s = et.selectionStart.coerceAtLeast(0)
        val e = et.selectionEnd.coerceAtLeast(s)
        val collapsed = s == e
        val current = pending ?: if (s > 0) RichText.styleAt(text, s - 1, s, base.fontSize) else RichText.CharStyle.DEFAULT
        fun toggle(prop: SpanEdits.Prop, now: Boolean, update: (RichText.CharStyle, Boolean) -> RichText.CharStyle) {
            if (collapsed) {
                pending = update(current, !now)
                pendingAt = s
            } else {
                val on = !SpanEdits.all(text, s, e, prop, base.fontSize)
                SpanEdits.set(text, s, e, prop, if (on) true else null)
            }
        }
        when (format) {
            TextFormat.ToggleBold -> toggle(SpanEdits.Prop.BOLD, current.bold) { st, v -> st.copy(bold = v) }
            TextFormat.ToggleItalic -> toggle(SpanEdits.Prop.ITALIC, current.italic) { st, v -> st.copy(italic = v) }
            TextFormat.ToggleUnderline -> toggle(SpanEdits.Prop.UNDERLINE, current.underline) { st, v -> st.copy(underline = v) }
            TextFormat.ToggleStrike -> toggle(SpanEdits.Prop.STRIKE, current.strike) { st, v -> st.copy(strike = v) }
            is TextFormat.Color -> if (collapsed && text.isNotEmpty()) {
                pending = current.copy(color = format.argb); pendingAt = s
            } else if (collapsed) {
                base = base.copy(color = format.argb); applyBoxStyle(et)
            } else {
                SpanEdits.set(text, s, e, SpanEdits.Prop.COLOR, format.argb)
            }
            is TextFormat.Size -> if (collapsed && text.isNotEmpty()) {
                pending = current.copy(size = format.pt); pendingAt = s
            } else if (collapsed) {
                base = base.copy(fontSize = format.pt); applyBoxStyle(et)
            } else {
                SpanEdits.set(text, s, e, SpanEdits.Prop.SIZE, format.pt / base.fontSize)
            }
            is TextFormat.Highlight -> if (collapsed) {
                pending = current.copy(highlight = format.argb); pendingAt = s
            } else {
                SpanEdits.set(text, s, e, SpanEdits.Prop.HIGHLIGHT, format.argb)
            }
            is TextFormat.Font -> {
                base = base.copy(font = format.font)
                applyBoxStyle(et)
            }
            is TextFormat.Align -> RichText.applyParagraph(text, s, e, format.align, null, base.fontSize)
            is TextFormat.ListStyle -> {
                RichText.applyParagraph(text, s, e, null, format.list, base.fontSize)
                RichText.renumber(text)
            }
            // page text has no sticky-note fill
            is TextFormat.Background -> if (base.flow == null) {
                val sticky = format.argb != 0
                base = base.copy(
                    background = format.argb,
                    cornerRadius = if (sticky) STICKY_RADIUS else 0f,
                    padding = if (sticky) STICKY_PADDING else TextPayload().padding,
                )
                applyBoxStyle(et)
                et.layoutParams = et.layoutParams.apply { width = widthPx() }
            }
            is TextFormat.Adapt -> {
                base = base.copy(exactColor = !format.adapts)
                applyBoxStyle(et)
            }
        }
        if (base.flow != null && (format is TextFormat.Font || format is TextFormat.Color || format is TextFormat.Size || format is TextFormat.Adapt)) {
            // the story shares its font, base size, colour and whether it adapts on all pages
            c.pageText.onBoxStyleChanged(base)
        }
        draftSoon()
        et.invalidate()
        et.requestLayout()
        publish()
    }

    /** At most one [keepDraft] every [DRAFT_MS], however fast somebody types. */
    private fun draftSoon() {
        if (draftDue) return
        draftDue = true
        main.postDelayed(draftNow, DRAFT_MS)
    }

    /**
     * Keeps the text as it is now safe without committing it: nothing on the page changes and there
     * is no undo step, but if the app ends before the box is left, the text is on the page when it
     * is opened again (`PageStore.draft`).
     */
    fun keepDraft() {
        main.removeCallbacks(draftNow)
        draftDue = false
        val et = view ?: return
        val ep = editingSlot?.engine ?: return
        val payload = RichText.toPayload(et.text, base)
        when {
            payload.flow != null -> c.app.pageStore.draft(ep, editingId, encode(payload))
            payload.text.isBlank() -> c.app.pageStore.draft(ep, editingId, "")
            else -> c.app.pageStore.draft(ep, editingId, encode(payload), et.layout?.let { boxHeight(it, payload) } ?: 0f)
        }
    }

    /** The text is on the page now, or the box is gone. */
    private fun dropDraft(page: EnginePage?, id: Long) {
        main.removeCallbacks(draftNow)
        draftDue = false
        if (page != null) c.app.pageStore.draft(page, id, null)
    }

    private fun encode(payload: TextPayload) = ElementJson.encodeToString(TextPayload.serializer(), payload)

    private fun boxHeight(layout: android.text.Layout, payload: TextPayload): Float =
        max(RichText.measuredHeight(layout, payload), payload.fontSize * 1.2f + 2 * payload.padding)

    /** Commits the edit session (one undo group) and removes the overlay. */
    fun finish() {
        c.requests.dropText()
        val page = editingSlot?.engine
        val id = editingId
        if (view == null) return
        commit()
        // Only now: until the text is on the page, the draft has it.
        dropDraft(page, id)
    }

    private fun commit() {
        val et = view ?: return
        val ps = editingSlot ?: return
        val ep = ps.engine
        val payload = RichText.toPayload(et.text, base)
        close()
        if (payload.flow != null) {
            // page text: the frame keeps its box; emptiness and the undo step are the flow's business
            var n = 0
            val json = encode(payload)
            if (ep != null && json != original && c.engineCall { NativeEngine.elementSetPayload(ep.handle, editingIdBefore, json) } == true) n++
            Affine.mapBounds(m, 0f, 0f, boxW, boxH, d)
            d[0] -= 2f; d[1] -= 2f; d[2] += 2f; d[3] += 2f
            c.pageText.recordSteps(ps, d, n)
            c.pageText.onEditorClosed(ps)
            return
        }
        if (ep == null) return
        var steps = if (isNew) 1 else 0
        Affine.mapBounds(m, 0f, 0f, boxW, boxH, d)
        if (payload.text.isBlank()) {
            if (isNew) {
                // revert the add instead of recording add + remove
                c.engineCall { NativeEngine.undo(ep.handle, FloatArray(4)) }
                steps = 0
            } else if (c.engineCall { NativeEngine.elementRemove(ep.handle, editingIdBefore, FloatArray(4)) } == true) {
                steps++
            }
        } else {
            val json = encode(payload)
            if (json != original && c.engineCall { NativeEngine.elementSetPayload(ep.handle, editingIdBefore, json) } == true) steps++
            val layout = RichText.layout(RichText.toSpannable(payload), payload, boxW)
            val h = boxHeight(layout, payload)
            if (kotlin.math.abs(h - boxH) > 0.5f && c.engineCall { NativeEngine.elementSetBox(ep.handle, editingIdBefore, boxW, h, null) } == true) {
                steps++
                Affine.mapBounds(m, 0f, 0f, boxW, max(h, boxH), d)
            }
        }
        d[0] -= 2f; d[1] -= 2f; d[2] += 2f; d[3] += 2f
        c.applied(ps, d, steps)
    }

    private var editingIdBefore = 0L

    /** Removes the overlay without committing (page removed). */
    fun cancel() {
        val flow = isFlow
        val page = editingSlot?.engine
        val id = editingId
        close()
        dropDraft(page, id)
        if (flow) c.pageText.onEditorCancelled()
    }

    private fun close() {
        val et = view ?: return
        editingIdBefore = editingId
        et.removeTextChangedListener(watcher)
        (c.context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(et.windowToken, 0)
        (et.parent as? ViewGroup)?.removeView(et)
        view = null
        editingSlot = null
        editingId = 0L
        pending = null
        c.publishTextEdit(null)
        c.invalidate()
    }

    /** EditText reporting selection changes. */
    private class BoxEditText(context: Context) : EditText(context) {
        private var ink = 0
        private var cursorPx = 0

        /** Cursor, handles and the ground of a selection are of [ink]. Before Android 10 they have the colours of the theme. */
        fun mark(ink: Int) {
            if (ink == this.ink) return
            this.ink = ink
            highlightColor = (ink and 0x00FFFFFF) or 0x4D000000
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
            textSelectHandle?.mutate()?.let { it.setTint(ink); setTextSelectHandle(it) }
            textSelectHandleLeft?.mutate()?.let { it.setTint(ink); setTextSelectHandleLeft(it) }
            textSelectHandleRight?.mutate()?.let { it.setTint(ink); setTextSelectHandleRight(it) }
            drawCursor()
        }

        /** The box is as large as the zoom makes it, but the cursor in it is as wide as everywhere: [px] of the box. */
        fun cursorWidth(px: Int) {
            if (px.coerceAtLeast(1) == cursorPx) return
            cursorPx = px.coerceAtLeast(1)
            drawCursor()
        }

        private fun drawCursor() {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q || ink == 0 || cursorPx == 0) return
            setTextCursorDrawable(
                GradientDrawable().apply {
                    setColor(ink)
                    setSize(cursorPx, 0)
                },
            )
        }

        /** Assigned after construction (the super constructor already reports selections). */
        var listener: ((Int, Int) -> Unit)? = null

        /** Draws the text on the canvas by calling the function it is given (once or several times). */
        var painter: ((Canvas, (Canvas) -> Unit) -> Unit)? = null
        private val drawText: (Canvas) -> Unit = { super.onDraw(it) }

        override fun onDraw(canvas: Canvas) {
            val painter = painter
            if (painter == null) super.onDraw(canvas) else painter(canvas, drawText)
        }

        /** Gets key presses first (hardware keys and keys sent by the input method); true = consumed. */
        var keyHandler: ((Int) -> Boolean)? = null

        override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean =
            keyHandler?.invoke(keyCode) == true || super.onKeyDown(keyCode, event)

        override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection? {
            val ic = super.onCreateInputConnection(outAttrs) ?: return null
            return object : InputConnectionWrapper(ic, true) {
                // soft keyboards delete with this even when there is nothing before the caret
                override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
                    if (beforeLength > 0 && afterLength == 0 && selectionStart == 0 && selectionEnd == 0 &&
                        keyHandler?.invoke(KeyEvent.KEYCODE_DEL) == true
                    ) {
                        return true
                    }
                    return super.deleteSurroundingText(beforeLength, afterLength)
                }
            }
        }

        override fun onSelectionChanged(selStart: Int, selEnd: Int) {
            super.onSelectionChanged(selStart, selEnd)
            listener?.invoke(selStart, selEnd)
        }
    }

    private companion object {
        /** Typed text is in the log of the page after this time, and a moment later on the disk. */
        const val DRAFT_MS = 700L

        /** Width of the cursor on the screen. */
        const val CURSOR_DP = 2f
        const val DEFAULT_WIDTH = 260f
        const val MIN_WIDTH = 80f
        const val STICKY_RADIUS = 10f
        const val STICKY_PADDING = 14f
    }
}
