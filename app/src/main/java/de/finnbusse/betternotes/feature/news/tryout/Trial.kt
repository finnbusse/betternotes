package de.finnbusse.betternotes.feature.news.tryout

import de.finnbusse.betternotes.feature.news.stage.soft
import de.finnbusse.betternotes.feature.news.stage.spring

/** The hand that shows a try-out: where its finger is, how far it has come (0..1) and whether it touches. */
internal class Hand {
    var x = 0f
    var y = 0f
    var here = 0f
    var isDown = false

    /** It comes, touches from [down] to [up] (s) and goes away again. */
    fun at(t: Float, down: Float, up: Float, x: Float, y: Float) {
        this.x = x
        this.y = y
        here = spring(t - down + .6f, .7f).coerceIn(0f, 1f) * (1f - soft(t, up + .15f, up + .75f))
        isDown = t >= down && t < up
    }
}

/**
 * A thing one can take into one's own hand. It takes touches and draws itself; that a [hand] shows it first with the very same
 * touches, whose turn it is and when it rests is the business of the [Player]. Lengths are those of [Glow].
 */
internal abstract class Trial {
    /** How long the hand needs to show it (s), and the moment of that which says most, with the hand away. */
    abstract val seconds: Float
    abstract val still: Float

    /** Half of the room there is, to each side. */
    var halfWide = 200f
        private set
    var halfHigh = 160f
        private set

    /** Where the words stand that say whose turn it is: in the middle at the top, unless something is there. */
    open val hintX: Float get() = 0f

    /** Said when something catches. */
    var onCatch: () -> Unit = {}

    open fun fit(halfWide: Float, halfHigh: Float) {
        this.halfWide = halfWide
        this.halfHigh = halfHigh
    }

    /** Paints what it needs, not on the main thread. */
    open fun prepare(glow: Glow) = Unit

    /** Where the hand is at [t]. */
    abstract fun hand(t: Float, hand: Hand)

    /** A touch at ([x], [y]) is meant for the thing. Every other one goes to the next step. */
    abstract fun isMine(x: Float, y: Float): Boolean
    abstract fun down(x: Float, y: Float)
    abstract fun move(x: Float, y: Float)
    abstract fun up()

    /** The touch is taken away: nothing comes of it. */
    open fun cancel() = up()

    /** The hand shows it (again): everything as at first. */
    abstract fun begin()

    /** Now it is the turn of the one who looks. */
    open fun invite() = Unit

    /** Time goes on by [dt] s. False when nothing moves any more. */
    abstract fun advance(dt: Float): Boolean

    abstract fun draw(glow: Glow)
}

