package de.finnbusse.betternotes.feature.editor.graph

import de.finnbusse.betternotes.core.engine.NativeEngine

/**
 * What a [GraphSession] asks of the engine about terms. All terms are texts as [Formula.term]
 * writes them. Everything takes microseconds and is called on the main thread; nothing throws for a
 * term, whatever it contains.
 */
internal interface PlotEngine {
    /** 0 for a term that can be drawn, else `code or (position shl 8)` with the codes `NativeEngine.PLOT_*`. */
    fun check(term: String): Int

    /**
     * The tangent to the graph of [term] at [x0]: slope and intercept in [out] (two numbers).
     * False where there is none.
     */
    fun tangent(term: String, x0: Double, out: DoubleArray): Boolean

    /** The derivative of [term] as a term; null when it is too long to be shown. */
    fun derivative(term: String): String?

    /**
     * The heights the graph of [term] reaches between [from] and [to], in [out]: smallest and
     * largest value, and the values that 5 % and 95 % of all values stay below. False without values.
     */
    fun reach(term: String, from: Double, to: Double, out: DoubleArray): Boolean
}

/** The engine of the app. */
internal object NativePlotEngine : PlotEngine {
    override fun check(term: String): Int = NativeEngine.plotCheck(term)
    override fun tangent(term: String, x0: Double, out: DoubleArray): Boolean = NativeEngine.plotTangent(term, x0, out)
    override fun derivative(term: String): String? = NativeEngine.plotDerivative(term)
    override fun reach(term: String, from: Double, to: Double, out: DoubleArray): Boolean = NativeEngine.plotReach(term, from, to, out)
}
