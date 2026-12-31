package de.finnbusse.betternotes.feature.welcome

import androidx.annotation.StringRes
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.setValue
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.core.model.PaperPattern
import de.finnbusse.betternotes.core.data.newId
import kotlinx.serialization.Serializable

/** The pages of the welcome, in their order. */
internal enum class WelcomePlace { LANDER, NAME, LOOK, PEN, PAPER, NOTEBOOKS, READY }

/** What one can choose for the first notebooks, each with the paper and the colour that go with it. [pattern] null: the paper one likes. */
internal enum class Subject(@StringRes val title: Int, val color: Int, val pattern: PaperPattern? = null) {
    MATHS(R.string.subject_maths, 5, PaperPattern.SQUARED),
    GERMAN(R.string.subject_german, 0, PaperPattern.LINED),
    ENGLISH(R.string.subject_english, 6, PaperPattern.LINED),
    PHYSICS(R.string.subject_physics, 4, PaperPattern.SQUARED),
    CHEMISTRY(R.string.subject_chemistry, 1, PaperPattern.SQUARED),
    BIOLOGY(R.string.subject_biology, 2),
    HISTORY(R.string.subject_history, 7, PaperPattern.LINED),
    GEOGRAPHY(R.string.subject_geography, 3),
    ART(R.string.subject_art, 8, PaperPattern.BLANK),
    MUSIC(R.string.subject_music, 7, PaperPattern.MUSIC),
    LANGUAGES(R.string.subject_languages, 6, PaperPattern.LINED),
    COMPUTING(R.string.subject_computing, 4, PaperPattern.SQUARED),
    UNI(R.string.subject_uni, 5),
    WORK(R.string.subject_work, 9),
    IDEAS(R.string.subject_ideas, 1, PaperPattern.DOTTED),
    DIARY(R.string.subject_diary, 8, PaperPattern.LINED),
    LISTS(R.string.subject_lists, 3),
    SKETCHES(R.string.subject_sketches, 0, PaperPattern.BLANK),
}

/** A notebook that will be there at the end: one of the [Subject]s or one with a title of one's own. [id] is that of its document. */
@Serializable
internal data class FirstNotebook(val id: String, val subject: Subject?, val title: String = "")

/**
 * One line of the signature in pt on the first page of a notebook (A4 upright): x, y, pressure 0..1, and the ms since the line began,
 * one after the other in [points].
 */
@Serializable
internal class SignedLine(val points: FloatArray) {
    val size: Int get() = points.size / 4

    /** The same line with only one of [step] points, and its end. */
    fun every(step: Int): SignedLine {
        val kept = (0 until size).filter { it % step == 0 || it == size - 1 }
        return SignedLine(FloatArray(kept.size * 4) { points[kept[it / 4] * 4 + it % 4] })
    }
}

/** Where one is in the welcome, and what one has said so far. Nothing of it is a notebook before the end. */
@Stable
internal class WelcomeState(
    place: WelcomePlace = WelcomePlace.LANDER,
    name: String = "",
    signed: List<SignedLine> = emptyList(),
    notebooks: List<FirstNotebook> = emptyList(),
    hasBegun: Boolean = false,
    usesPen: Boolean? = null,
    thickness: Float = .5f,
    own: List<FirstNotebook> = emptyList(),
) {
    var place by mutableStateOf(place)

    var name by mutableStateOf(name)

    /** The signature, on the first page of the first notebook. */
    val signed = mutableStateListOf<SignedLine>().apply { addAll(signed) }

    /** What the signature was written with: a pen, or a finger. Null as long as nobody has written. */
    var usesPen by mutableStateOf(usesPen)

    /** How bold one writes, from fine (0) to bold (1). */
    var thickness by mutableFloatStateOf(thickness)

    /** The notebooks one has chosen lie on the last page, all of them: now one may go on. */
    var isLaidOut by mutableStateOf(false)

    val notebooks = mutableStateListOf<FirstNotebook>().apply { addAll(notebooks) }

    private val typed = mutableStateListOf<FirstNotebook>().apply { addAll(own) }

    /** Those with a title of one's own, also when one has tapped them away again: what somebody typed is not gone with one touch. */
    val own: List<FirstNotebook> get() = (typed + notebooks.filter { it.subject == null }).distinct()

    /** The drop has been pulled out: the opening shows what comes after that. */
    var hasBegun by mutableStateOf(hasBegun)

    fun toggle(subject: Subject) {
        if (!notebooks.removeAll { it.subject == subject }) notebooks += FirstNotebook(newId(), subject)
    }

    fun toggle(own: FirstNotebook) {
        if (own !in typed) typed += own
        if (!notebooks.remove(own)) notebooks += own
    }

    /** One with a [title] of one's own. */
    fun add(title: String) {
        val new = FirstNotebook(newId(), null, title)
        typed += new
        notebooks += new
    }

    /** One page on, or [to] another. */
    fun go(to: WelcomePlace) {
        place = to
    }

    companion object {
        /** The steps with a question, which the line at the top counts. */
        val STEPS = listOf(WelcomePlace.NAME, WelcomePlace.LOOK, WelcomePlace.PEN, WelcomePlace.PAPER, WelcomePlace.NOTEBOOKS)

        val Saver: Saver<WelcomeState, Any> = listSaver(
            save = { state ->
                listOf(
                    state.place.name, state.name, state.hasBegun,
                    ArrayList(state.signed.sparing().map { it.points }),
                    ArrayList(state.notebooks.map(::written)),
                    state.usesPen?.toString().orEmpty(), state.thickness,
                    ArrayList(state.own.map(::written)),
                )
            },
            restore = { saved ->
                @Suppress("UNCHECKED_CAST")
                WelcomeState(
                    WelcomePlace.entries.firstOrNull { it.name == saved.getOrNull(0) } ?: WelcomePlace.LANDER,
                    saved.getOrNull(1) as? String ?: "",
                    (saved.getOrNull(3) as? List<FloatArray>).orEmpty().map(::SignedLine),
                    (saved.getOrNull(4) as? List<String>).orEmpty().mapNotNull(::read),
                    saved.getOrNull(2) as? Boolean ?: false,
                    (saved.getOrNull(5) as? String)?.toBooleanStrictOrNull(),
                    saved.getOrNull(6) as? Float ?: .5f,
                    (saved.getOrNull(7) as? List<String>).orEmpty().mapNotNull(::read),
                )
            },
        )

        private fun written(notebook: FirstNotebook): String = "${notebook.id}|${notebook.subject?.name.orEmpty()}|${notebook.title}"

        private fun read(line: String): FirstNotebook? {
            val (id, subject, title) = line.split("|", limit = 3).takeIf { it.size == 3 } ?: return null
            return FirstNotebook(id, Subject.entries.firstOrNull { it.name == subject }, title)
        }
    }
}

/** A sheet full of ink with all of its lines, but no more points than the system keeps for a window that is gone. */
private fun List<SignedLine>.sparing(): List<SignedLine> {
    val step = 1 + sumOf { it.size } / MOST_KEPT
    return if (step == 1) this else map { it.every(step) }
}

/** So many points are about 250 KB. With 500 KB and more in all the system ends the app. */
private const val MOST_KEPT = 16_000
