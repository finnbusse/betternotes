package de.finnbusse.betternotes.feature.welcome.lander

import de.finnbusse.betternotes.feature.news.stage.Painter

/**
 * Something one writes down or writes with, as it floats out of the drop on the opening. It is painted once, not on the main thread,
 * with its middle at (0, 0), [width] x [height] dp large, and its own soft shadow is made from what it paints.
 *
 * @param turn how it lies when it has come to rest (degrees)
 */
internal class Thing(val name: String, val width: Float, val height: Float, val turn: Float = 0f, val paint: Painter.() -> Unit)

/**
 * All of them, the ones that matter most first: a small window shows only as many as fit. They lie round the drop in this order from the
 * left to the right, so what is beside one another here is different in form and weight: cloth, ink, paper, wood.
 */
internal object Things {
    val all: List<Thing> = listOf(
        ThingPaper.photo,
        ThingGear.pencil,
        ThingPaper.test,
        ThingPaper.notebook,
        ThingInk.aha,
        ThingPaper.sheet,
        ThingGear.square,
        ThingPaper.note,
        ThingInk.star,
        ThingGear.pen,
        ThingPaper.plane,
        ThingInk.circle,
    )
}
