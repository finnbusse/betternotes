package de.finnbusse.betternotes.testing

import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.ElementJson
import de.finnbusse.betternotes.core.model.TextPayload
import kotlinx.coroutines.runBlocking
import kotlin.math.sin

/** Writes realistic content into real engine pages (through `PageStore`, saved to disk). */
object RealInk {
    private val dirty = FloatArray(4)

    /** A handwriting-like wavy stroke from ([x0], [y]) to ([x1], [y]) with varying pressure. */
    fun scribble(page: Long, brush: Int, argb: Int, width: Float, x0: Float, x1: Float, y: Float, amp: Float = 7f, seed: Float = 0f, tilt: Float = 0f) {
        val n = ((x1 - x0) / 1.5f).toInt()
        val pts = FloatArray(n * 5)
        for (i in 0 until n) {
            val x = x0 + i * 1.5f
            pts[i * 5] = x
            pts[i * 5 + 1] = y + amp * sin((x + seed) / 7f) * sin((x + seed) / 31f) + 0.35f * amp * sin((x + seed) / 2.9f)
            pts[i * 5 + 2] = 0.45f + 0.35f * sin((x + seed) / 13f)
            pts[i * 5 + 3] = tilt
            pts[i * 5 + 4] = i * 6f
        }
        val s = NativeEngine.strokeBegin(page, brush, argb, width, 1f, 0, System.currentTimeMillis())
        var i = 0
        while (i < n) {
            val m = minOf(8, n - i)
            NativeEngine.strokeAdd(s, pts.copyOfRange(i * 5, (i + m) * 5), m, null, 0)
            i += m
        }
        NativeEngine.strokeEnd(s, dirty)
    }

    /** A straight stroke (highlighter, underline). */
    fun line(page: Long, brush: Int, argb: Int, width: Float, x0: Float, y0: Float, x1: Float, y1: Float) {
        val n = 24
        val pts = FloatArray(n * 5) { k ->
            val i = k / 5
            when (k % 5) { 0 -> x0 + (x1 - x0) * i / (n - 1); 1 -> y0 + (y1 - y0) * i / (n - 1); 2 -> 0.5f; 3 -> 0f; else -> i * 8f }
        }
        val s = NativeEngine.strokeBegin(page, brush, argb, width, 0f, 0, System.currentTimeMillis())
        NativeEngine.strokeAdd(s, pts, n, null, 0)
        NativeEngine.strokeEnd(s, dirty)
    }

    /** A clean shape spanned from (l, t) to (r, b). */
    fun shape(page: Long, shape: Int, argb: Int, width: Float, l: Float, t: Float, r: Float, b: Float) {
        val s = NativeEngine.strokeBegin(page, NativeEngine.BRUSH_SHAPE, argb, width, 0f, 0, System.currentTimeMillis())
        NativeEngine.strokeAdd(s, floatArrayOf(l, t, 0.5f, 0f, 0f), 1, null, 0)
        NativeEngine.strokeSetShape(s, shape, 0.35f, null, NativeEngine.SNAP_CATCHES)
        NativeEngine.strokeAdd(s, floatArrayOf((l + r) / 2, (t + b) / 2, 0.5f, 0f, 40f, r, b, 0.5f, 0f, 80f), 2, null, 0)
        NativeEngine.strokeEnd(s, dirty)
    }

    fun text(page: Long, x: Float, y: Float, w: Float, h: Float, payload: TextPayload): Long =
        NativeEngine.elementAdd(page, NativeEngine.KIND_TEXT, floatArrayOf(1f, 0f, 0f, 1f, x, y), w, h, ElementJson.encodeToString(TextPayload.serializer(), payload), System.currentTimeMillis())

    /** Lecture notes: a title, every pen style (pencil included), a highlighted text box and shapes, all within the top 360 pt. */
    fun lectureNotes(page: Long) {
        text(page, 56f, 34f, 460f, 40f, TextPayload(text = "Thermodynamics – lecture 4", fontSize = 22f))
        scribble(page, NativeEngine.BRUSH_FOUNTAIN, 0xFF1B2A4A.toInt(), 1.8f, 60f, 330f, 108f)
        scribble(page, NativeEngine.BRUSH_BALLPOINT, 0xFF1F1F1F.toInt(), 1.2f, 60f, 400f, 146f, seed = 40f)
        scribble(page, NativeEngine.BRUSH_FELT, 0xFFD9483B.toInt(), 2.4f, 60f, 260f, 184f, seed = 90f)
        scribble(page, NativeEngine.BRUSH_PENCIL, 0xFF3A3A3C.toInt(), 1.4f, 290f, 520f, 184f, seed = 23f)
        text(page, 56f, 214f, 300f, 30f, TextPayload(text = "First law: ΔU = Q − W", fontSize = 16f))
        line(page, NativeEngine.BRUSH_HIGHLIGHTER, 0xFFFFE14D.toInt(), 14f, 62f, 230f, 228f, 230f)
        shape(page, NativeEngine.SHAPE_RECTANGLE, 0xFF1B4FD8.toInt(), 1.6f, 380f, 210f, 530f, 320f)
        shape(page, NativeEngine.SHAPE_ELLIPSE, 0xFF1E8E5A.toInt(), 1.6f, 400f, 230f, 510f, 300f)
        shape(page, NativeEngine.SHAPE_ARROW, 0xFF1F1F1F.toInt(), 1.4f, 260f, 290f, 370f, 265f)
        scribble(page, NativeEngine.BRUSH_BALLPOINT, 0xFF1B4FD8.toInt(), 1.2f, 60f, 240f, 300f, seed = 7f)
    }

    /** Fills page [pageId] of [docId] with [lectureNotes] and saves it. */
    fun fill(app: AppContainer, docId: String, pageId: String, content: (Long) -> Unit = ::lectureNotes) {
        val ep = app.pageStore.acquire(docId, pageId)
        try {
            content(ep.handle)
            runBlocking {
                app.pageStore.markChanged(ep, 0)
                app.pageStore.flush(pageId)
            }
        } finally {
            app.pageStore.release(ep)
        }
    }
}
