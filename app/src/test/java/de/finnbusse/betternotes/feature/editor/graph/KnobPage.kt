package de.finnbusse.betternotes.feature.editor.graph

import de.finnbusse.betternotes.core.engine.NativeEngine
import de.finnbusse.betternotes.core.model.DocumentType
import de.finnbusse.betternotes.core.model.PageSpec
import de.finnbusse.betternotes.core.model.PaperColors
import de.finnbusse.betternotes.core.model.PaperTemplate
import de.finnbusse.betternotes.core.model.ScrollMode
import de.finnbusse.betternotes.feature.editor.canvas.BackdropCanvas
import de.finnbusse.betternotes.feature.editor.canvas.CanvasHarness
import de.finnbusse.betternotes.feature.editor.canvas.PointerKind
import de.finnbusse.betternotes.feature.editor.canvas.trace
import de.finnbusse.betternotes.feature.editor.canvas.waitUntil
import java.time.Duration
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.robolectric.shadows.ShadowChoreographer

/** The real canvas with a graph on its page whose letter has a slider, and a finger that pulls it. */
internal abstract class KnobPage : BackdropCanvas() {
    protected val knobs get() = h.controller.knobs
    protected val dp get() = h.controller.density

    /** f(x) = a·x² − 2 with a = 1,5 and g(x) = b·x with b = −1, axes from −3 to 3, sliders below each other right of them. */
    protected fun spec(a: String = "1.5", b: String = "-1", x: Float = 200f, y: Float = 300f) = """
        origin $x $y
        ticks 28.3465 28.3465
        units 1 1
        area ${x - 90.04f} ${y - 99.04f} ${x + 99.04f} ${y + 90.04f}
        let a $a
        let b $b
        axes ff1f1f1f 0.95
        graph ff1b4fd8 1.9 solid a*x^(2)-2
        graph ffc62828 1.9 solid b*x
        name ff1b4fd8 f a*x^(2)-2
        name ffc62828 g b*x
        slider ff1f1f1f 1.9 a -3 3 1 ${x + 220f} ${y - 60f}
        slider ff1f1f1f 1.9 b -3 3 1 ${x + 220f} ${y - 16f}
    """.trimIndent() + "\n"

    protected fun open(paper: Int = PaperColors.WHITE, template: PaperTemplate = PaperTemplate.GRID, mode: ScrollMode = ScrollMode.VERTICAL, spec: String = spec()) {
        docId = runBlocking { app.library.createDocument(DocumentType.NOTEBOOK, "Knob", spec = PageSpec(595f, 842f, template, paper), scrollMode = mode) }.id
        runBlocking { app.pages.addPage(docId, position = 1, spec = PageSpec(595f, 842f, template, paper)) }
        harness = CanvasHarness(app, docId)
        // frames come one by one: a knob in the hand asks for them until the finger rests
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        // as on devices: 8 dp
        h.controller.input.classifier.touchSlop = 8 * dp
        put(spec)
    }

    /** The same notebook once more, as in the other half of the window. */
    protected fun openAgain(): CanvasHarness {
        ShadowChoreographer.setPaused(false)
        return CanvasHarness(app, docId).also {
            ShadowChoreographer.setPaused(true)
            waitUntil(message = "the sliders are known there too") { it.advance(16); it.controller.knobs.spotsOf(it.slot()).size == 2 }
        }
    }

    /** The notebook is closed and opened again: what is there now has been read from its files. */
    protected fun reopen() {
        ShadowChoreographer.setPaused(false)
        val page = h.slot().id
        h.close()
        waitUntil(message = "the page is given back") { h.advance(16); !app.pageStore.isOpen(page) }
        // it is saved and closed after that, and until then the engine would give the same one again with all its steps
        runBlocking { app.pageStore.awaitClosed() }
        harness = null
        harness = CanvasHarness(app, docId, waitForPage = false)
        ShadowChoreographer.setPaused(true)
        waitUntil(message = "the page") { h.advance(16); h.slot().engine != null }
        assertFalse("a page that was read again has no steps", NativeEngine.canUndo(h.handle))
    }

    /** Writes the graph onto the page and waits until its knobs are known. */
    protected fun put(spec: String = spec()) {
        val d = FloatArray(4)
        assertTrue(NativeEngine.plotCommit(h.handle, spec, 1L, d) > 0)
        h.controller.applied(h.slot(), d, 1)
        rest()
    }

    /** Lets time go by until everything about knobs is done and in the tiles. */
    protected fun rest() {
        h.advance(200)
        waitUntil(message = "the page rests") {
            h.advance(16)
            h.renderPages()
            h.controller.isRenderIdle && (!knobs.showsInk || knobs.isPulled)
        }
        h.idle()
    }

    protected fun knob(letter: Char = 'a', index: Int = 0): KnobSpot = knobs.spotsOf(h.slot(index)).single { it.letter == letter }
    protected fun value(letter: Char = 'a'): Float =
        NativeEngine.plotKnobs(h.handle).toList().chunked(11).single { it[0].toInt().toChar() == letter }[1]

    /** The page as it lies in its file. */
    protected fun bytes(index: Int = 0): ByteArray {
        NativeEngine.pageSave(h.slot(index).engine!!.handle)
        return app.files.pageFile(docId, h.slot(index).id).readBytes()
    }

    /** A page with one step that can be brought back: whatever writes a new one takes that away. */
    protected fun keepSomethingToRedo() {
        // in view: undo shows what it takes back
        h.stroke(trace(60f, 60f, 160f, 70f))
        rest()
        undo()
        // a hand is no finger as long as the pen may still be near
        frame(1000)
        untouched = bytes()
        assertTrue(h.controller.canRedo.value)
    }

    private var untouched = ByteArray(0)

    /** The page is what it was at [keepSomethingToRedo], and nothing became a step of undo. */
    protected fun assertUntouched(message: String) {
        assertTrue("$message: the page is as it was", untouched.contentEquals(bytes()))
        assertTrue("$message: redo", h.controller.canRedo.value)
    }

    /** What the engine says about the graph of the sliders, without the values. */
    protected fun text(): String = knob().let { NativeEngine.plotAt(h.handle, it.askX, it.askY, 0f, FloatArray(11))!! }

    /** How long a tick is on the screen, in px. */
    protected val tick get() = GraphSession.CENTIMETRE * h.controller.viewport.scale

    protected var x = 0f
    protected var y = 0f

    protected fun touch(px: Float, py: Float, kind: PointerKind = PointerKind.FINGER) {
        x = h.sx(px)
        y = h.sy(py)
        h.press(x, y, kind)
        frame()
    }

    protected fun touchKnob(letter: Char = 'a', kind: PointerKind = PointerKind.FINGER) = knob(letter).let { touch(it.x, it.y, kind) }

    /** Moves the finger by so many px, in [steps] frames. */
    protected fun pull(dx: Float, dy: Float = 0f, steps: Int = 6) {
        repeat(steps) {
            x += dx / steps
            y += dy / steps
            h.slide(x, y)
            frame()
        }
    }

    /** Lets time go by, frame by frame, with every picture that is made meanwhile. */
    protected fun frame(ms: Long = 16) {
        for (i in 0 until (ms + 15) / 16) {
            waitUntil(message = "pictures of the graph") { knobs.isIdle }
            h.advance(16)
        }
        waitUntil(message = "pictures of the graph") { knobs.isIdle }
        h.idle()
    }

    /** Takes the knob of [letter] to [ticks] beside where it is, and holds it there. */
    protected fun take(letter: Char = 'a', ticks: Float) {
        touchKnob(letter)
        // sideways first, so far that the way decides; the pull counts from there
        pull(9 * dp, steps = 3)
        pull(ticks * tick)
        frame(200)
    }

    protected fun undo() {
        h.controller.undo()
        rest()
        // it goes where it has taken something back
        if (h.controller.animator.isRunning) h.settle()
    }

    protected fun redo() {
        h.controller.redo()
        rest()
        if (h.controller.animator.isRunning) h.settle()
    }
}
