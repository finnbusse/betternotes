package de.finnbusse.betternotes.feature.editor.canvas

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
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
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import androidx.compose.ui.geometry.Rect
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.ElementJson
import de.finnbusse.betternotes.core.model.TextPayload
import de.finnbusse.betternotes.feature.editor.TextEditInfo
import de.finnbusse.betternotes.feature.editor.TextFormat
import de.finnbusse.betternotes.feature.editor.render.FontStyleSpan
import de.finnbusse.betternotes.feature.editor.render.ListMarkerSpan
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
    private var imeBottom = 0
    private val d = FloatArray(4)

    /** Adds a new text box at page point ([px], [py]) and starts editing it. */
    fun createAt(ps: PageSlot, px: Float, py: Float, payload: TextPayload, centred: Boolean) {
        finish()
        val ep = ps.engine ?: return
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

    /** Starts editing the existing text box [id]. */
    fun edit(ps: PageSlot, id: Long) {
        if (editingId == id && editingSlot === ps) return
        finish()
        c.refreshBoxes(ps)
        begin(ps, id, isNew = false)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun begin(ps: PageSlot, id: Long, isNew: Boolean) {
        val host = c.host ?: return
        val item = ps.boxes.firstOrNull { it.id == id } ?: return
        val payload = item.text ?: return
        editingSlot = ps
        editingId = id
        this.isNew = isNew
        base = payload
        original = item.element.payload
        boxW = item.element.w
        boxH = item.element.h
        item.m.copyInto(m)
        pending = null
        val et = BoxEditText(host.context)
        et.background = null
        et.gravity = Gravity.TOP or Gravity.START
        et.includeFontPadding = false
        et.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        et.imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI
        et.paintFlags = et.paintFlags or Paint.LINEAR_TEXT_FLAG or Paint.SUBPIXEL_TEXT_FLAG
        et.hint = c.context.getString(R.string.canvas_text_hint)
        et.setLineSpacing(0f, LINE_SPACING)
        et.highlightColor = (c.colors.ink and 0x00FFFFFF) or 0x40000000
        applyBoxStyle(et)
        et.setText(RichText.toSpannable(payload))
        et.addTextChangedListener(watcher)
        et.listener = { s, e -> onSelectionChanged(s, e) }
        et.pivotX = 0f
        et.pivotY = 0f
        host.addView(et, FrameLayout.LayoutParams(widthPx(), ViewGroup.LayoutParams.WRAP_CONTENT))
        view = et
        reposition()
        et.requestFocus()
        et.setSelection(et.text.length)
        et.post {
            (c.context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).showSoftInput(et, InputMethodManager.SHOW_IMPLICIT)
        }
        c.invalidate()
        publish()
    }

    private fun padPx(): Int = base.padding.roundToInt()
    private fun widthPx(): Int = RichText.wrapWidth(base, boxW) + 2 * padPx()

    private fun applyBoxStyle(et: EditText) {
        et.setTextSize(TypedValue.COMPLEX_UNIT_PX, base.fontSize)
        et.setTextColor(base.color)
        et.setHintTextColor((base.color and 0x00FFFFFF) or 0x66000000)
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
        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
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
            s?.let { RichText.renumber(it) }
            view?.post { ensureVisible() }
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
        et.translationX = c.toScreenX(ps, m[4])
        et.translationY = c.toScreenY(ps, m[5])
        publish()
    }

    fun onImeInsets(bottom: Int) {
        imeBottom = bottom
        ensureVisible()
    }

    /** Pans so the edited box (at least its caret area) stays above the keyboard. */
    private fun ensureVisible() {
        val et = view ?: return
        val ps = editingSlot ?: return
        val vp = c.viewport
        val heightPt = max(boxH, et.height.toFloat())
        val bottom = c.toScreenY(ps, m[5] + heightPt * Affine.scaleX(m))
        val limit = vp.height - imeBottom - 16f * c.density
        if (imeBottom > 0 && bottom > limit) {
            val dy = bottom - limit
            val top = c.toScreenY(ps, m[5])
            val shift = minOf(dy, max(0f, top - vp.padTop - 16f * c.density))
            if (shift > 1f) {
                c.animator.animateTo(vp.scale, vp.docX(vp.focusX), vp.docY(vp.focusY) + shift / vp.scale, vp.focusX, vp.focusY)
                c.requestFrame()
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
            ),
        )
    }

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
            is TextFormat.Background -> {
                val sticky = format.argb != 0
                base = base.copy(
                    background = format.argb,
                    cornerRadius = if (sticky) STICKY_RADIUS else 0f,
                    padding = if (sticky) STICKY_PADDING else TextPayload().padding,
                )
                applyBoxStyle(et)
                et.layoutParams = et.layoutParams.apply { width = widthPx() }
            }
        }
        et.invalidate()
        et.requestLayout()
        publish()
    }

    /** Commits the edit session (one undo group) and removes the overlay. */
    fun finish() {
        val et = view ?: return
        val ps = editingSlot ?: return
        val ep = ps.engine
        val payload = RichText.toPayload(et.text, base)
        close()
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
            val json = ElementJson.encodeToString(TextPayload.serializer(), payload)
            if (json != original && c.engineCall { NativeEngine.elementSetPayload(ep.handle, editingIdBefore, json) } == true) steps++
            val layout = RichText.layout(RichText.toSpannable(payload), payload, boxW)
            val h = max(RichText.measuredHeight(layout, payload), payload.fontSize * 1.2f + 2 * payload.padding)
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
        close()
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
        /** Assigned after construction (the super constructor already reports selections). */
        var listener: ((Int, Int) -> Unit)? = null

        override fun onSelectionChanged(selStart: Int, selEnd: Int) {
            super.onSelectionChanged(selStart, selEnd)
            listener?.invoke(selStart, selEnd)
        }
    }

    private companion object {
        const val DEFAULT_WIDTH = 260f
        const val MIN_WIDTH = 80f
        const val LINE_SPACING = 1.12f
        const val STICKY_RADIUS = 10f
        const val STICKY_PADDING = 14f
    }
}
