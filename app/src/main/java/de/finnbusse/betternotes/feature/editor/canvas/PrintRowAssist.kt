package de.finnbusse.betternotes.feature.editor.canvas

import android.os.SystemClock
import androidx.annotation.VisibleForTesting
import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.Tool
import de.finnbusse.betternotes.core.model.ToolState
import de.finnbusse.betternotes.feature.pdf.PdfTextRow
import de.finnbusse.betternotes.feature.pdf.PdfTextRows
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * A highlighter stroke along a printed line of a PDF lies exactly on it: at its middle, as high as
 * it, from the beginning of one word to the end of another. [RowCatch] decides which strokes these
 * are; all others, and one that leaves its line, are what the hand draws.
 *
 * It belongs behind the set square in the [StrokeAssists] of its canvas. [rows] are the printed
 * lines of a page, null when there are none to follow. Main thread; between two samples nothing
 * is allocated.
 */
internal class PrintRowAssist(private val rows: (PageSlot) -> List<PdfTextRow>?) : StrokeAssist {
    private val catch = RowCatch()
    private val guide = FloatArray(7)
    private val sample = FloatArray(5)

    override fun begin(s: LiveStroke) {
        val print = if (s.tool == Tool.HIGHLIGHTER) rows(s.ps) else null
        if (print != null) catch.begin(print, s.widthPt, s.glassMmPerPt) else catch.end()
    }

    override fun move(s: LiveStroke) {
        if (catch.isFree) return
        var changed = false
        for (i in 0 until s.count) if (catch.add(s.pts[5 * i], s.pts[5 * i + 1], s.pts[5 * i + 4])) changed = true
        if (!changed) return
        if (catch.isCaught) {
            catch.guide(guide)
            NativeEngine.strokeSetGuide(s.handle, guide)
        } else if (s.guided) {
            NativeEngine.strokeSetGuide(s.handle, null)
        }
        s.guided = catch.isCaught
    }

    override fun lifted(s: LiveStroke): Boolean {
        if (!catch.lift()) return false
        catch.guide(guide)
        NativeEngine.strokeSetGuide(s.handle, guide)
        // the mark goes as far as its samples: the last one is where it is to end
        s.pts.copyInto(sample, 0, 5 * s.count - 5, 5 * s.count)
        sample[0] = guide[2]
        sample[1] = guide[3]
        NativeEngine.strokeFeed(s.handle, sample, 1)
        s.guided = true
        return true
    }

    override fun ended(s: LiveStroke, elementId: Long) = catch.end()

    override fun cancelled(s: LiveStroke) = catch.end()
}

/**
 * The printed lines of the pages [c] shows, and [assist], which lets the highlighter follow them.
 *
 * A page is read once it is needed: it is in view, the highlighter is the tool, and both view and
 * pen have been at rest for a moment. The pages next to it are read along with it. Pages that are
 * only scrolled past are never read, nor is anything for a notebook without a PDF. The pen waits
 * for nothing: until its page was read, a stroke is free.
 */
internal class PrintRows(private val c: CanvasEditorController) {
    private val print = PdfTextRows({ c.app.files.assetFile(c.docId, it) })
    private var job: Job? = null
    private var askedAt = 0L
    private val area = FloatArray(4)
    private val range = IntArray(2)

    val assist: StrokeAssist = PrintRowAssist { ps ->
        val asset = ps.entity.pdfAsset
        if (asset == null || !isWanted(c.tools)) null else print.of(asset, ps.entity.pdfPageIndex) ?: null.also { look() }
    }

    /** A page is being read, or waits until the pen and the view are at rest. */
    @get:VisibleForTesting
    val isReading: Boolean get() = job?.isActive == true

    private fun isWanted(tools: ToolState) = tools.highlighterStraighten && tools.active == Tool.HIGHLIGHTER

    /** Looks for pages to read whenever the highlighter is taken, from the first moment the pages are there. */
    suspend fun follow() = c.toolState.map { isWanted(it) }.distinctUntilChanged().collect { look() }

    /** The view or the tool is another one: reads what is needed now. */
    fun look() {
        askedAt = SystemClock.uptimeMillis()
        if (job?.isActive == true || missing() == null) return
        job = c.scope.launch {
            while (true) {
                if (c.isDrawing.value) {
                    c.isDrawing.first { !it }
                    askedAt = SystemClock.uptimeMillis()
                }
                val wait = askedAt + REST_MS - SystemClock.uptimeMillis()
                if (wait > 0) {
                    delay(wait)
                    continue
                }
                // on its way somewhere else: where it stops is looked at then
                if (c.animator.isRunning || c.input.isGesturing) break
                val asset = missing() ?: break
                if (!print.read(asset, around(asset))) break
            }
        }
    }

    /** The PDF whose lines are needed first: that of a page in view; null when they all are there or nobody needs them. */
    private fun missing(): String? {
        if (c.readOnly || !isWanted(c.tools)) return null
        val middle = c.viewport.centerPage()
        c.viewport.visibleDocRect(area)
        c.viewport.layout.visibleRange(area[0], area[1], area[2], area[3], range)
        return missingAt(middle) ?: (maxOf(range[0], middle - AROUND)..minOf(range[1], middle + AROUND)).firstNotNullOfOrNull { missingAt(it) }
    }

    private fun missingAt(index: Int): String? {
        val page = c.slots.getOrNull(index)?.entity ?: return null
        return page.pdfAsset?.takeIf { print.of(it, page.pdfPageIndex) == null }
    }

    /** What is missing of [asset] on the pages around the middle of the view. */
    private fun around(asset: String): List<Int> {
        val middle = c.viewport.centerPage()
        return (middle - AROUND..middle + AROUND).filter { missingAt(it) == asset }.map { c.slots[it].entity.pdfPageIndex }.distinct()
    }

    private companion object {
        const val REST_MS = 250L

        /** So many pages before and after the one in the middle: those that come next, and enough of many small ones in view. */
        const val AROUND = 3
    }
}
