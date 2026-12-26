package de.finnbusse.betternotes.testing

import androidx.compose.runtime.Composer
import androidx.compose.runtime.CompositionTracer
import androidx.compose.runtime.InternalComposeTracingApi

/**
 * Counts the composables of the app that run, not those that are skipped, by the names the
 * compiler gives them: `feature.editor.EditorScaffold (EditorScreen.kt:343)`. A lambda that is
 * composed has a scope of its own and ends in `.<anonymous>`.
 */
@OptIn(InternalComposeTracingApi::class)
class Compositions : CompositionTracer {
    private val runs = LinkedHashMap<String, Int>()

    override fun isTraceInProgress(): Boolean = true
    override fun traceEventEnd() = Unit
    override fun traceEventStart(key: Int, dirty1: Int, dirty2: Int, info: String) {
        if (info.startsWith(APP)) runs.merge(info.removePrefix(APP), 1, Int::plus)
    }

    /** How often [scope] ran, whatever line it begins at. */
    fun of(scope: String): Int = runs.filterKeys { it.substringBefore(" (") == scope }.values.sum()

    /** How often anything of the app ran. */
    val all: Int get() = runs.values.sum()

    override fun toString(): String = runs.entries.joinToString("\n") { "${it.value} x ${it.key}" }

    companion object {
        private const val APP = "de.finnbusse.betternotes."

        /** What is composed while [block] runs. */
        fun during(block: () -> Unit): Compositions {
            val counter = Compositions()
            Composer.setTracer(counter)
            try {
                block()
            } finally {
                Composer.setTracer(null)
            }
            return counter
        }
    }
}
