package de.finnbusse.betternotes.feature.welcome.lander

import de.finnbusse.betternotes.feature.news.stage.Painter

/**
 * Something one writes down or writes with, as it floats out of the drop on the opening. It is painted once, not on the main thread,
 * with its middle at (0, 0), [width] x [height] dp large, and its own soft shadow is made from what it paints.
 *
 * @param turn how it lies when it has come to rest (degrees)
 */
internal class Thing(val name: String, val width: Float, val height: Float, val turn: Float = 0f, val paint: Painter.() -> Unit)

/** All of them, the ones that matter most first: a small window shows only as many as fit. */
internal object Things {
    val all: List<Thing> = listOf(
        Thing("notebook", 92f, 122f, -9f) { round(0f, 0f, 92f, 122f, 10f, 0xFF24409E.toInt()) },
        Thing("sheet", 104f, 104f, 7f) { round(0f, 0f, 104f, 104f, 3f, 0xFFFFFFFF.toInt()) },
        Thing("note", 84f, 84f, 5f) { round(0f, 0f, 84f, 84f, 2f, 0xFFF7D85C.toInt()) },
        Thing("pencil", 150f, 14f, -32f) { round(0f, 0f, 150f, 14f, 3f, 0xFFE0A52E.toInt()) },
        Thing("ruler", 130f, 66f, 12f) { round(0f, 0f, 130f, 66f, 3f, 0x5588CCB0) },
        Thing("eraser", 62f, 30f, -14f) { round(0f, 0f, 62f, 30f, 6f, 0xFFD9574A.toInt()) },
        Thing("star", 48f, 48f, 10f) { round(0f, 0f, 48f, 48f, 24f, 0xFFEFB63B.toInt()) },
        Thing("heart", 42f, 40f, -8f) { round(0f, 0f, 42f, 40f, 20f, 0xFFD34F62.toInt()) },
        Thing("bubble", 78f, 54f, -6f) { round(0f, 0f, 78f, 54f, 26f, 0xFFFFFFFF.toInt()) },
        Thing("photo", 86f, 100f, 9f) { round(0f, 0f, 86f, 100f, 3f, 0xFFFFFFFF.toInt()) },
    )
}
