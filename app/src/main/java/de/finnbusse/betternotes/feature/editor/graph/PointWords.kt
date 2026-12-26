package de.finnbusse.betternotes.feature.editor.graph

import androidx.compose.runtime.Immutable

/** The two numbers of a point on a curve as they stand in the pill. */
@Immutable
internal data class SaidPoint(val x: SaidNumber, val y: SaidNumber, val kind: PlaceKind? = null)

/**
 * What the pill says at a point: "T(1 | −2)". In German with a bar, because there the comma is the decimal
 * sign, elsewhere "(1, −2)". The letters are those of school: only German has one for a crossing and a zero.
 */
internal object PointWords {
    fun of(point: SaidPoint, decimal: Char): String = buildString {
        point.kind?.let { append(letter(it, decimal)) }
        append('(').append(point.x.written(decimal)).append(if (isGerman(decimal)) " | " else ", ").append(point.y.written(decimal)).append(')')
    }

    /** The letter of a place, "" where there is none. */
    fun letter(kind: PlaceKind, decimal: Char): String = when (kind) {
        PlaceKind.HIGH -> if (isGerman(decimal)) "H" else "Max"
        PlaceKind.LOW -> if (isGerman(decimal)) "T" else "Min"
        PlaceKind.BEND -> if (isGerman(decimal)) "W" else "Infl"
        PlaceKind.CROSSING -> if (isGerman(decimal)) "S" else ""
        PlaceKind.ZERO -> if (isGerman(decimal)) "N" else ""
        PlaceKind.Y_AXIS -> ""
    }

    private fun isGerman(decimal: Char) = decimal == ','
}

/** Something of a graph that cannot be drawn at the values of now, and comes back with others. */
@Immutable
internal sealed interface KeptWord {
    /** The function it belongs to, counted in the description from 0. */
    val function: Int

    /** A cross on place [number] of [kind] from the left, of so many as [of] says when that is not 0; [other] is the function that is crossed, else -1. [isOnDerivative]: of the derivative of [function]. */
    @Immutable
    data class Cross(val kind: PlaceKind, val number: Int, override val function: Int, val other: Int = -1, val isOnDerivative: Boolean = false, val of: Int = 0) : KeptWord

    /** A tangent at [place], a term. */
    @Immutable
    data class Tangent(val place: String, override val function: Int) : KeptWord

    /** A part of the curve that was rubbed out. */
    @Immutable
    data class Gap(val from: Double, val to: Double, override val function: Int) : KeptWord
}

/**
 * The line `keep` of a description: words of the app that the ink carries along and nobody else reads.
 *
 *     h1@0        the first high point from the left of function 0; t low, w turning, n zero
 *     n2@0'       the second zero of its derivative
 *     n1/2@0      the first of two zeros: with one alone it is not back yet
 *     s1@0.1      the first crossing of the functions 0 and 1
 *     T1.5@0      a tangent at 1.5
 *     g-5.4,0@0   a gap
 */
internal object KeptWords {
    /** The engine keeps so many characters. */
    private const val MOST = 160

    fun write(words: List<KeptWord>): String {
        val text = StringBuilder()
        for (word in words) {
            val one = write(word)
            if (text.length + one.length + 1 > MOST) break
            if (text.isNotEmpty()) text.append(' ')
            text.append(one)
        }
        return text.toString()
    }

    private fun write(word: KeptWord): String = when (word) {
        is KeptWord.Cross -> "${word.kind.word}${word.number + 1}${ofAll(word)}@${word.function}" + if (word.isOnDerivative) "'" else if (word.other >= 0) ".${word.other}" else ""
        is KeptWord.Tangent -> "T${word.place}@${word.function}"
        is KeptWord.Gap -> "g${PlotTerms.number(word.from)},${PlotTerms.number(word.to)}@${word.function}"
    }

    /** That it was the last one says its number already. */
    private fun ofAll(word: KeptWord.Cross) = if (word.of > word.number + 1) "/${word.of}" else ""

    /** What cannot be read is left out: a later version may know more words. */
    fun read(text: String): List<KeptWord> = text.split(' ').mapNotNull { word -> runCatching { readOne(word) }.getOrNull() }

    private fun readOne(word: String): KeptWord? {
        val at = word.lastIndexOf('@')
        if (at < 2) return null
        val what = word.substring(1, at)
        val isOnDerivative = word.endsWith('\'')
        val curves = word.substring(at + 1).removeSuffix("'").split('.').map { it.toInt() }
        return when (word[0]) {
            'T' -> KeptWord.Tangent(what, curves[0])
            'g' -> what.split(',').let { (from, to) -> KeptWord.Gap(from.toDouble(), to.toDouble(), curves[0]) }
            else -> PlaceKind.entries.firstOrNull { it.word == word[0] }?.let { kind ->
                if ((kind == PlaceKind.CROSSING) != (curves.size == 2)) return null
                val of = what.substringAfter('/', "0").toInt()
                KeptWord.Cross(kind, what.substringBefore('/').toInt() - 1, curves[0], curves.getOrElse(1) { -1 }, isOnDerivative, of).takeIf { it.number >= 0 }
            }
        }
    }
}
