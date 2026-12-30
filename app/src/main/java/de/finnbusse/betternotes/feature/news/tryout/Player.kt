package de.finnbusse.betternotes.feature.news.tryout

import android.graphics.Canvas
import de.finnbusse.betternotes.feature.news.stage.Words
import de.finnbusse.betternotes.feature.news.stage.soft

/** Whose turn it is: the hand shows the [trial], then it waits for a touch, and after a while without one the hand shows it again. */
internal class Player(val trial: Trial) {
    private val hand = Hand()
    private var t = 0f
    private var since = -1f
    private var press = 0f

    /** What is still seen of the hand that was sent away because a real one came. */
    private var leaves = 0f
    var isShowing = true
        private set
    private var isTouched = false

    /** Somebody has tried it: nobody needs to be told that one can. */
    private var isKnown = false
    private var hint = 0f

    /** How long nobody touches it before the hand comes again (ms). */
    val patience: Long get() = if (isKnown) 9_000 else 6_000

    /** Time goes on by [dt] s. False when nothing moves any more. */
    fun advance(dt: Float): Boolean {
        if (isShowing) show(dt)
        press += ((if (hand.isDown && isShowing) 1f else 0f) - press) * (dt * 14f).coerceAtMost(1f)
        if (since >= 0f) since += dt
        leaves = (leaves - dt * 5f).coerceAtLeast(0f)
        val moves = trial.advance(dt)
        val hintTo = if (!isShowing && !isTouched && !isKnown) 1f else 0f
        hint = if (hintTo > hint) (hint + dt * 2.5f).coerceAtMost(1f) else (hint - dt * 5f).coerceAtLeast(hintTo)
        return isShowing || isTouched || moves || leaves > 0f || hint != hintTo
    }

    private fun show(dt: Float) {
        t += dt
        val was = hand.isDown
        trial.hand(t, hand)
        if (hand.isDown && !was) {
            since = 0f
            trial.down(hand.x, hand.y)
        } else if (hand.isDown) {
            trial.move(hand.x, hand.y)
        } else if (was) {
            trial.up()
        }
        if (t >= trial.seconds) {
            isShowing = false
            hand.here = 0f
            trial.invite()
        }
    }

    /** The hand shows it from the beginning. */
    fun showAgain() {
        if (isTouched) return
        t = 0f
        since = -1f
        isShowing = true
        hand.isDown = false
        trial.begin()
    }

    /** The picture that says most, without any movement on the way to it. */
    fun showStill() {
        while (t < trial.still) advance(STEP)
        isShowing = false
        hand.here = 0f
        hint = 1f
    }

    /** A touch at ([x], [y]). False when it is not meant for the thing. */
    fun down(x: Float, y: Float): Boolean {
        if (!trial.isMine(x, y)) return false
        if (isShowing) {
            if (hand.isDown) trial.cancel()
            hand.isDown = false
            isShowing = false
            leaves = hand.here
        }
        isTouched = true
        isKnown = true
        trial.down(x, y)
        return true
    }

    fun move(x: Float, y: Float) {
        if (isTouched) trial.move(x, y)
    }

    fun up(isMeant: Boolean = true) {
        if (!isTouched) return
        isTouched = false
        if (isMeant) trial.up() else trial.cancel()
    }

    fun draw(glow: Glow, hintWords: Words) {
        trial.draw(glow)
        glow.finger(hand.x, hand.y, if (isShowing) hand.here else leaves, press, if (isShowing) since else -1f)
        val u = soft(hint, 0f, 1f)
        glow.label(hintWords, trial.hintX, -glow.high / 2f + 27f - 6f * (1f - u), u, 14f)
    }

    companion object {
        const val STEP = 1 / 60f
    }
}

/**
 * The place where try-outs are shown, one at a time, over one mist: when the next one comes the mist stays, only the light goes over.
 * It knows nothing about windows, so everything it does can be tried without one.
 */
internal class Place(val glow: Glow, private val hint: Words) {
    var player: Player? = null
        private set
    private var before: Player? = null
    private var turning = 1f

    /** How long the mist has moved (s), and how fast it does now: it rests when nothing else moves either. */
    private var life = 0f
    private var pace = 0f

    /** Something has to be drawn anew. */
    var isMoving = true
        private set

    /** Shows [trial], which has been painted already; without movement ([isStill]) its best picture. */
    fun show(trial: Trial, isStill: Boolean) {
        player?.up(false)
        before = player.takeIf { !isStill }
        player = Player(trial).also { if (isStill) it.showStill() }
        turning = if (before == null) 1f else 0f
        isMoving = !isStill
    }

    fun advance(dt: Float) {
        val moves = player?.advance(dt) == true
        if (turning < 1f) {
            turning = (turning + dt / OVER).coerceAtMost(1f)
            if (turning == 1f) before = null else before?.trial?.advance(dt)
        }
        pace = (pace + (if (moves) dt * 1.6f else -dt * .8f)).coerceIn(0f, 1f)
        life += dt * soft(pace, 0f, 1f)
        isMoving = moves || turning < 1f || pace > 0f
    }

    /** Everything that is on its way arrives at once: for a screen without movement. */
    fun settle() {
        repeat(240) { player?.advance(Player.STEP) }
        isMoving = false
    }

    fun showAgain() {
        player?.showAgain()
        isMoving = true
    }

    /** A touch at ([x], [y]). False when it is not meant for the thing that is shown. */
    fun down(x: Float, y: Float): Boolean = (player?.down(x, y) == true).also { if (it) isMoving = true }

    fun move(x: Float, y: Float) {
        player?.move(x, y)
        isMoving = true
    }

    fun up(isMeant: Boolean) {
        player?.up(isMeant)
        isMoving = true
    }

    fun draw(canvas: Canvas) = glow.on(canvas) {
        mist(life)
        val u = soft(turning, 0f, 1f)
        before?.let { old -> faded(1f - u) { old.draw(this, hint) } }
        player?.let { now -> faded(u) { now.draw(this, hint) } }
    }

    private companion object {
        /** So long (s) one goes over into the next. */
        const val OVER = .5f
    }
}
