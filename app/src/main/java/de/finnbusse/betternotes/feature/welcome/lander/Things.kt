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
 * All of them. They lie round the drop in this order from the left to the right, so what is beside one another here differs in form and
 * weight, and the two strong colours are far apart. A small window shows only the first eight or nine, so what must be there is among them.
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
